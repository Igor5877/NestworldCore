package net.nestworld.compat.cucumber.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * One server-resource load (cold start or /reload). Pure Java over a generic item type so the state machine is unit-tested
 * without Minecraft. Results are bound to the generation: a recipe object created during generation N resolves only
 * against generation N's tags and config, whatever generation is current when it is asked (e.g. Netty encoding an old
 * packet during a reload).
 */
public final class Generation<I> {
    public enum State { PREPARING, PUBLISHED, DISCARDED }

    public record Resolved<I>(I item, String itemId, String source) {}

    /** What the generation needs from the game, all pure lookups (no I/O, no waiting). */
    public interface Env<I> {
        /** AU preferred item, or null. */
        I almostUnified(String tag);
        /** Item for a registry id, or null when unknown / air. */
        I item(String id);
        /** Registry id of an item, or null. */
        String id(I item);
        java.util.List<String> modPriorities();
        boolean autoRefresh();
        I air();
    }

    public final int id;
    public final long createdMillis = System.currentTimeMillis();
    public final TagConfig config;
    private Supplier<Map<String, java.util.List<I>>> tagSource;
    private final Env<I> env;
    private volatile Map<String, java.util.List<I>> tags;
    public volatile State state = State.PREPARING;
    public volatile long publishedMillis;

    private final ConcurrentHashMap<String, Resolved<I>> cache = new ConcurrentHashMap<>();
    /** Decisions for the config owner, one per tag, first one wins (all candidates are equal by construction). */
    public final ConcurrentHashMap<String, TagConfig.Decision> decisions = new ConcurrentHashMap<>();
    /** Tags asked for that were absent from the config: tag -> first requester thread. */
    public final ConcurrentHashMap<String, String> unknownTags = new ConcurrentHashMap<>();
    public final ConcurrentHashMap<String, AtomicLong> bySource = new ConcurrentHashMap<>();
    public final ConcurrentHashMap<String, AtomicLong> byThreadKind = new ConcurrentHashMap<>();
    public final AtomicLong requests = new AtomicLong(), cacheHits = new AtomicLong(), pending = new AtomicLong(),
            duplicateDecisions = new AtomicLong();

    /**
     * @param tagSource returns the item tags of THIS load (tag id -> members in tag order), or null while they are not
     *                  loaded yet (then requests are PENDING and nothing is cached or decided)
     */
    public Generation(int id, TagConfig config, Supplier<Map<String, java.util.List<I>>> tagSource, Env<I> env) {
        this.id = id;
        this.config = config;
        this.tagSource = tagSource;
        this.env = env;
    }

    public boolean tagsReady() {
        return tags() != null;
    }

    private Map<String, java.util.List<I>> tags() {
        Map<String, java.util.List<I>> t = tags;
        if (t != null) return t;
        synchronized (this) {
            if (tags == null && tagSource != null) tags = tagSource.get();
            return tags;
        }
    }

    /** Cached resolution only (no computation). */
    public Resolved<I> cached(String tag) {
        return cache.get(tag);
    }

    /** @return the resolution, or null when PENDING (tags of this generation not loaded yet). */
    public Resolved<I> resolve(String tag) {
        requests.incrementAndGet();
        byThreadKind.computeIfAbsent(threadKind(Thread.currentThread().getName()), k -> new AtomicLong()).incrementAndGet();
        Resolved<I> r = cache.get(tag);
        if (r != null) {
            cacheHits.incrementAndGet();
            return r;
        }
        Map<String, java.util.List<I>> t = tags();
        if (t == null) {
            pending.incrementAndGet();
            return null;
        }
        Resolved<I> computed = compute(tag, t);
        Resolved<I> prev = cache.putIfAbsent(tag, computed);
        if (prev != null) return prev;
        bySource.computeIfAbsent(computed.source(), k -> new AtomicLong()).incrementAndGet();
        return computed;
    }

    /** Cucumber 7.0.16 order: Almost Unified, then the config (manual mapping), then the Forge tag with modTagPriorities. */
    private Resolved<I> compute(String tag, Map<String, java.util.List<I>> t) {
        I au = env.almostUnified(tag);
        if (au != null) return new Resolved<>(au, env.id(au), "AU");
        TagConfig.Kind kind = config.kind(tag);
        if (kind == null) unknownTags.putIfAbsent(tag, Thread.currentThread().getName());
        if (kind == TagConfig.Kind.MANUAL) {
            String manual = config.manual(tag);
            I item = env.item(manual);
            if (item != null || !env.autoRefresh()) return new Resolved<>(item != null ? item : env.air(), manual, "CONFIG");
            Resolved<I> fromTag = fromTag(tag, t);
            decide(tag, new TagConfig.Decision(fromTag.itemId() == null ? "null" : fromTag.itemId(), manual));
            return fromTag;
        }
        Resolved<I> fromTag = fromTag(tag, t);
        if (kind == null || kind == TagConfig.Kind.UNSET_NULL_STRING || kind == TagConfig.Kind.UNSET_EMPTY)
            decide(tag, TagConfig.Decision.fill(fromTag.itemId() == null ? "null" : fromTag.itemId()));
        return fromTag;
    }

    private Resolved<I> fromTag(String tag, Map<String, java.util.List<I>> t) {
        java.util.List<I> members = t.getOrDefault(tag, java.util.List.of());
        I picked = TagSelector.pick(members, i -> {
            String id = env.id(i);
            return id == null ? null : id.substring(0, id.indexOf(':'));
        }, env.modPriorities(), env.air());
        if (picked == env.air() || picked == null) return new Resolved<>(env.air(), null, "EMPTY");
        String id = env.id(picked);
        return id == null ? new Resolved<>(env.air(), null, "EMPTY") : new Resolved<>(picked, id, "FORGE_TAG");
    }

    private void decide(String tag, TagConfig.Decision d) {
        if (decisions.putIfAbsent(tag, d) != null) duplicateDecisions.incrementAndGet();
    }

    public int cachedCount() { return cache.size(); }

    public Map<String, Resolved<I>> cacheView() { return java.util.Collections.unmodifiableMap(cache); }

    /**
     * Drops the tag data (and the reference to the resource set behind it) of an old generation. Its small result cache is
     * kept so recipe objects of that generation still answer consistently; the coordinator routes cache misses of a
     * discarded generation to the newest published one.
     */
    public void release() {
        state = State.DISCARDED;
        synchronized (this) {
            tags = null;
            tagSource = null;
        }
    }

    public static String threadKind(String name) {
        if (name.startsWith("KubeJS")) return "kubejs";
        if (name.startsWith("Netty")) return "netty";
        if (name.equals("Server thread") || name.equals("main")) return "server/main";
        if (name.contains("ForkJoinPool")) return "forkjoin";
        if (name.startsWith("Worker-")) return "worker";
        return "other";
    }
}
