package net.nestworld.compat.cucumber.core;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Pure generation bookkeeping (unit-tested): at most one PREPARING generation, one PUBLISHED, a bounded number of older
 * ones kept only for their caches. Publication is one volatile assignment. A generation that was never published (failed
 * reload) is discarded and can never replace a newer state; its decisions are never written.
 */
public final class GenerationRegistry<I> {
    private final int keepOld;
    private final Generation.Env<I> env;
    private final AtomicInteger next = new AtomicInteger(1);
    private final Map<Integer, Generation<I>> gens = new ConcurrentHashMap<>();
    private volatile Generation<I> preparing, published;
    /** Decisions handed to the owner but not written yet (failure / conflict / disabled). */
    private final Map<String, TagConfig.Decision> unsaved = new LinkedHashMap<>();
    public final AtomicLong staleFallbacks = new AtomicLong(), noGeneration = new AtomicLong(), discardedUnpublished = new AtomicLong();

    public GenerationRegistry(int keepOld, Generation.Env<I> env) {
        this.keepOld = keepOld;
        this.env = env;
    }

    public synchronized Generation<I> begin(TagConfig config, Supplier<Map<String, List<I>>> tags) {
        Generation<I> old = preparing;
        if (old != null && old.state == Generation.State.PREPARING) {
            old.release();
            discardedUnpublished.incrementAndGet();
        }
        Generation<I> g = new Generation<>(next.getAndIncrement(), config, tags, env);
        gens.put(g.id, g);
        preparing = g;
        return g;
    }

    /** @return the generation that became current, or null when there was nothing to publish. */
    public synchronized Generation<I> publish() {
        Generation<I> g = preparing;
        if (g == null) return null;
        g.state = Generation.State.PUBLISHED;
        g.publishedMillis = System.currentTimeMillis();
        Generation<I> prev = published;
        published = g;
        preparing = null;
        if (prev != null) prev.release();
        List<Integer> ids = gens.keySet().stream().sorted().toList();
        for (int i = 0; i < ids.size() - 1 - keepOld; i++) {
            Generation<I> x = gens.remove(ids.get(i));
            if (x != null) x.release();
        }
        return g;
    }

    /** Explicit failure of the preparing generation (e.g. a reload that threw). */
    public synchronized void abort() {
        Generation<I> g = preparing;
        if (g != null) {
            g.release();
            preparing = null;
            discardedUnpublished.incrementAndGet();
        }
    }

    public Generation<I> preparing() { return preparing; }
    public Generation<I> published() { return published; }
    public Generation<I> get(int id) { return gens.get(id); }
    public Map<Integer, Generation<I>> all() { return gens; }

    /** Generation for a recipe object constructed now. */
    public int genForNew() {
        Generation<I> p = preparing;
        if (p != null) return p.id;
        Generation<I> pub = published;
        return pub != null ? pub.id : 0;
    }

    /** Generation for a caller without a recipe: the load in progress once its tags exist, else the published one. */
    public int genForContextless() {
        Generation<I> p = preparing;
        if (p != null && p.tagsReady()) return p.id;
        if (published != null) return published.id;
        return p != null ? p.id : 0;
    }

    /** null = PENDING. A discarded generation answers from its cache, otherwise from the published one. */
    public Generation.Resolved<I> resolve(int genId, String tag) {
        Generation<I> g = gens.get(genId);
        if (g != null && g.state == Generation.State.DISCARDED) {
            Generation.Resolved<I> c = g.cached(tag);
            if (c != null) return c;
            g = null;
        }
        if (g == null) {
            if (genId != 0) staleFallbacks.incrementAndGet();
            g = published != null ? published : preparing;
            if (g == null) {
                noGeneration.incrementAndGet();
                return null;
            }
        }
        return g.resolve(tag);
    }

    /** Collects every decision that may be written now: earlier unsaved ones + those of PUBLISHED generations. */
    public synchronized Map<String, TagConfig.Decision> drainForSave() {
        Map<String, TagConfig.Decision> all = new LinkedHashMap<>(unsaved);
        unsaved.clear();
        for (Generation<I> g : gens.values().stream().sorted(Comparator.comparingInt(x -> x.id)).toList()) {
            if (g.state != Generation.State.PUBLISHED) continue;
            for (String k : List.copyOf(g.decisions.keySet())) {
                TagConfig.Decision d = g.decisions.remove(k);
                if (d != null) all.put(k, d);
            }
        }
        return all;
    }

    /** Puts decisions back after a failed / refused save (kept for the next controlled save point). */
    public synchronized void returnUnsaved(Map<String, TagConfig.Decision> d) {
        d.forEach(unsaved::putIfAbsent);
    }

    public synchronized int pendingCount() {
        int n = unsaved.size();
        for (Generation<I> g : gens.values()) if (g.state == Generation.State.PUBLISHED) n += g.decisions.size();
        return n;
    }
}
