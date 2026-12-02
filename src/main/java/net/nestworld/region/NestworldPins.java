package net.nestworld.region;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.IModFileInfo;
import net.minecraftforge.forgespi.language.IModInfo;
import net.minecraftforge.forgespi.language.ModFileScanData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Registry of entity / block-entity types (and mod namespaces) pinned to main-thread ticking.
 *
 * <p>Pinning is a TICK-EXECUTION compatibility mechanism (final-goal item 5): it prevents the
 * selected block-entity / entity ticks from running in region-parallel execution — they tick on
 * the main thread as vanilla would, at the cost of that type's parallelism. A pinned entity type
 * is never assigned to any region (see {@link BoundaryEntityTransfer}); the main thread ticks it
 * alongside players (see {@link NestworldRegionSystem#tickPinnedEntitiesOnMain}).
 *
 * <p>It does NOT by itself serialize arbitrary callbacks, capability invocations, block updates
 * (neighbour/shape/place/remove callbacks), scheduled or random ticks, block events, Forge events,
 * or any other synchronous execution originating outside the pinned tick path — those still run
 * on whichever thread reaches them (CORE-PIN-DOMAIN-COMPLETENESS-001, contract decided 2026-10-28).
 *
 * <p>The hot check {@link #isPinned(EntityType)} is an identity-set lookup; the
 * persisted form is the type's registry id, one per line in
 * {@code <world>/data/nestworld-pins.txt} (human-editable). Ids that do not
 * resolve to a registered type (mod absent this boot) are kept so a round-trip
 * does not silently drop them.
 */
public final class NestworldPins {

    private static final Logger LOGGER = LogManager.getLogger("NestWorld/Pins");

    /** Fast path: resolved entity types, checked per entity each tick. */
    private final Set<EntityType<?>> pinnedTypes = ConcurrentHashMap.newKeySet();
    /** Source of truth for persistence and listing (includes unresolved ids). */
    private final Set<ResourceLocation> pinnedIds = ConcurrentHashMap.newKeySet();

    /** Pinned block-entity type ids (e.g. {@code minecraft:hopper}). The BE
     *  phase compares against {@code TickingBlockEntity.getType()}, which is the
     *  registry id string, so these are stored as strings directly. */
    /**
     * BEPOLICY-001: version of everything {@code NestworldDimensionRegion.blockEntityPolicy} reads (pinnedBeIds,
     * pinnedMods, pinModExceptions, cascadeSafeBeIds, pinnedBePositions). Bumped AFTER every mutation by the
     * sets themselves ({@link VersionedKeySet} — so no mutator, present or future, can forget it) and by the
     * position pin/unpin methods. Readers sample it BEFORE computing a policy, so a decision cached with version v
     * is reused only while nothing changed since v was read.
     */
    private final java.util.concurrent.atomic.AtomicLong policyVersion = new java.util.concurrent.atomic.AtomicLong();

    public long bePolicyVersion() { return policyVersion.get(); }

    private void bumpPolicyVersion() {
        if (!NestworldTuning.BE_POLICY_CACHE_TEST_SUPPRESS_BUMP) policyVersion.incrementAndGet();
    }

    /** ConcurrentHashMap key set whose every mutation (add/remove/clear/bulk/iterator.remove) bumps {@link #policyVersion}. */
    private final class VersionedKeySet extends java.util.AbstractSet<String> {
        private final Set<String> d = ConcurrentHashMap.newKeySet();
        @Override public boolean contains(Object o) { return d.contains(o); }
        @Override public int size() { return d.size(); }
        @Override public boolean isEmpty() { return d.isEmpty(); }
        @Override public boolean add(String e) { boolean r = d.add(e); if (r) bumpPolicyVersion(); return r; }
        @Override public boolean remove(Object o) { boolean r = d.remove(o); if (r) bumpPolicyVersion(); return r; }
        @Override public void clear() { d.clear(); bumpPolicyVersion(); }
        @Override public java.util.Iterator<String> iterator() {
            java.util.Iterator<String> it = d.iterator();
            return new java.util.Iterator<>() {
                @Override public boolean hasNext() { return it.hasNext(); }
                @Override public String next() { return it.next(); }
                @Override public void remove() { it.remove(); bumpPolicyVersion(); }
            };
        }
    }

    private final Set<String> pinnedBeIds = new VersionedKeySet(); // BEPOLICY-001: every mutation bumps policyVersion
    private Path beFile;

    /**
     * Block-entity type ids the operator has explicitly asserted are
     * "cascade-safe": their {@code serverTick()} never mutates a block
     * position other than its own and never triggers a redstone/piston
     * update or a neighbour-chunk inventory access (the same reach a hopper
     * or piston has). This is a trust boundary the code cannot verify —
     * marking an unsafe type reintroduces exactly the cross-region tick
     * race the region border band exists to prevent.
     *
     * <p>Types in this set bypass the border-band inset check in
     * {@code NestworldRegionSystem#runBlockEntityPhase} (routed to their
     * true owning region even inside a border band) and their block-tick
     * heat is excluded from the split-veto calculation in
     * {@link RegionSplitManager} — letting a dense, otherwise-inseparable
     * cluster of known-safe machines actually split. Default is empty: zero
     * behaviour change until an operator opts a type in. */
    private final Set<String> cascadeSafeBeIds = new VersionedKeySet(); // BEPOLICY-001: every mutation bumps policyVersion
    private Path cascadeSafeBeFile;

    /** Pinned mod namespaces: tick pinning applied to every entity AND block-entity type
     *  attributed to these mods. Not a guarantee that all code belonging to the mod executes on
     *  the server thread (see the class javadoc). */
    private final Set<String> pinnedMods = new VersionedKeySet(); // BEPOLICY-001: every mutation bumps policyVersion
    /** AE2-DEMAIN-001 B8 (generic): block-entity types excluded from their mod's pin ("pin this mod except these types").
     *  An explicit per-type BE pin still wins. Persisted in nestworld-pinmod-exceptions.txt. */
    private final Set<String> pinModExceptions = new VersionedKeySet(); // BEPOLICY-001: every mutation bumps policyVersion
    private Path pinModExceptionsFile;
    private Path modFile;
    private Path errorCountsFile;

    // -----------------------------------------------------------------------
    // CORE-PINS-CONFIG-001 / CORE-PINS-SESSION-001: pin ORIGINS.
    // The effective sets above (pinnedIds/pinnedTypes, pinnedBeIds, pinnedMods) stay the ONLY thing scheduling reads;
    // origins are bookkeeping on top: world = the <world>/data files (persisted, mutable by commands/auto-pin),
    // config = read-only base pins from config/nestworld/*.txt, session = NestworldApi.pinModForSession (this JVM only).
    // notPersisted* holds every effective entry that has NO world origin — the world-file savers skip exactly those,
    // so config/session pins are never written back into the world.
    // -----------------------------------------------------------------------
    public static final String BASE_MODS_FILE = "pinned-mods.txt";
    public static final String BASE_BE_FILE = "pinned-block-entities.txt";
    public static final String BASE_ENTITIES_FILE = "pinned-entities.txt";
    private final Set<String> baseMods = ConcurrentHashMap.newKeySet();
    private final Set<String> baseBeIds = ConcurrentHashMap.newKeySet();
    private final Set<String> baseEntityIds = ConcurrentHashMap.newKeySet();
    private final Set<String> notPersistedMods = ConcurrentHashMap.newKeySet();
    private final Set<String> notPersistedBeIds = ConcurrentHashMap.newKeySet();
    private final Set<String> notPersistedEntityIds = ConcurrentHashMap.newKeySet();
    /** Self-test only: replaces config/nestworld. */
    private Path baseConfigDirOverride;

    /**
     * CORE-PINS-SESSION-001: JVM-wide registry of session mod pins requested through
     * {@code NestworldApi.pinModForSession}. Requests are recorded here first (so a request made before any pins
     * instance has loaded is simply queued), then applied to the live instance — immediately if one has loaded its
     * mod pins, otherwise by {@link #loadMods} when it does. Never persisted.
     */
    static final class SessionPinRegistry {
        final ConcurrentHashMap<String, String> requested = new ConcurrentHashMap<>();
        volatile NestworldPins live;

        boolean request(String namespace, String reason) {
            if (namespace == null) return false;
            String ns = namespace.trim();
            if (ns.isEmpty() || !ResourceLocation.isValidNamespace(ns)) return false;
            String why = reason == null || reason.isBlank() ? "unspecified" : clean(reason.trim());
            requested.putIfAbsent(ns, why);
            NestworldPins p = live;
            if (p != null) p.applySessionPin(ns, requested.getOrDefault(ns, why));
            return true;
        }

        SessionReleaseResult release(String namespace, String reasonPrefix) {
            if (namespace == null) return SessionReleaseResult.NOT_SESSION;
            String ns = namespace.trim();
            String reason = requested.get(ns);
            if (reason == null) return SessionReleaseResult.NOT_SESSION;
            if (reasonPrefix != null && !reason.startsWith(reasonPrefix)) return SessionReleaseResult.NOT_OWNER;
            NestworldPins p = live;
            if (p == null) {
                return requested.remove(ns, reason) ? SessionReleaseResult.RELEASED : SessionReleaseResult.NOT_SESSION;
            }
            boolean still;
            synchronized (p) {   // same lock applySessionPin / pinMod / unpinMod / saveMods take
                if (!requested.remove(ns, reason)) return SessionReleaseResult.NOT_SESSION;
                boolean world = p.pinnedMods.contains(ns) && !p.notPersistedMods.contains(ns);
                boolean config = p.baseMods.contains(ns);
                still = world || config;
                if (!still) {
                    p.pinnedMods.remove(ns);   // effective set: bumps the policy version like a runtime unpin
                    p.notPersistedMods.remove(ns);
                }
            }
            LOGGER.info("Session pin released: mod '{}' ({}){}", ns, reason, still ? ", still pinned by world/config" : "");
            return still ? SessionReleaseResult.RELEASED_STILL_PINNED : SessionReleaseResult.RELEASED;
        }

        boolean isPinned(String namespace) {
            if (namespace == null) return false;
            String ns = namespace.trim();
            NestworldPins p = live;
            return p != null ? p.pinnedMods.contains(ns) : requested.containsKey(ns);
        }
    }

    static final SessionPinRegistry SESSION_PINS = new SessionPinRegistry();
    private SessionPinRegistry sessionPins = SESSION_PINS;

    /** {@code NestworldApi.pinModForSession}: see there. Never throws. */
    public static boolean requestSessionModPin(String namespace, String reason) {
        try {
            return SESSION_PINS.request(namespace, reason);
        } catch (Throwable t) {
            LOGGER.warn("Session pin request for '{}' failed: {}", namespace, t.toString());
            return false;
        }
    }

    /** {@code NestworldApi.isModPinned}: pinned by any origin (before pins are loaded: only queued session pins). */
    public static boolean isModPinnedAnyOrigin(String namespace) {
        try {
            return SESSION_PINS.isPinned(namespace);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Result of {@link #releaseSessionModPin}. */
    public enum SessionReleaseResult {
        /** No session pin for this namespace. */
        NOT_SESSION,
        /** A session pin exists but its reason does not start with the caller's prefix (another owner, e.g. an addon). */
        NOT_OWNER,
        /** Session pin removed; the namespace no longer ticks on main from the next tick. */
        RELEASED,
        /** Session pin removed; the namespace stays pinned by its world and/or config origin. */
        RELEASED_STILL_PINNED
    }

    /**
     * INSPECTOR-001: removes a session pin whose reason starts with {@code reasonPrefix} (the inspector only removes
     * the session pins it created itself; a session pin requested by an addon is never removed here). Same effect on
     * scheduling as a runtime unpin of a world pin: the effective set changes, the policy version bumps, the next
     * tick uses it. World and config origins are untouched. Never throws for a valid namespace.
     */
    public static SessionReleaseResult releaseSessionModPin(String namespace, String reasonPrefix) {
        try {
            return SESSION_PINS.release(namespace, reasonPrefix);
        } catch (Throwable t) {
            LOGGER.warn("Session pin release for '{}' failed: {}", namespace, t.toString());
            return SessionReleaseResult.NOT_SESSION;
        }
    }

    /** Unmodifiable snapshot of accepted session pin requests, namespace → reason. */
    public static Map<String, String> sessionModPins() {
        return java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(SESSION_PINS.requested));
    }

    /** Applies one session pin to this instance (same path as a runtime {@code /nestworld pinmod}: the effective
     *  {@link #pinnedMods} set, which bumps the policy version; takes effect from the next tick). Not persisted. */
    private void applySessionPin(String ns, String reason) {
        synchronized (this) {
            if (pinnedMods.contains(ns)) {
                return; // already pinned (world/config, or this session pin) — origin unchanged, nothing to log
            }
            notPersistedMods.add(ns); // BEFORE the effective add, under the same lock saveMods takes
            pinnedMods.add(ns);
        }
        LOGGER.info("Session pin: mod '{}' ticks on main for this run ({})", ns, reason);
    }

    private Path baseConfigDir() {
        if (baseConfigDirOverride != null) return baseConfigDirOverride;
        try {
            return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().resolve("nestworld");
        } catch (Throwable t) {
            return null;
        }
    }

    /** Reads one optional config/nestworld file: same syntax as the world files (trimmed, blank and {@code #}
     *  lines skipped). Missing file → empty list, no log. */
    private List<String> readBaseFile(String name) {
        Path dir = baseConfigDir();
        if (dir == null) return List.of();
        Path f = dir.resolve(name);
        if (!Files.isRegularFile(f)) return List.of();
        List<String> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(f)) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")) out.add(t);
            }
        } catch (IOException e) {
            LOGGER.warn("Could not read base pins file {}: {}", f, e.toString());
        }
        return out;
    }

    /** Origins of a mod pin, e.g. {@code "world"}, {@code "config"}, {@code "world+session"}; empty when not pinned. */
    public String modPinOrigins(String namespace) {
        String ns = namespace.trim();
        if (!pinnedMods.contains(ns)) return "";
        return origins(!notPersistedMods.contains(ns), baseMods.contains(ns), sessionPins.requested.containsKey(ns));
    }

    /** Origins of a block-entity type pin ({@code "world"}, {@code "config"}, {@code "world+config"}); empty when not pinned. */
    public String bePinOrigins(String typeId) {
        ResourceLocation rl = ResourceLocation.tryParse(typeId.trim());
        String id = rl == null ? typeId.trim() : rl.toString();
        if (!pinnedBeIds.contains(id)) return "";
        return origins(!notPersistedBeIds.contains(id), baseBeIds.contains(id), false);
    }

    /** Origins of an entity type pin ({@code "world"}, {@code "config"}, {@code "world+config"}); empty when not pinned. */
    public String entityPinOrigins(String idStr) {
        ResourceLocation id = ResourceLocation.tryParse(idStr.trim());
        if (id == null || !pinnedIds.contains(id)) return "";
        String s = id.toString();
        return origins(!notPersistedEntityIds.contains(s), baseEntityIds.contains(s), false);
    }

    /** Reason given by the addon that requested a session pin for {@code namespace}, or null. */
    public String sessionPinReason(String namespace) {
        return sessionPins.requested.get(namespace.trim());
    }

    private static String origins(boolean world, boolean config, boolean session) {
        StringBuilder sb = new StringBuilder();
        if (world) sb.append("world");
        if (config) sb.append(sb.length() > 0 ? "+" : "").append("config");
        if (session) sb.append(sb.length() > 0 ? "+" : "").append("session");
        return sb.toString();
    }

    // Auto-pin: when an entity type repeatedly throws on a region thread, pin it
    // to main so one bad mod can't keep crashing a region. OFF by default — a
    // transient race (e.g. the historical "tick error: null") could otherwise
    // pin a common type and silently serialise it (a TNT-minecart lag machine
    // would land back on main). Opt in with -Dnestworld.autoPin=true.
    private final boolean autoPin;
    private final int autoPinThreshold;
    /** Caught-elsewhere errors (tick-loop catch-and-continue, player-tick catches) pin the offending mod sooner than
     *  own-tick errors: the tick-loop circuit breaker gives up after 6 failures within 60 s, so a threshold of 20 could
     *  never fire before a full crash. Owner 2026-11-10: lower it. {@code -Dnestworld.autoPinCallbackThreshold}. */
    static final int CALLBACK_AUTO_PIN_THRESHOLD = Math.max(1, Integer.getInteger("nestworld.autoPinCallbackThreshold", 3));
    private final ConcurrentHashMap<EntityType<?>, AtomicInteger> errorCounts =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> beErrorCounts =
            new ConcurrentHashMap<>();

    /** Auto-pin, mod-namespace variant: for a Throwable caught somewhere that ISN'T an
     *  entity's or block-entity's own tick call (e.g. a player-tick catch whose real cause
     *  is a mod's GUI/menu code racing its own background state across threads -- see
     *  "toms_storage TerminalSyncManager ConcurrentModificationException", 2026-09-07 --
     *  neither {@link #noteEntityTickError} nor {@link #noteBlockEntityTickError} ever see
     *  this class of bug, because the throwing frame belongs to neither ticking entity type).
     *  Keyed by mod id resolved from the stack trace via {@link #resolveModId}, threshold-pinned
     *  through the same {@link #pinnedMods} set {@code /nestworld pinmod} uses. */
    private final ConcurrentHashMap<String, AtomicInteger> modCallbackErrorCounts =
            new ConcurrentHashMap<>();

    /** Throttle for {@link #saveErrorCounts()}: a bug firing many times per second (the
     *  toms_storage storm that motivated this whole file was ~1 call/tick in bursts) would
     *  otherwise do a synchronous full-file rewrite on EVERY occurrence, on whatever thread
     *  caught it -- for the main-thread player-tick catch, that's a self-inflicted tick spike
     *  from the diagnostic code meant to survive one. Capped to at most one write/second;
     *  losing up to a second of the most recent increments on a true crash is an acceptable
     *  trade against turning error-storm handling into its own performance incident. */
    private final java.util.concurrent.atomic.AtomicLong lastErrorCountsSaveNanos =
            new java.util.concurrent.atomic.AtomicLong();
    private static final long ERROR_COUNTS_SAVE_INTERVAL_NANOS = 1_000_000_000L;

    /** Lazily-built, cached class-name -> mod-id map, from every loaded mod's ASM scan data.
     *  Built once on first use (nothing here runs unless auto-pin is on), not at construction --
     *  {@code ModList.get()} isn't populated yet this early in some call orders. */
    private static final AtomicReference<Map<String, String>> CLASS_TO_MOD_ID = new AtomicReference<>();

    /**
     * Why a given pin exists: captured once, at the moment the pin actually fires, so an
     * operator running {@code /nestworld pinreason <key>} days later gets the real triggering
     * exception instead of having to go spelunking through old log files (which may have
     * rotated away). Purely informational -- never consulted to decide whether something IS
     * pinned; {@link #pinnedTypes}/{@link #pinnedBeIds}/{@link #pinnedMods} remain sole source
     * of truth for that. Keyed identically to the error-count maps ({@code "kind:key"}, e.g.
     * {@code "mod:toms_storage"}) so the two files line up.
     */
    public record PinReason(String kind, String key, String mechanism, int errorCount,
                             int threshold, String exceptionClass, String exceptionMessage,
                             String topFrame, long timestampMillis,
                             // CORE-AUTOPIN-DIAGNOSTICS-001: link to the AUTO_PIN_<KIND> log line, root cause, context
                             String reasonId, String rootCauseClass, String rootCauseMessage, String causeChain,
                             String context, long firstFailureMillis) {
        /** Pre-diagnostics form (old pin-reasons lines, manual / carried-over reasons). */
        public PinReason(String kind, String key, String mechanism, int errorCount, int threshold, String exceptionClass,
                         String exceptionMessage, String topFrame, long timestampMillis) {
            this(kind, key, mechanism, errorCount, threshold, exceptionClass, exceptionMessage, topFrame, timestampMillis,
                    "", "", "", "", "", 0L);
        }

        /** Human-readable one-paragraph explanation, for chat/RCON output. */
        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(kind).append(' ').append(key).append(" was pinned after ")
                    .append(errorCount).append('/').append(threshold)
                    .append(" errors (").append(mechanism).append(')');
            if (!exceptionClass.isEmpty()) {
                sb.append(" -- last seen: ").append(exceptionClass);
                if (!exceptionMessage.isEmpty() && !"null".equals(exceptionMessage)) {
                    sb.append(": ").append(exceptionMessage);
                }
                if (!topFrame.isEmpty()) sb.append(" at ").append(topFrame);
            }
            if (!rootCauseClass.isEmpty() && !rootCauseClass.equals(exceptionClass)) {
                sb.append(" -- root cause: ").append(rootCauseClass);
                if (!rootCauseMessage.isEmpty() && !"null".equals(rootCauseMessage)) sb.append(": ").append(rootCauseMessage);
            }
            if (!context.isEmpty()) sb.append(" [").append(context).append(']');
            if (!reasonId.isEmpty()) sb.append(" reasonId=").append(reasonId);
            long ageSec = Math.max(0, (System.currentTimeMillis() - timestampMillis) / 1000L);
            sb.append(" (").append(formatAge(ageSec)).append(" ago)");
            return sb.toString();
        }

        private static String formatAge(long sec) {
            if (sec < 60) return sec + "s";
            if (sec < 3600) return (sec / 60) + "m";
            if (sec < 86400) return (sec / 3600) + "h";
            return (sec / 86400) + "d";
        }
    }

    private final ConcurrentHashMap<String, PinReason> pinReasons = new ConcurrentHashMap<>();
    private Path pinReasonsFile;

    /** True when auto-pin is enabled (lets the BE phase skip wrapping tickers). */
    public boolean isAutoPinEnabled() { return autoPin; }

    private Path file;

    public NestworldPins() {
        this(Boolean.parseBoolean(System.getProperty("nestworld.autoPin", "false")),
                Integer.getInteger("nestworld.autoPinThreshold", 20));
    }

    /** Test constructor: explicit auto-pin settings, no system-property read. */
    NestworldPins(boolean autoPin, int autoPinThreshold) {
        this.autoPin = autoPin;
        this.autoPinThreshold = autoPinThreshold;
    }

    /** True when no entity pin is active — lets callers skip the pinned pass. */
    public boolean isEmpty() {
        return pinnedIds.isEmpty() && pinnedMods.isEmpty();
    }

    public boolean isPinned(EntityType<?> type) {
        if (!pinnedTypes.isEmpty() && pinnedTypes.contains(type)) return true;
        if (!pinnedMods.isEmpty()) {
            ResourceLocation k = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            return k != null && pinnedMods.contains(k.getNamespace());
        }
        return false;
    }

    /** True when no block-entity pin is active — lets the BE phase skip the check. */
    public boolean isBeEmpty() {
        return pinnedBeIds.isEmpty() && pinnedMods.isEmpty();
    }

    /** {@code typeId} is {@link TickingBlockEntity#getType()} (a registry id string). */
    public boolean isBePinned(String typeId) {
        if (!pinnedBeIds.isEmpty() && pinnedBeIds.contains(typeId)) return true;
        if (!pinModExceptions.isEmpty() && pinModExceptions.contains(typeId)) return false;
        if (!pinnedMods.isEmpty()) {
            int c = typeId.indexOf(':');
            String ns = c < 0 ? "minecraft" : typeId.substring(0, c);
            return pinnedMods.contains(ns);
        }
        return false;
    }

    /**
     * CORE-PINZONE-001 (minimal, position form): runtime block-entity POSITION pins. A block entity at a pinned position
     * ticks on main exactly like a pinned type, whatever its type. Generic — the core does not know why a position is
     * pinned; a caller (typically a compatibility layer) pins the positions a main-thread host reaches into (e.g. the
     * block next to an automation port), so both sides run on one thread. Reference-counted per (dimension, position):
     * several callers may pin the same position; it stays pinned until every pin is released. Runtime state only —
     * never persisted (the callers re-derive it on load).
     */
    private final ConcurrentHashMap<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>,
            ConcurrentHashMap<Long, Integer>> pinnedBePositions = new ConcurrentHashMap<>();
    private final AtomicInteger pinnedBePositionCount = new AtomicInteger();

    /** Adds one reference to the position pin at {@code pos} in {@code dimension}. Safe from any thread. */
    public void pinBlockEntityPosition(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, long pos) {
        pinnedBePositions.computeIfAbsent(dimension, d -> new ConcurrentHashMap<>()).compute(pos, (k, v) -> {
            if (v == null) pinnedBePositionCount.incrementAndGet();
            return v == null ? 1 : v + 1;
        });
        // BEPOLICY-002: no policyVersion bump — the BE policy cache holds the TYPE part only and reads position pins live
    }

    /** Releases one reference; the position is unpinned when the last reference is released. Safe from any thread. */
    public void unpinBlockEntityPosition(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, long pos) {
        ConcurrentHashMap<Long, Integer> m = pinnedBePositions.get(dimension);
        if (m == null) return;
        m.computeIfPresent(pos, (k, v) -> {
            if (v > 1) return v - 1;
            pinnedBePositionCount.decrementAndGet();
            return null;
        });
        // BEPOLICY-002: no policyVersion bump — the BE policy cache holds the TYPE part only and reads position pins live
    }

    /** True when no position pin exists anywhere — lets the BE phase skip the per-position lookup. */
    public boolean isBePositionPinEmpty() {
        return pinnedBePositionCount.get() == 0;
    }

    public boolean isBePositionPinned(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, long pos) {
        if (pinnedBePositionCount.get() == 0) return false;
        ConcurrentHashMap<Long, Integer> m = pinnedBePositions.get(dimension);
        return m != null && m.containsKey(pos);
    }

    public int bePositionPinCount() {
        return pinnedBePositionCount.get();
    }

    /** True when no cascade-safe block-entity type is marked — lets callers skip the check. */
    public boolean isCascadeSafeBeEmpty() {
        return cascadeSafeBeIds.isEmpty();
    }

    /** {@code typeId} is {@link net.minecraft.world.level.block.entity.TickingBlockEntity#getType()}
     *  (a registry id string). True only for types explicitly marked cascade-safe — no mod-level
     *  bulk variant, deliberately: this is a stronger per-type safety assertion than a pin. */
    public boolean isCascadeSafeBe(String typeId) {
        return cascadeSafeBeIds.contains(typeId);
    }

    /** Sorted cascade-safe block-entity ids, for {@code /nestworld} admin commands and the file. */
    public List<String> cascadeSafeBeList() {
        return new ArrayList<>(new TreeSet<>(cascadeSafeBeIds));
    }

    /**
     * Marks {@code idStr} as cascade-safe. Returns null on success, or an error message if the id
     * is malformed or names no registered block-entity type. Does not require the type to be
     * currently loaded (mirrors {@link #pin}'s tolerance for "kept but inactive" ids).
     */
    public String markCascadeSafe(String idStr) {
        ResourceLocation id = ResourceLocation.tryParse(idStr);
        if (id == null) return "Not a valid id: " + idStr;
        if (BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(id).isEmpty()) {
            return "No such block-entity type: " + id;
        }
        cascadeSafeBeIds.add(id.toString());
        saveCascadeSafeBe();
        return null;
    }

    /** Unmarks a cascade-safe block-entity id; returns true if it was marked. */
    public boolean unmarkCascadeSafe(String idStr) {
        ResourceLocation id = ResourceLocation.tryParse(idStr);
        if (id == null) return false;
        boolean removed = cascadeSafeBeIds.remove(id.toString());
        if (removed) saveCascadeSafeBe();
        return removed;
    }

    /** Auto-pin: adds a WORLD-origin mod pin and persists it; false when the namespace was already pinned. */
    private synchronized boolean addWorldModPin(String ns) {
        if (!pinnedMods.add(ns)) return false;
        saveMods();
        return true;
    }

    /** Sorted pinned mod namespaces (effective: all origins), for {@code /nestworld pins} and the file. */
    public List<String> modList() {
        return new ArrayList<>(new TreeSet<>(pinnedMods));
    }

    /** Pins every entity and block entity from {@code namespace} (world origin: persisted to the world file). A
     *  namespace already pinned only by config/session gains a world entry; scheduling is unchanged. */
    public void pinMod(String namespace) {
        String ns = namespace.trim();
        synchronized (this) {
            boolean changed = notPersistedMods.remove(ns);
            changed |= pinnedMods.add(ns);
            if (changed) saveMods();
        }
    }

    /** Removes the WORLD-origin pin of a mod namespace; returns true if a world entry was removed. A config (base)
     *  or session pin is never removed here: the namespace stays pinned (check {@link #modPinOrigins} afterwards). */
    public boolean unpinMod(String namespace) {
        String ns = namespace.trim();
        synchronized (this) {
            if (!pinnedMods.contains(ns) || notPersistedMods.contains(ns)) return false; // not pinned / no world entry
            if (baseMods.contains(ns) || sessionPins.requested.containsKey(ns)) {
                notPersistedMods.add(ns); // world entry gone, still pinned by config/session
            } else {
                pinnedMods.remove(ns);
            }
            saveMods();
            return true;
        }
    }

    /** Sorted block-entity pin ids, for {@code /nestworld pins} and the file. */
    public List<String> beList() {
        return new ArrayList<>(new TreeSet<>(pinnedBeIds));
    }

    /** Sorted registry ids of all pins, for {@code /nestworld pins} and the file. */
    public List<String> list() {
        Set<String> sorted = new TreeSet<>();
        for (ResourceLocation id : pinnedIds) sorted.add(id.toString());
        return new ArrayList<>(sorted);
    }

    /**
     * Pins the given entity-type id (e.g. {@code minecraft:zombie}). Returns
     * null on success, or an error message if the id is malformed or names no
     * registered entity type.
     */
    public String pin(String idStr) {
        ResourceLocation id = ResourceLocation.tryParse(idStr);
        if (id == null) return "Not a valid id: " + idStr;
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        if (type != null) {
            notPersistedEntityIds.remove(id.toString()); // a config-only pin gains a world entry
            pinnedIds.add(id);
            pinnedTypes.add(type);
            save();
            return null;
        }
        if (BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(id).isPresent()) {
            notPersistedBeIds.remove(id.toString());
            pinnedBeIds.add(id.toString());
            saveBe();
            return null;
        }
        return "No such entity or block-entity type: " + id;
    }

    /**
     * Records that an entity of {@code type} threw while ticking on a region
     * thread. When auto-pin is enabled and a type crosses the error threshold,
     * it is pinned to the main thread and {@code true} is returned. Thread-safe
     * (called from region threads). No-op unless {@code -Dnestworld.autoPin=true}.
     *
     * @param t the throwable that triggered this call, for {@link #getPinReason} reporting;
     *          may be {@code null} (report will just omit exception detail).
     */
    public boolean noteEntityTickError(EntityType<?> type, Throwable t) {
        return noteEntityTickError(type, t, AutoPinDiagnostics.context(null, null));
    }

    /** As {@link #noteEntityTickError(EntityType, Throwable)}, with the failure context for the diagnostics. */
    public boolean noteEntityTickError(EntityType<?> type, Throwable t, String context) {
        if (!autoPin || type == null || pinnedTypes.contains(type)) return false;
        int count = errorCounts.computeIfAbsent(type, k -> new AtomicInteger()).incrementAndGet();
        saveErrorCountsThrottled(); // persist progress -- see saveErrorCounts()/throttle javadoc
        ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        AutoPinDiagnostics.onFailure("entity", String.valueOf(id), context, t, count, autoPinThreshold);
        if (count < autoPinThreshold) return false;
        if (!pinnedTypes.add(type)) return false; // pinned concurrently
        pinnedIds.add(id);
        save();
        String reasonId = AutoPinDiagnostics.onPin("entity", String.valueOf(id), context, t, count);
        recordPinReason("entity", String.valueOf(id), "own-tick error (region thread)", count, t, reasonId, context);
        LOGGER.warn("AUTO-PINNED {} to the main thread after {} region-thread tick "
                + "errors — it now ticks on main (vanilla parity) so a region thread "
                + "stops crashing on it. Restore parallelism with /nestworld unpin {} "
                + "once the cause is fixed.", id, count, id);
        return true;
    }

    /**
     * Records that a block entity of {@code typeId} (its
     * {@link net.minecraft.world.level.block.entity.TickingBlockEntity#getType()}
     * registry-id string) threw on a region thread. Pins the BE type to main at
     * the threshold. No-op unless auto-pin is enabled. Thread-safe.
     *
     * @param t the throwable that triggered this call, for {@link #getPinReason} reporting;
     *          may be {@code null} (report will just omit exception detail).
     */
    public boolean noteBlockEntityTickError(String typeId, Throwable t) {
        return noteBlockEntityTickError(typeId, t, AutoPinDiagnostics.context(null, null));
    }

    /** As {@link #noteBlockEntityTickError(String, Throwable)}, with the failure context for the diagnostics. */
    public boolean noteBlockEntityTickError(String typeId, Throwable t, String context) {
        if (!autoPin || typeId == null || pinnedBeIds.contains(typeId)) return false;
        int count = beErrorCounts.computeIfAbsent(typeId, k -> new AtomicInteger()).incrementAndGet();
        saveErrorCountsThrottled();
        AutoPinDiagnostics.onFailure("be", typeId, context, t, count, autoPinThreshold);
        if (count < autoPinThreshold) return false;
        if (!pinnedBeIds.add(typeId)) return false; // pinned concurrently
        saveBe();
        String reasonId = AutoPinDiagnostics.onPin("be", typeId, context, t, count);
        recordPinReason("be", typeId, "own-tick error (region thread)", count, t, reasonId, context);
        LOGGER.warn("AUTO-PINNED block entity {} to the main thread after {} region-thread "
                + "tick errors. Restore parallelism with /nestworld unpin {} once fixed.",
                typeId, count, typeId);
        return true;
    }

    /**
     * Records that {@code t} was caught somewhere that isn't an entity/BE's own tick call
     * (currently: the two player-tick catches in {@link NestworldDimensionRegion#tick}) and,
     * if its stack trace resolves to a loaded mod, counts an error against that mod's
     * namespace -- auto-pinning it (via the same {@link #pinMod} escape hatch
     * {@code /nestworld pinmod} uses) once the threshold is crossed. This is what
     * {@link #noteEntityTickError}/{@link #noteBlockEntityTickError} structurally cannot do:
     * those only ever see a throw during the misbehaving type's OWN tick; a mod whose GUI/menu
     * code races its own background state across threads (the toms_storage
     * ConcurrentModificationException this was built for) throws from inside a vanilla
     * player's tick, not its own -- so the type at fault was never the one ticking.
     * No-op unless auto-pin is enabled. Thread-safe.
     */
    public boolean noteCallbackError(Throwable t) {
        if (!autoPin || t == null) return false;
        String modId = resolveModId(t, pinnedMods::contains);
        if (modId == null || pinnedMods.contains(modId)) return false;
        int count = modCallbackErrorCounts.computeIfAbsent(modId, k -> new AtomicInteger()).incrementAndGet();
        saveErrorCountsThrottled();
        if (count < Math.min(autoPinThreshold, CALLBACK_AUTO_PIN_THRESHOLD)) return false;
        if (!addWorldModPin(modId)) return false; // pinned concurrently
        recordPinReason("mod", modId, "caught-elsewhere (cross-thread callback, not own tick)", count, t);
        LOGGER.warn("AUTO-PINNED mod {} to the main thread after {} errors attributed to its "
                + "code via caught-elsewhere stack traces (not its own entity/BE tick -- a "
                + "cross-thread race in its GUI/menu/background code). Restore parallelism "
                + "with /nestworld unpin {} once fixed.", modId, count, modId);
        return true;
    }

    /**
     * Best-effort: walks {@code t}'s stack trace top-down and returns the mod id owning the
     * first frame that belongs to a loaded mod's classes, or {@code null} if none does (pure
     * vanilla/Forge/JVM exception, or a mod not found in the scan -- e.g. Mixin-injected
     * synthetic frames). Built once, lazily, from every mod's ASM scan data -- cheap per call
     * after that (one HashMap get per frame), and this whole path only runs when auto-pin is
     * explicitly opted into.
     */
    private static String resolveModId(Throwable t) {
        return resolveModId(t, m -> false);
    }

    /**
     * Root-cause-first attribution (2026-11-10): a wrapper such as AE2's {@code ReportedException("Ticking GridNode")}
     * carries the ticking mod's frames on its own stack while the actual bug sits in the CAUSE (e.g. a
     * ConcurrentModificationException inside MasterfulMachinery). Walk the cause chain from the deepest cause outward and
     * return the first frame's mod that is not {@code skip}ped (already pinned) and is not a NestWorld compat module.
     */
    static String resolveModId(Throwable t, java.util.function.Predicate<String> skip) {
        Map<String, String> map = CLASS_TO_MOD_ID.get();
        if (map == null) {
            map = buildClassToModIdMap();
            CLASS_TO_MOD_ID.compareAndSet(null, map);
            map = CLASS_TO_MOD_ID.get();
        }
        List<Throwable> chain = new ArrayList<>();
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Throwable c = t; c != null && chain.size() < 16 && seen.add(c); c = c.getCause()) chain.add(c);
        for (int i = chain.size() - 1; i >= 0; i--) {
            for (StackTraceElement frame : chain.get(i).getStackTrace()) {
                String modId = map.get(frame.getClassName());
                if (modId == null || modId.startsWith("nestworld") || skip.test(modId)) continue;
                return modId;
            }
        }
        return null;
    }

    private static Map<String, String> buildClassToModIdMap() {
        Map<String, String> map = new java.util.HashMap<>();
        try {
            for (IModFileInfo fileInfo : ModList.get().getModFiles()) {
                List<IModInfo> mods = fileInfo.getMods();
                if (mods.isEmpty()) continue;
                String modId = mods.get(0).getModId();
                // Skip Minecraft/Forge/library "mods" themselves -- never worth auto-pinning,
                // and would otherwise shadow genuinely offending third-party classes if two
                // mod files happened to declare an overlapping class (jar-in-jar shading).
                if (modId.equals("minecraft") || modId.equals("forge")) continue;
                ModFileScanData scan = fileInfo.getFile().getScanResult();
                if (scan == null) continue;
                for (ModFileScanData.ClassData classData : scan.getClasses()) {
                    map.putIfAbsent(classData.clazz().getClassName(), modId);
                }
            }
        } catch (Throwable ignored) {
            // Best-effort diagnostic aid -- never let a scan-data quirk break tick error
            // logging itself. An empty map just means noteCallbackError never fires.
        }
        return map;
    }

    /** Unpins an id (entity or block-entity); returns true if it was pinned. */
    public boolean unpin(String idStr) {
        ResourceLocation id = ResourceLocation.tryParse(idStr);
        if (id == null) return false;
        String s = id.toString();
        // CORE-PINS-CONFIG-001: only the WORLD-origin entry is removable; a config (base) pin stays pinned.
        if (pinnedIds.contains(id)) {
            if (baseEntityIds.contains(s)) {
                if (notPersistedEntityIds.add(s)) { // had a world entry: drop it, base keeps the type pinned
                    save();
                    return true;
                }
            } else {
                boolean removed = pinnedIds.remove(id);
                BuiltInRegistries.ENTITY_TYPE.getOptional(id).ifPresent(pinnedTypes::remove);
                if (removed) {
                    save();
                    return true;
                }
            }
        }
        if (baseBeIds.contains(s)) {
            if (pinnedBeIds.contains(s) && notPersistedBeIds.add(s)) {
                saveBe();
                return true;
            }
            return false;
        }
        boolean removedBe = pinnedBeIds.remove(s);
        if (removedBe) saveBe();
        return removedBe;
    }

    // -----------------------------------------------------------------------
    // Persistence
    // -----------------------------------------------------------------------

    /** Loads pins from {@code file} (creating nothing if it is absent). */
    public void load(Path file) {
        this.file = file;
        pinnedIds.clear();
        pinnedTypes.clear();
        notPersistedEntityIds.clear();
        try {
            loadWorldEntityPins(file);
        } finally {
            loadBaseEntityPins();
        }
    }

    private void loadWorldEntityPins(Path file) {
        if (!Files.isRegularFile(file)) return;
        try {
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                ResourceLocation id = ResourceLocation.tryParse(trimmed);
                if (id == null) {
                    LOGGER.warn("Ignoring malformed pin id: {}", trimmed);
                    continue;
                }
                pinnedIds.add(id);
                BuiltInRegistries.ENTITY_TYPE.getOptional(id).ifPresentOrElse(
                        pinnedTypes::add,
                        () -> LOGGER.warn("Pinned id {} matches no loaded entity type "
                                + "(mod absent?) — kept but inactive", id));
            }
            if (!pinnedIds.isEmpty()) {
                LOGGER.info("Loaded {} pinned entity type(s): {} (origin=world)", pinnedIds.size(), list());
            }
        } catch (IOException e) {
            LOGGER.warn("Could not read pins file {}: {}", file, e.toString());
        }
    }

    // -----------------------------------------------------------------------
    // Self-test (NESTWORLD_AUTOPIN_TEST): deterministic check of the threshold
    // path without injecting real entity crashes into a live server.
    // -----------------------------------------------------------------------

    public static void selfTest() {
        NestworldPins p = new NestworldPins(true, 3);
        EntityType<?> type = EntityType.ARMOR_STAND;
        boolean below = p.noteEntityTickError(type, null) | p.noteEntityTickError(type, null); // 1,2 < 3
        boolean atThreshold = p.noteEntityTickError(type, null);                          // 3 -> pin
        boolean isPinnedNow = p.isPinned(type);
        boolean idempotent = !p.noteEntityTickError(type, null);                          // already pinned

        // Same threshold path for block-entity types (id strings).
        NestworldPins pb = new NestworldPins(true, 3);
        String be = "minecraft:hopper";
        boolean beBelow = pb.noteBlockEntityTickError(be, null) | pb.noteBlockEntityTickError(be, null);
        boolean beAt = pb.noteBlockEntityTickError(be, null);
        boolean beIsPinned = pb.isBePinned(be);
        boolean beIdem = !pb.noteBlockEntityTickError(be, null);

        // CORE-PINZONE-001 position pins: reference-counted per (dimension, position).
        NestworldPins pp = new NestworldPins(false, 3);
        var ow = net.minecraft.world.level.Level.OVERWORLD;
        long a = net.minecraft.core.BlockPos.asLong(1, 2, 3), b = net.minecraft.core.BlockPos.asLong(1, 2, 4);
        boolean posEmpty0 = pp.isBePositionPinEmpty();
        pp.pinBlockEntityPosition(ow, a);
        pp.pinBlockEntityPosition(ow, a);
        boolean posTwice = pp.isBePositionPinned(ow, a) && !pp.isBePositionPinned(ow, b)
                && !pp.isBePositionPinned(net.minecraft.world.level.Level.NETHER, a) && pp.bePositionPinCount() == 1;
        pp.unpinBlockEntityPosition(ow, a);
        boolean posStill = pp.isBePositionPinned(ow, a);
        pp.unpinBlockEntityPosition(ow, a);
        pp.unpinBlockEntityPosition(ow, a);                                                      // extra release: no-op
        boolean posGone = !pp.isBePositionPinned(ow, a) && pp.isBePositionPinEmpty() && pp.bePositionPinCount() == 0;
        boolean posOk = posEmpty0 && posTwice && posStill && posGone;
        LOGGER.info("[POSPIN SELF-TEST] {} (empty0={} twice={} stillAfterOneRelease={} goneAfterLast={})",
                posOk ? "PASS" : "FAIL", posEmpty0, posTwice, posStill, posGone);

        // CORE-AUTOPIN-DIAGNOSTICS-001: root cause through a wrapper, reasonId, context, file round-trip (new + old format)
        boolean diagOk = false;
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempFile("nw-pinreasons", ".txt");
            NestworldPins pd = new NestworldPins(true, 2);
            pd.loadPinReasons(tmp);
            Throwable wrapped = new RuntimeException("Ticking block entity",
                    new java.util.ConcurrentModificationException("root-cme"));
            pd.noteBlockEntityTickError("nw:selftest_be", wrapped, "dim=test pos=1,2,3 thread=selftest");
            pd.noteBlockEntityTickError("nw:selftest_be", wrapped, "dim=test pos=1,2,3 thread=selftest");
            PinReason r = pd.getPinReason("be", "nw:selftest_be");
            java.nio.file.Files.writeString(tmp, java.nio.file.Files.readString(tmp)
                    + "be:nw:legacy|own-tick error (region thread)|20|20|x.Y|msg|frame|1000\n");
            NestworldPins pl = new NestworldPins(true, 2);
            pl.loadPinReasons(tmp);
            PinReason back = pl.getPinReason("be", "nw:selftest_be"), legacy = pl.getPinReason("be", "nw:legacy");
            diagOk = r != null && r.reasonId().startsWith("AP-")
                    && r.rootCauseClass().equals("java.util.ConcurrentModificationException")
                    && r.causeChain().contains("RuntimeException") && r.causeChain().contains("root-cme")
                    && r.context().contains("pos=1,2,3") && r.firstFailureMillis() > 0
                    && back != null && back.reasonId().equals(r.reasonId())
                    && back.rootCauseClass().equals(r.rootCauseClass())
                    && legacy != null && legacy.reasonId().isEmpty() && legacy.errorCount() == 20;
            java.nio.file.Files.deleteIfExists(tmp);
        } catch (Exception e) {
            LOGGER.warn("[AUTOPIN-DIAG SELF-TEST] exception", e);
        }
        LOGGER.info("[AUTOPIN-DIAG SELF-TEST] {}", diagOk ? "PASS" : "FAIL");

        boolean ok = !below && atThreshold && isPinnedNow && idempotent
                && !beBelow && beAt && beIsPinned && beIdem && posOk && diagOk;
        LOGGER.info("[AUTOPIN SELF-TEST] {} (entity: below={} at={} pinned={} idem={}; "
                + "be: below={} at={} pinned={} idem={})", ok ? "PASS" : "FAIL",
                !below, atThreshold, isPinnedNow, idempotent,
                !beBelow, beAt, beIsPinned, beIdem);

        selfTestPersistence();
        selfTestBaseAndSessionPins();
    }

    private static List<String> pinFileEntries(Path f) throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isRegularFile(f)) return out;
        for (String l : Files.readAllLines(f)) {
            String t = l.trim();
            if (!t.isEmpty() && !t.startsWith("#")) out.add(t);
        }
        return out;
    }

    /**
     * CORE-PINS-CONFIG-001 / CORE-PINS-SESSION-001 self-test (same NESTWORLD_AUTOPIN_TEST flag): temp world files +
     * temp config/nestworld dir + a PRIVATE session registry (never the JVM-wide one, so the running server is not
     * touched). Namespaces are prefixed {@code nwselftest_} so their log lines are recognisable.
     */
    private static void selfTestBaseAndSessionPins() {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("nestworld-basepins-selftest");
            Path cfg = Files.createDirectories(dir.resolve("config-nestworld"));
            Files.write(cfg.resolve(BASE_MODS_FILE), List.of("# base pins", "", "  nwselftest_cfg  ", "nwselftest_both"));
            Files.write(cfg.resolve(BASE_BE_FILE), List.of("minecraft:hopper"));
            Files.write(cfg.resolve(BASE_ENTITIES_FILE), List.of("minecraft:armor_stand"));
            Path wMods = dir.resolve("world-mods.txt"), wBe = dir.resolve("world-be.txt"), wEnt = dir.resolve("world-ent.txt");
            Files.write(wMods, List.of("nwselftest_world", "nwselftest_both"));
            Files.write(wBe, List.of("minecraft:furnace"));
            Files.write(wEnt, List.of("minecraft:zombie"));

            SessionPinRegistry reg = new SessionPinRegistry();
            // queued before any pins instance has loaded
            boolean queued = reg.request("nwselftest_sess", "selftest-addon") && reg.isPinned("nwselftest_sess")
                    && reg.live == null && reg.request("nwselftest_world", "selftest-addon");
            boolean invalidRejected = !reg.request(null, "x") && !reg.request("  ", "x") && !reg.request("Bad NS", "x");

            NestworldPins p = new NestworldPins(false, 3);
            p.baseConfigDirOverride = cfg;
            p.sessionPins = reg;
            long v0 = p.bePolicyVersion();
            p.load(wEnt);
            p.loadBe(wBe);
            p.loadMods(wMods);
            boolean union = p.modList().equals(List.of("nwselftest_both", "nwselftest_cfg", "nwselftest_sess", "nwselftest_world"))
                    && p.beList().equals(List.of("minecraft:furnace", "minecraft:hopper"))
                    && p.list().equals(List.of("minecraft:armor_stand", "minecraft:zombie"))
                    && p.isPinned(EntityType.ARMOR_STAND) && p.isBePinned("minecraft:hopper")
                    && p.isBePinned("nwselftest_cfg:any_machine") && p.isBePinned("nwselftest_sess:any_machine")
                    && p.bePolicyVersion() > v0;
            boolean origins = p.modPinOrigins("nwselftest_both").equals("world+config")
                    && p.modPinOrigins("nwselftest_cfg").equals("config")
                    && p.modPinOrigins("nwselftest_sess").equals("session")
                    && p.modPinOrigins("nwselftest_world").equals("world+session")
                    && p.bePinOrigins("minecraft:hopper").equals("config") && p.bePinOrigins("minecraft:furnace").equals("world")
                    && p.entityPinOrigins("minecraft:armor_stand").equals("config")
                    && p.entityPinOrigins("minecraft:zombie").equals("world")
                    && reg.live == p && "selftest-addon".equals(p.sessionPinReason("nwselftest_sess"));

            // a world save (pinmod) must write world-origin entries only
            p.pinMod("nwselftest_extra");
            boolean notWritten = pinFileEntries(wMods).equals(List.of("nwselftest_both", "nwselftest_extra", "nwselftest_world"));

            // session pin: idempotent (no version bump, first reason kept), applied immediately when live, never saved
            long v1 = p.bePolicyVersion();
            boolean idem = reg.request("nwselftest_sess", "other-reason") && p.bePolicyVersion() == v1
                    && "selftest-addon".equals(p.sessionPinReason("nwselftest_sess"));
            boolean live = reg.request("nwselftest_live", "selftest-addon") && p.modPinOrigins("nwselftest_live").equals("session")
                    && p.bePolicyVersion() > v1 && reg.isPinned("nwselftest_live")
                    && reg.request("nwselftest_cfg", "selftest-addon") && p.modPinOrigins("nwselftest_cfg").equals("config+session");
            p.pinMod("nwselftest_extra2");
            boolean sessionNotSaved = !pinFileEntries(wMods).contains("nwselftest_live")
                    && !pinFileEntries(wMods).contains("nwselftest_sess");

            // unpin: config / session pins refuse, world entries removed (pin kept when another origin remains)
            boolean unpin = !p.unpinMod("nwselftest_cfg") && p.modPinOrigins("nwselftest_cfg").equals("config+session")
                    && !p.unpinMod("nwselftest_sess") && p.modPinOrigins("nwselftest_sess").equals("session")
                    && p.unpinMod("nwselftest_both") && p.modPinOrigins("nwselftest_both").equals("config")
                    && p.unpinMod("nwselftest_world") && p.modPinOrigins("nwselftest_world").equals("session")
                    && p.unpinMod("nwselftest_extra") && p.modPinOrigins("nwselftest_extra").isEmpty()
                    && !p.unpinMod("nwselftest_nope")
                    && pinFileEntries(wMods).equals(List.of("nwselftest_extra2"))
                    && !p.unpin("minecraft:hopper") && p.isBePinned("minecraft:hopper")
                    && p.unpin("minecraft:furnace") && !p.isBePinned("minecraft:furnace") && pinFileEntries(wBe).isEmpty()
                    && !p.unpin("minecraft:armor_stand") && p.isPinned(EntityType.ARMOR_STAND)
                    && p.unpin("minecraft:zombie") && !p.isPinned(EntityType.ZOMBIE) && pinFileEntries(wEnt).isEmpty();

            // a fresh instance (restart of the region system in the same JVM) re-applies base + session pins
            NestworldPins p2 = new NestworldPins(false, 3);
            p2.baseConfigDirOverride = cfg;
            p2.sessionPins = reg;
            p2.load(wEnt);
            p2.loadBe(wBe);
            p2.loadMods(wMods);
            boolean reload = p2.modList().equals(List.of("nwselftest_both", "nwselftest_cfg", "nwselftest_extra2",
                    "nwselftest_live", "nwselftest_sess", "nwselftest_world"))
                    && p2.modPinOrigins("nwselftest_world").equals("session") && reg.live == p2;

            // INSPECTOR-001 release: only the owner's own session pins; world/config origins survive
            long v2 = p2.bePolicyVersion();
            boolean release = reg.request("nwselftest_insp", "inspector: tester") && p2.modPinOrigins("nwselftest_insp").equals("session")
                    && reg.release("nwselftest_sess", "inspector:") == SessionReleaseResult.NOT_OWNER
                    && p2.modPinOrigins("nwselftest_sess").equals("session")
                    && reg.release("nwselftest_insp", "inspector:") == SessionReleaseResult.RELEASED
                    && p2.modPinOrigins("nwselftest_insp").isEmpty() && !reg.isPinned("nwselftest_insp")
                    && p2.bePolicyVersion() > v2
                    && reg.release("nwselftest_insp", "inspector:") == SessionReleaseResult.NOT_SESSION
                    && reg.release("nwselftest_cfg", "selftest-addon") == SessionReleaseResult.RELEASED_STILL_PINNED
                    && p2.modPinOrigins("nwselftest_cfg").equals("config")
                    && !pinFileEntries(wMods).contains("nwselftest_insp");

            boolean ok = queued && invalidRejected && union && origins && notWritten && idem && live && sessionNotSaved
                    && unpin && reload && release;
            LOGGER.info("[BASE/SESSION PINS SELF-TEST] {} (queuedBeforeLoad={} invalidRejected={} union={} origins={} "
                    + "configNotWritten={} sessionIdempotent={} sessionLive={} sessionNotSaved={} unpinRefusal={} reload={} sessionRelease={})",
                    ok ? "PASS" : "FAIL", queued, invalidRejected, union, origins, notWritten, idem, live, sessionNotSaved,
                    unpin, reload, release);
        } catch (Exception e) {
            LOGGER.warn("[BASE/SESSION PINS SELF-TEST] FAIL with exception", e);
        } finally {
            if (dir != null) {
                try (var walk = Files.walk(dir)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
                } catch (IOException ignored) { }
            }
        }
    }

    /**
     * A crash that repeatedly kills the server before ONE run reaches the auto-pin threshold
     * must still eventually pin, by accumulating the count across restarts (this is what
     * {@link #loadErrorCounts}/{@link #saveErrorCounts} exist for -- see that javadoc; added
     * 2026-09-07 after the user pointed out the in-memory-only counters could never fire for
     * a bug whose failure mode IS crashing the server).
     *
     * <p>One increment per simulated "run" (a fresh {@code NestworldPins} instance, discarded
     * without a clean shutdown, standing in for a crash) -- deliberately not several
     * increments in one run: {@link #saveErrorCountsThrottled()} caps real disk writes to
     * ~1/second, so a tight loop of several calls on the SAME instance would mostly get
     * throttled and this test would flake against wall-clock timing instead of testing the
     * actual guarantee. A real crash only ever gives a process one shot at persisting its
     * last increment anyway, so this is the realistic case, not a simplification.
     */
    private static void selfTestPersistence() {
        Path tmp;
        try {
            tmp = Files.createTempFile("nestworld-autopin-selftest", ".txt");
        } catch (IOException e) {
            LOGGER.warn("[AUTOPIN PERSISTENCE SELF-TEST] SKIPPED (could not create temp file: {})", e.toString());
            return;
        }
        try {
            EntityType<?> type = EntityType.ZOMBIE;

            // Runs 1-4: one increment each (cumulative 1,2,3,4), all below threshold=5 --
            // each is a fresh instance so its own first save is never throttled (a brand-new
            // instance's lastErrorCountsSaveNanos starts at 0), giving a deterministic disk
            // state after each "crash" without depending on wall-clock timing.
            boolean everPrematurelyPinned = false;
            for (int i = 0; i < 4; i++) {
                NestworldPins run = new NestworldPins(true, 5);
                run.loadErrorCounts(tmp);
                run.noteEntityTickError(type, null);
                if (run.isPinned(type)) everPrematurelyPinned = true;
            }

            // Run 5: resumes at 4, this run's own increment crosses the threshold in-process.
            NestworldPins run5 = new NestworldPins(true, 5);
            run5.loadErrorCounts(tmp);
            run5.noteEntityTickError(type, null);
            boolean pinnedOnCumulativeThreshold = run5.isPinned(type);

            // Retroactive-at-load, tested independently of the above (a separate file):
            // simulates a crash that landed the threshold-crossing count on disk but died
            // before the in-process pin logic ran. A fresh load must pin BEFORE any tick call.
            Path tmp2 = Files.createTempFile("nestworld-autopin-selftest-retro", ".txt");
            boolean retroactivelyPinnedAtLoad;
            try {
                Files.write(tmp2, List.of("entity:minecraft:zombie=5"));
                NestworldPins run6 = new NestworldPins(true, 5);
                run6.loadErrorCounts(tmp2);
                retroactivelyPinnedAtLoad = run6.isPinned(type);
            } finally {
                Files.deleteIfExists(tmp2);
            }

            boolean ok = !everPrematurelyPinned && pinnedOnCumulativeThreshold && retroactivelyPinnedAtLoad;
            LOGGER.info("[AUTOPIN PERSISTENCE SELF-TEST] {} (never_premature={} "
                    + "cumulative_pin_at_threshold={} retroactive_pin_at_load={})",
                    ok ? "PASS" : "FAIL", !everPrematurelyPinned,
                    pinnedOnCumulativeThreshold, retroactivelyPinnedAtLoad);
        } catch (IOException e) {
            LOGGER.warn("[AUTOPIN PERSISTENCE SELF-TEST] FAILED with I/O error: {}", e.toString());
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) { }
        }
    }

    private synchronized void save() {
        if (file == null) return;
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            List<String> lines = new ArrayList<>();
            lines.add("# NestWorld entity-type pins — one registry id per line.");
            lines.add("# These types tick on the main thread (vanilla parity) for mod compatibility.");
            for (String id : list()) if (!notPersistedEntityIds.contains(id)) lines.add(id); // world origin only
            Files.write(file, lines);
        } catch (IOException e) {
            LOGGER.warn("Could not write pins file {}: {}", file, e.toString());
        }
    }

    /** Loads block-entity pins (own file; same format as entity pins). */
    public void loadBe(Path beFile) {
        this.beFile = beFile;
        pinnedBeIds.clear();
        notPersistedBeIds.clear();
        try {
            loadWorldBePins(beFile);
        } finally {
            loadBaseBePins();
        }
    }

    private void loadWorldBePins(Path beFile) {
        if (!Files.isRegularFile(beFile)) return;
        try {
            for (String line : Files.readAllLines(beFile)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                ResourceLocation id = ResourceLocation.tryParse(trimmed);
                if (id == null) {
                    LOGGER.warn("Ignoring malformed block-entity pin id: {}", trimmed);
                    continue;
                }
                pinnedBeIds.add(id.toString());
                if (BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(id).isEmpty()) {
                    LOGGER.warn("Pinned block-entity id {} matches no loaded type "
                            + "(mod absent?) — kept but inactive", id);
                }
            }
            if (!pinnedBeIds.isEmpty()) {
                LOGGER.info("Loaded {} pinned block-entity type(s): {} (origin=world)", pinnedBeIds.size(), beList());
            }
        } catch (IOException e) {
            LOGGER.warn("Could not read block-entity pins file {}: {}", beFile, e.toString());
        }
    }

    private synchronized void saveBe() {
        if (beFile == null) return;
        try {
            Path parent = beFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            List<String> lines = new ArrayList<>();
            lines.add("# NestWorld block-entity-type pins — one registry id per line.");
            lines.add("# These BE types tick on the main thread (vanilla parity) for mod compatibility.");
            for (String id : beList()) if (!notPersistedBeIds.contains(id)) lines.add(id); // world origin only
            Files.write(beFile, lines);
        } catch (IOException e) {
            LOGGER.warn("Could not write block-entity pins file {}: {}", beFile, e.toString());
        }
    }

    /** Loads cascade-safe block-entity ids (own file; same format as entity/BE pins). */
    public void loadCascadeSafeBe(Path cascadeSafeBeFile) {
        this.cascadeSafeBeFile = cascadeSafeBeFile;
        cascadeSafeBeIds.clear();
        if (!Files.isRegularFile(cascadeSafeBeFile)) return;
        try {
            for (String line : Files.readAllLines(cascadeSafeBeFile)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                ResourceLocation id = ResourceLocation.tryParse(trimmed);
                if (id == null) {
                    LOGGER.warn("Ignoring malformed cascade-safe block-entity id: {}", trimmed);
                    continue;
                }
                cascadeSafeBeIds.add(id.toString());
                if (BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(id).isEmpty()) {
                    LOGGER.warn("Cascade-safe block-entity id {} matches no loaded type "
                            + "(mod absent?) — kept but inactive", id);
                }
            }
            if (!cascadeSafeBeIds.isEmpty()) {
                LOGGER.info("Loaded {} cascade-safe block-entity type(s): {}",
                        cascadeSafeBeIds.size(), cascadeSafeBeList());
            }
        } catch (IOException e) {
            LOGGER.warn("Could not read cascade-safe block-entity file {}: {}", cascadeSafeBeFile, e.toString());
        }
    }

    private void saveCascadeSafeBe() {
        if (cascadeSafeBeFile == null) return;
        try {
            Path parent = cascadeSafeBeFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            List<String> lines = new ArrayList<>();
            lines.add("# NestWorld cascade-safe block-entity types — one registry id per line.");
            lines.add("# TRUST BOUNDARY: marking a type here asserts its serverTick() never writes");
            lines.add("# a block outside its own position and never triggers a redstone/piston");
            lines.add("# update or neighbour-chunk inventory access. An unsafe type here can cause");
            lines.add("# cross-region tick races. See NestworldPins.cascadeSafeBeIds javadoc.");
            lines.addAll(cascadeSafeBeList());
            Files.write(cascadeSafeBeFile, lines);
        } catch (IOException e) {
            LOGGER.warn("Could not write cascade-safe block-entity file {}: {}", cascadeSafeBeFile, e.toString());
        }
    }

    public List<String> pinModExceptionList() {
        return new ArrayList<>(new TreeSet<>(pinModExceptions));
    }

    /** Excludes block-entity type {@code typeId} from its mod's pin; returns false when already excluded. */
    public boolean addPinModException(String typeId) {
        boolean added = pinModExceptions.add(typeId.trim());
        if (added) savePinModExceptions();
        return added;
    }

    public boolean removePinModException(String typeId) {
        boolean removed = pinModExceptions.remove(typeId.trim());
        if (removed) savePinModExceptions();
        return removed;
    }

    public void loadPinModExceptions(Path file) {
        this.pinModExceptionsFile = file;
        pinModExceptions.clear();
        if (!Files.isRegularFile(file)) return;
        try {
            for (String line : Files.readAllLines(file)) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")) pinModExceptions.add(t);
            }
            if (!pinModExceptions.isEmpty()) {
                LOGGER.info("Loaded {} pinmod exception(s) (block-entity types NOT pinned by their mod pin): {}",
                        pinModExceptions.size(), pinModExceptionList());
            }
        } catch (IOException e) {
            LOGGER.warn("Could not read pinmod-exceptions file {}: {}", file, e.toString());
        }
    }

    private void savePinModExceptions() {
        if (pinModExceptionsFile == null) return;
        try {
            Path parent = pinModExceptionsFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            List<String> lines = new ArrayList<>();
            lines.add("# NestWorld pinmod exceptions — block-entity type ids NOT pinned by their mod's pin (one per line).");
            lines.add("# An explicit per-type block-entity pin still wins.");
            lines.addAll(pinModExceptionList());
            Files.write(pinModExceptionsFile, lines);
        } catch (IOException e) {
            LOGGER.warn("Could not write pinmod-exceptions file {}: {}", pinModExceptionsFile, e.toString());
        }
    }

    /** Loads pinned mod namespaces (one per line). */
    public void loadMods(Path modFile) {
        this.modFile = modFile;
        synchronized (this) {
            pinnedMods.clear();
            notPersistedMods.clear();
            try {
                loadWorldModPins(modFile);
            } finally {
                loadBaseModPins();
            }
        }
        // CORE-PINS-SESSION-001: this instance now serves session pins; apply every request queued so far.
        // live is published BEFORE the replay, so a request racing with it is applied by one side or the other
        // (applySessionPin is idempotent).
        sessionPins.live = this;
        sessionPins.requested.forEach(this::applySessionPin);
    }

    private void loadWorldModPins(Path modFile) {
        if (!Files.isRegularFile(modFile)) return;
        try {
            for (String line : Files.readAllLines(modFile)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                pinnedMods.add(trimmed);
            }
            if (!pinnedMods.isEmpty()) {
                LOGGER.info("Loaded {} pinned mod namespace(s): {} (origin=world)", pinnedMods.size(), modList());
            }
        } catch (IOException e) {
            LOGGER.warn("Could not read pinned-mods file {}: {}", modFile, e.toString());
        }
    }

    private synchronized void saveMods() {
        if (modFile == null) return;
        try {
            Path parent = modFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            List<String> lines = new ArrayList<>();
            lines.add("# NestWorld pinned mod namespaces — one per line.");
            lines.add("# Every entity and block entity from these mods ticks on the main thread.");
            for (String ns : modList()) if (!notPersistedMods.contains(ns)) lines.add(ns); // world origin only
            Files.write(modFile, lines);
        } catch (IOException e) {
            LOGGER.warn("Could not write pinned-mods file {}: {}", modFile, e.toString());
        }
    }

    /** CORE-PINS-CONFIG-001: base mod pins from config/nestworld/pinned-mods.txt (read-only, never saved). */
    private void loadBaseModPins() {
        baseMods.clear();
        List<String> lines = readBaseFile(BASE_MODS_FILE);
        if (lines.isEmpty()) return;
        for (String ns : lines) {
            baseMods.add(ns);
            if (!pinnedMods.contains(ns)) {
                notPersistedMods.add(ns); // before the effective add: a concurrent saveMods must never see it as world
                pinnedMods.add(ns);
            }
        }
        LOGGER.info("Loaded {} base pinned mod namespace(s) from config: {}", baseMods.size(), new TreeSet<>(baseMods));
    }

    /** CORE-PINS-CONFIG-001: base block-entity pins from config/nestworld/pinned-block-entities.txt. */
    private void loadBaseBePins() {
        baseBeIds.clear();
        List<String> lines = readBaseFile(BASE_BE_FILE);
        if (lines.isEmpty()) return;
        for (String raw : lines) {
            ResourceLocation id = ResourceLocation.tryParse(raw);
            if (id == null) {
                LOGGER.warn("Ignoring malformed base block-entity pin id: {}", raw);
                continue;
            }
            String s = id.toString();
            baseBeIds.add(s);
            if (!pinnedBeIds.contains(s)) {
                notPersistedBeIds.add(s);
                pinnedBeIds.add(s);
            }
            if (BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(id).isEmpty()) {
                LOGGER.warn("Base pinned block-entity id {} matches no loaded type (mod absent?) — kept but inactive", id);
            }
        }
        if (!baseBeIds.isEmpty()) {
            LOGGER.info("Loaded {} base pinned block-entity type(s) from config: {}", baseBeIds.size(), new TreeSet<>(baseBeIds));
        }
    }

    /** CORE-PINS-CONFIG-001: base entity-type pins from config/nestworld/pinned-entities.txt. */
    private void loadBaseEntityPins() {
        baseEntityIds.clear();
        List<String> lines = readBaseFile(BASE_ENTITIES_FILE);
        if (lines.isEmpty()) return;
        for (String raw : lines) {
            ResourceLocation id = ResourceLocation.tryParse(raw);
            if (id == null) {
                LOGGER.warn("Ignoring malformed base entity pin id: {}", raw);
                continue;
            }
            String s = id.toString();
            baseEntityIds.add(s);
            if (!pinnedIds.contains(id)) {
                notPersistedEntityIds.add(s);
                pinnedIds.add(id);
            }
            BuiltInRegistries.ENTITY_TYPE.getOptional(id).ifPresentOrElse(pinnedTypes::add,
                    () -> LOGGER.warn("Base pinned entity id {} matches no loaded entity type (mod absent?) — kept but inactive", id));
        }
        if (!baseEntityIds.isEmpty()) {
            LOGGER.info("Loaded {} base pinned entity type(s) from config: {}", baseEntityIds.size(), new TreeSet<>(baseEntityIds));
        }
    }

    /**
     * Loads auto-pin error counts (entity/BE/mod-callback, all three) left over from a
     * PREVIOUS server run.
     *
     * <p><b>Why this exists:</b> the counters {@code errorCounts}/{@code beErrorCounts}/
     * {@code modCallbackErrorCounts} are plain in-memory maps -- fine for a bug that keeps
     * throwing without taking the server down, but useless for a bug whose failure mode IS
     * killing the server (a hard crash, a watchdog kill, an OOM) before {@code
     * autoPinThreshold} is ever reached in a single run. That bug then never gets pinned: it
     * crashes at count 3, the process dies, next boot starts back at 0, crashes at count 4,
     * dies again, forever -- the exact "past crashes" pattern the user flagged
     * 2026-09-07 that this load/save pair exists to break. Persisting the raw counts (not
     * just the final pinned-or-not state) means every crash's partial count is retained, so
     * the cumulative total across restarts eventually crosses the threshold even if no single
     * run does -- and if the very error that crossed it was also the one that killed the
     * process, the check below pins retroactively at the NEXT boot, before the dimension
     * even starts ticking, breaking the loop for good.
     *
     * <p>Called once at startup, after {@link #loadMods} (so a threshold-crossing entry
     * pins immediately without racing a first {@code save}/{@code saveBe}/{@code saveMods}
     * that hasn't run yet). No-op if auto-pin is off -- counts are still loaded (so enabling
     * the flag later inherits prior history) but nothing gets auto-pinned from stale data
     * while the operator hasn't opted in.
     */
    public void loadErrorCounts(Path file) {
        this.errorCountsFile = file;
        if (!Files.isRegularFile(file)) return;
        try {
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int colon = trimmed.indexOf(':');
                int eq = trimmed.lastIndexOf('=');
                if (colon < 0 || eq < colon) continue;
                String kind = trimmed.substring(0, colon);
                String key = trimmed.substring(colon + 1, eq);
                int count;
                try {
                    count = Integer.parseInt(trimmed.substring(eq + 1).trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                switch (kind) {
                    case "entity" -> {
                        ResourceLocation id = ResourceLocation.tryParse(key);
                        EntityType<?> type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
                        if (type != null) errorCounts.computeIfAbsent(type, k -> new AtomicInteger()).set(count);
                    }
                    case "be" -> beErrorCounts.computeIfAbsent(key, k -> new AtomicInteger()).set(count);
                    case "mod" -> modCallbackErrorCounts.computeIfAbsent(key, k -> new AtomicInteger()).set(count);
                    default -> { }
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Could not read error-counts file {}: {}", file, e.toString());
            return;
        }
        if (!autoPin) return;
        // Retroactive pin: an entry already at/above threshold from a previous run (most
        // likely the crash that ended it) gets pinned NOW, before anything ticks.
        errorCounts.forEach((type, counter) -> {
            if (counter.get() >= autoPinThreshold && pinnedTypes.add(type)) {
                ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                pinnedIds.add(id);
                save();
                recordPinReason("entity", String.valueOf(id),
                        "own-tick error, carried over across a restart/crash", counter.get(), null);
                LOGGER.warn("AUTO-PINNED {} to the main thread at startup -- {} region-thread "
                        + "tick errors carried over from a previous run crossed the threshold. "
                        + "Restore parallelism with /nestworld unpin {} once fixed.", id, counter.get(), id);
            }
        });
        beErrorCounts.forEach((typeId, counter) -> {
            if (counter.get() >= autoPinThreshold && pinnedBeIds.add(typeId)) {
                saveBe();
                recordPinReason("be", typeId,
                        "own-tick error, carried over across a restart/crash", counter.get(), null);
                LOGGER.warn("AUTO-PINNED block entity {} to the main thread at startup -- {} "
                        + "region-thread tick errors carried over from a previous run crossed "
                        + "the threshold. Restore parallelism with /nestworld unpin {} once fixed.",
                        typeId, counter.get(), typeId);
            }
        });
        modCallbackErrorCounts.forEach((modId, counter) -> {
            if (counter.get() >= autoPinThreshold && addWorldModPin(modId)) {
                recordPinReason("mod", modId,
                        "caught-elsewhere, carried over across a restart/crash "
                                + "(likely what was crashing/kicking players before this boot)",
                        counter.get(), null);
                LOGGER.warn("AUTO-PINNED mod {} to the main thread at startup -- {} errors "
                        + "carried over from a previous run crossed the threshold (this is "
                        + "very likely what was crashing/kicking players before this boot). "
                        + "Restore parallelism with /nestworld unpin {} once fixed.",
                        modId, counter.get(), modId);
            }
        });
    }

    /**
     * Throttled entry point for the three {@code note*Error} methods -- at most one actual
     * {@link #saveErrorCounts()} disk write per {@link #ERROR_COUNTS_SAVE_INTERVAL_NANOS}
     * regardless of how many increments arrive in that window (see {@link
     * #lastErrorCountsSaveNanos}'s javadoc for why: an unthrottled write-per-increment turns a
     * fast-firing bug's error storm into a self-inflicted synchronous-disk-I/O storm on the
     * SAME thread that just caught the original error -- for the main-thread player-tick
     * catch, that's exactly the tick-spike class of problem this whole project exists to
     * avoid). The CAS ensures concurrent callers within one window don't all redundantly
     * write; losing at most ~1 second of the most recent counts on a true crash is the
     * accepted trade.
     */
    private void saveErrorCountsThrottled() {
        long now = System.nanoTime();
        long last = lastErrorCountsSaveNanos.get();
        if (now - last < ERROR_COUNTS_SAVE_INTERVAL_NANOS) return;
        if (lastErrorCountsSaveNanos.compareAndSet(last, now)) {
            saveErrorCounts();
        }
    }

    /**
     * Rewrites the error-counts file from the current in-memory state of all three counters.
     * Called (throttled, via {@link #saveErrorCountsThrottled()}) after increments -- see
     * {@link #loadErrorCounts} javadoc for why partial progress must survive a crash. The
     * combined map is expected to stay small (a handful of distinct offending types/mods at
     * most; a healthy server pins nothing), so a full rewrite per call is cheap by itself --
     * it's the CALL FREQUENCY that needed bounding, not this method's own cost.
     */
    private void saveErrorCounts() {
        if (errorCountsFile == null) return;
        try {
            Path parent = errorCountsFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            List<String> lines = new ArrayList<>();
            lines.add("# NestWorld auto-pin error counts — survives a crash/restart so a bug");
            lines.add("# that crashes the server before one run reaches the threshold still");
            lines.add("# accumulates toward it across runs. Format: kind:key=count");
            errorCounts.forEach((type, counter) -> {
                ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                if (id != null) lines.add("entity:" + id + "=" + counter.get());
            });
            beErrorCounts.forEach((typeId, counter) -> lines.add("be:" + typeId + "=" + counter.get()));
            modCallbackErrorCounts.forEach((modId, counter) -> lines.add("mod:" + modId + "=" + counter.get()));
            Files.write(errorCountsFile, lines);
        } catch (IOException e) {
            LOGGER.warn("Could not write error-counts file {}: {}", errorCountsFile, e.toString());
        }
    }

    // -------------------------------------------------------------------
    // Pin reasons -- "why is this pinned" report, see PinReason javadoc
    // -------------------------------------------------------------------

    /** Records why a pin just fired and persists it immediately (pins are rare enough —
     *  at most one per distinct mod/type/BE — that this doesn't need the throttle
     *  {@link #saveErrorCountsThrottled} uses for the much hotter per-error counters). */
    private void recordPinReason(String kind, String key, String mechanism, int count, Throwable t) {
        recordPinReason(kind, key, mechanism, count, t, "", "");
    }

    private void recordPinReason(String kind, String key, String mechanism, int count, Throwable t, String reasonId,
                                 String context) {
        String exClass = "";
        String exMsg = "";
        String topFrame = "";
        if (t != null) {
            exClass = t.getClass().getName();
            String msg = t.getMessage();
            exMsg = msg == null ? "" : msg.replace('|', '/').replace('\n', ' ').replace('\r', ' ');
            StackTraceElement[] trace = t.getStackTrace();
            if (trace.length > 0) topFrame = trace[0].toString().replace('|', '/');
        }
        Throwable root = AutoPinDiagnostics.rootCause(t);
        String rootClass = root == null ? "" : root.getClass().getName();
        String rootMsg = root == null || root.getMessage() == null ? "" : clean(root.getMessage());
        Long first = AutoPinDiagnostics.firstFailureMillis(kind, key);
        pinReasons.put(kind + ":" + key, new PinReason(kind, key, mechanism, count,
                autoPinThreshold, exClass, exMsg, topFrame, System.currentTimeMillis(), reasonId == null ? "" : reasonId,
                rootClass, rootMsg, t == null ? "" : AutoPinDiagnostics.chain(t), clean(context == null ? "" : context),
                first == null ? 0L : first));
        savePinReasons();
    }

    private static String clean(String s) {
        return s.replace('|', '/').replace('\n', ' ').replace('\r', ' ');
    }

    /** Reason for one pinned key ({@code "entity:minecraft:zombie"}, {@code "be:..."},
     *  {@code "mod:toms_storage"}), or {@code null} if it was pinned manually (no auto-pin
     *  trigger ever recorded one) or before this feature existed. */
    public PinReason getPinReason(String kind, String key) {
        return pinReasons.get(kind + ":" + key);
    }

    /** All recorded pin reasons, most-recent first. */
    public List<PinReason> allPinReasons() {
        List<PinReason> list = new ArrayList<>(pinReasons.values());
        list.sort((a, b) -> Long.compare(b.timestampMillis(), a.timestampMillis()));
        return list;
    }

    /** Loads persisted pin reasons from a previous run — same file layout {@link
     *  #savePinReasons} writes. Purely informational; never affects whether anything is
     *  actually pinned. Malformed lines are skipped, not fatal (matches every other loader
     *  in this class). */
    public void loadPinReasons(Path file) {
        this.pinReasonsFile = file;
        if (!Files.isRegularFile(file)) return;
        try {
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                String[] parts = trimmed.split("\\|", 14);
                if (parts.length < 8) continue;
                int colon = parts[0].indexOf(':');
                if (colon < 0) continue;
                String kind = parts[0].substring(0, colon);
                String key = parts[0].substring(colon + 1);
                try {
                    int count = Integer.parseInt(parts[2]);
                    int threshold = Integer.parseInt(parts[3]);
                    long ts = Long.parseLong(parts[7]);
                    if (parts.length >= 14) {
                        pinReasons.put(kind + ":" + key, new PinReason(kind, key, parts[1], count, threshold, parts[4],
                                parts[5], parts[6], ts, parts[8], parts[9], parts[10], parts[11], parts[12],
                                Long.parseLong(parts[13])));
                    } else {
                        pinReasons.put(kind + ":" + key, new PinReason(kind, key, parts[1], count,
                                threshold, parts[4], parts[5], parts[6], ts));
                    }
                } catch (NumberFormatException e) {
                    // skip malformed line
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Could not read pin-reasons file {}: {}", file, e.toString());
        }
    }

    private void savePinReasons() {
        if (pinReasonsFile == null) return;
        try {
            Path parent = pinReasonsFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            List<String> lines = new ArrayList<>();
            lines.add("# NestWorld auto-pin reasons — why each pin fired, for /nestworld pinreason.");
            lines.add("# Format: kind:key|mechanism|errorCount|threshold|exceptionClass|exceptionMessage|topFrame|timestampMillis"
                    + "|reasonId|rootCauseClass|rootCauseMessage|causeChain|context|firstFailureMillis");
            pinReasons.forEach((k, reason) -> lines.add(k + "|" + reason.mechanism() + "|"
                    + reason.errorCount() + "|" + reason.threshold() + "|" + reason.exceptionClass()
                    + "|" + reason.exceptionMessage() + "|" + reason.topFrame() + "|" + reason.timestampMillis()
                    + "|" + reason.reasonId() + "|" + reason.rootCauseClass() + "|" + reason.rootCauseMessage()
                    + "|" + reason.causeChain() + "|" + reason.context() + "|" + reason.firstFailureMillis()));
            Files.write(pinReasonsFile, lines);
        } catch (IOException e) {
            LOGGER.warn("Could not write pin-reasons file {}: {}", pinReasonsFile, e.toString());
        }
    }
}
