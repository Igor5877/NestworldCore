package net.nestworld.region;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * CORE-CROSS-DOMAIN-CENSUS-001 (docs/contracts/CrossDomainCensus.md): a read-only diagnostic that counts code running
 * in one execution context (MAIN, a region thread, an execution domain, any other thread) that looks up or marks
 * changed a block entity whose ticking context is a different one, aggregated by pair
 * "caller (ticking BE type on this thread, else '-') [caller context] -> target BE type [target context]".
 *
 * <p>Flag {@code -Dnestworld.crossDomainCensus=true}, default OFF. Every hook sits behind the static final
 * {@link #ENABLED}: when it is false the JIT folds each hook site to the original call (K1-HOTPATH-COST lesson), no
 * state of this class is created ({@link S} is a lazily initialised holder), nothing is allocated.
 *
 * <p>Hooks (all never throw, never block, never change the game): {@link #tick} wraps the ticker call in
 * {@code LevelChunk.BoundTickingBlockEntity.tick} (which block entity ticks on this thread now), {@link #lookup} wraps
 * the result of {@code Level.getBlockEntity}, {@link #mutation} runs in {@code Level.blockEntityChanged} (reached by
 * every {@code BlockEntity.setChanged()} and by mods that call it directly). No logging on tick threads: the report
 * file and the summary line are written by {@link DiagReporter}'s thread.
 *
 * <p>Memory bound: at most {@link #MAX_PAIRS} pairs (then an overflow counter), {@link #MAX_POSITIONS} example
 * positions and {@link #MAX_ORIGINS} sampled call origins per pair, {@link #WATCH_MAX} watched block entities for the
 * overlap sample (removed ones are dropped every report period), one small frame per thread.
 */
public final class CrossDomainCensus {
    private CrossDomainCensus() {}

    public static final boolean ENABLED = Boolean.getBoolean("nestworld.crossDomainCensus");
    /** Lookups are the expensive half (Level.getBlockEntity is hot); {@code ...lookups=false} keeps mutations only. */
    public static final boolean LOOKUPS = ENABLED && !"false".equals(System.getProperty("nestworld.crossDomainCensus.lookups"));

    static final int MAX_PAIRS = Integer.getInteger("nestworld.crossDomainCensus.maxPairs", 2048);
    static final int MAX_POSITIONS = 12;
    static final int MAX_ORIGINS = 6;
    static final int WATCH_MAX = Integer.getInteger("nestworld.crossDomainCensus.watch", 512);
    /** At most this many watched block entities per pair, so a few chatty pairs cannot fill the whole sample. */
    static final int WATCH_PER_PAIR = Integer.getInteger("nestworld.crossDomainCensus.watchPerPair", 8);
    /** Two writes of one watched block entity from two threads closer than this are a near-concurrent overlap. */
    static final long NEAR_WINDOW_NANOS = Long.getLong("nestworld.crossDomainCensus.nearMicros", 100L) * 1000L;
    static final long REPORT_PERIOD_SEC = Long.getLong("nestworld.crossDomainCensus.reportSec", 60L);

    // ------------------------------------------------------------------------------------------------------------
    // Hooks (patched vanilla call sites; each is reached only when ENABLED)
    // ------------------------------------------------------------------------------------------------------------

    /** LevelChunk.BoundTickingBlockEntity.tick: runs the ticker with {@code be} recorded as this thread's ticking BE. */
    public static <T extends BlockEntity> void tick(BlockEntityTicker<T> ticker, Level level, BlockPos pos, BlockState state, T be) {
        Frame f = S.FRAME.get();
        BlockEntity prevBe = f.be;
        String prevType = f.type;
        f.be = be;
        f.type = null;
        Watch w = S.WATCH.isEmpty() ? null : S.WATCH.get(be);
        Thread prevTicking = null;
        if (w != null) {
            prevTicking = w.ticking;
            w.ticking = f.thread;
        }
        try {
            ticker.tick(level, pos, state, be);
        } finally {
            if (w != null) w.ticking = prevTicking;
            f.be = prevBe;
            f.type = prevType;
        }
    }

    /** Level.getBlockEntity: returns {@code be} unchanged. */
    public static BlockEntity lookup(Level level, BlockPos pos, BlockEntity be) {
        if (LOOKUPS && be != null && !level.isClientSide) {
            try {
                S.event(level, pos, be, K_LOOKUP);
            } catch (Throwable t) {
                S.hookErrors.increment();
            }
        }
        return be;
    }

    /** Level.blockEntityChanged (every setChanged): {@code chunk} is the loaded chunk at {@code pos}. */
    public static void mutation(Level level, LevelChunk chunk, BlockPos pos) {
        if (level.isClientSide) return;
        try {
            BlockEntity be = chunk.getBlockEntities().get(pos);
            if (be != null) S.event(level, pos, be, K_WRITE);
        } catch (Throwable t) {
            S.hookErrors.increment();
        }
    }

    /** Level.updateNeighbourForOutputSignal, after {@code onNeighborChange} of the block entity at {@code pos}: the
     *  setChanged of a neighbour notified this block entity (Forge onNeighborChange — e.g. a cable refreshing its
     *  connections). Counted as a write (the handler may change the target's state). */
    public static void neighborNotify(Level level, BlockPos pos) {
        if (level.isClientSide) return;
        try {
            BlockEntity be = level.getChunkAt(pos).getBlockEntities().get(pos);
            if (be != null) S.event(level, pos, be, K_NEIGHBOR);
        } catch (Throwable t) {
            S.hookErrors.increment();
        }
    }

    static final int K_LOOKUP = 0, K_WRITE = 1, K_NEIGHBOR = 2;

    // ------------------------------------------------------------------------------------------------------------
    // Lifecycle, report
    // ------------------------------------------------------------------------------------------------------------

    /** NestworldRegionSystem.onServerStarting. */
    public static void install(MinecraftServer server) {
        if (!ENABLED) return;
        S.server = server;
        S.installReporting();
        net.nestworld.inspect.InspectorSections.register("report.nestworld.crossdomain", 4, (srv, args) -> S.section(10));
        DiagReporter.log("NestWorld/CrossDomainCensus", org.apache.logging.log4j.Level.INFO,
                "cross-domain census ON (lookups={}, maxPairs={}, watch={}, nearWindow={}us, report every {}s to logs/nestworld-crossdomain.txt)",
                LOOKUPS, MAX_PAIRS, WATCH_MAX, NEAR_WINDOW_NANOS / 1000, REPORT_PERIOD_SEC);
    }

    /** NestworldRegionSystem.onServerStopping: final report file. */
    public static void onStopping() {
        if (!ENABLED) return;
        S.writeFile();
    }

    public static List<String> report(int topN, boolean byOverlap) {
        if (!ENABLED) return List.of("cross-domain census is OFF (start with -Dnestworld.crossDomainCensus=true)");
        return S.lines(topN, byOverlap);
    }

    public static void reset() {
        if (ENABLED) S.reset();
    }

    // ------------------------------------------------------------------------------------------------------------
    // State (holder: not initialised unless a hook or command runs with ENABLED)
    // ------------------------------------------------------------------------------------------------------------

    static final class Frame {
        final Thread thread = Thread.currentThread();
        final int kind;
        final String label;          // caller-context label (constant per thread)
        final String domain;         // serial domain name for NestWorld-Domain-* threads
        BlockEntity be;              // block entity whose ticker runs on this thread now (null: none)
        String type;                 // its type id, computed lazily

        Frame() {
            String n = thread.getName();
            if (thread instanceof RegionThread) {
                kind = C_REGION; label = "REGION"; domain = null;
            } else if ("Server thread".equals(n)) {
                kind = C_MAIN; label = "MAIN"; domain = null;
            } else if (n.startsWith("NestWorld-Domain-")) {
                domain = n.substring("NestWorld-Domain-".length());
                kind = C_DOMAIN; label = "DOMAIN(" + domain + ")";
            } else if (n.startsWith("NestWorld-Keyed-")) {
                kind = C_KEYED; label = "KEYED"; domain = null;
            } else {
                kind = C_OTHER; label = "OTHER(" + n.replaceAll("[-#\\s]*\\d+$", "") + ")"; domain = null;
            }
        }
    }

    static final int C_MAIN = 0, C_REGION = 1, C_DOMAIN = 2, C_KEYED = 3, C_OTHER = 4;
    static final int T_MAIN_PINNED = 0, T_MAIN_POSPIN = 1, T_MAIN_BORDER = 2, T_MAIN_NOREGION = 3, T_MAIN_UNSHARDED = 4,
            T_REGION = 5, T_DOMAIN = 6, T_KEYED = 7;

    record PairKey(String callerCtx, String caller, String targetCtx, String target) {}

    static final class Pair {
        final PairKey key;
        final LongAdder lookups = new LongAdder(), mutations = new LongAdder(), neighbors = new LongAdder(), lookupsDuringTick = new LongAdder(),
                mutationsDuringTick = new LongAdder(), nearConcurrent = new LongAdder();
        final AtomicLong seen = new AtomicLong();
        final java.util.concurrent.atomic.AtomicInteger watched = new java.util.concurrent.atomic.AtomicInteger();
        final AtomicLong regionBits = new AtomicLong();       // caller/target region ids < 64 seen
        final List<String> positions = new ArrayList<>(MAX_POSITIONS);
        final Map<String, long[]> origins = new ConcurrentHashMap<>();
        volatile int positionCount;

        Pair(PairKey key) { this.key = key; }

        long overlaps() { return mutationsDuringTick.sum() + nearConcurrent.sum() + lookupsDuringTick.sum(); }
    }

    static final class Watch {
        volatile Thread ticking;     // thread inside this BE's own ticker now
        volatile Thread lastThread;  // last writer
        volatile long lastNanos;
        volatile Pair lastPair;      // pair of the last cross-context write (null: owner-side write)
        final BlockEntity be;

        Watch(BlockEntity be) { this.be = be; }
    }

    static final class S {
        static final ThreadLocal<Frame> FRAME = ThreadLocal.withInitial(Frame::new);
        static final ConcurrentHashMap<PairKey, Pair> PAIRS = new ConcurrentHashMap<>();
        static final ConcurrentHashMap<BlockEntity, Watch> WATCH = new ConcurrentHashMap<>();
        static final ConcurrentHashMap<BlockEntityType<?>, String> TYPE_IDS = new ConcurrentHashMap<>();
        static final LongAdder lookupsSeen = new LongAdder(), mutationsSeen = new LongAdder(), crossLookups = new LongAdder(),
                crossMutations = new LongAdder(), neighborsSeen = new LongAdder(), crossNeighbors = new LongAdder(), pairOverflow = new LongAdder(), hookErrors = new LongAdder();
        static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
        static volatile MinecraftServer server;
        static volatile long sinceNanos = System.nanoTime();
        private static boolean reportingInstalled;

        static String typeId(BlockEntityType<?> type) {
            String id = TYPE_IDS.get(type);
            if (id == null) {
                ResourceLocation rl = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
                id = rl == null ? "unregistered:" + type.getClass().getSimpleName() : rl.toString();
                TYPE_IDS.put(type, id);
            }
            return id;
        }

        static void event(Level level, BlockPos pos, BlockEntity be, int kind) {
            Frame f = FRAME.get();
            boolean mutation = kind != K_LOOKUP;
            Watch w = WATCH.isEmpty() ? null : WATCH.get(be);
            if (f.be == be) {                                     // a block entity touching itself: its own context
                if (w != null && kind == K_WRITE) ownerWrite(w, f.thread);
                return;
            }
            if (kind == K_WRITE) mutationsSeen.increment(); else if (kind == K_LOOKUP) lookupsSeen.increment(); else neighborsSeen.increment();

            // caller context
            int callerRegion = -1;
            boolean callerFree = false;
            String callerCtx = f.label;
            if (f.kind == C_REGION) {
                WorldRegion r = ((RegionThread) f.thread).getRegion();
                callerRegion = r.getId();
                callerFree = r.isFreeRunning();
                if (callerFree) callerCtx = "REGION(free)";
            } else if (f.kind == C_MAIN && ExecutionDomains.inMainService()) {
                callerCtx = "MAIN(service)";
            }

            // target context: the one place Core decides who ticks a block entity (runBlockEntityPhase / keepOnMain)
            String type = typeId(be.getType());
            int tk;
            int targetRegion = -1;
            boolean targetFree = false;
            String claim = ExecutionDomains.censusClaimOf(level, pos.asLong());
            NestworldDimensionRegion dr = NestworldRegionSystem.isInitialised()
                    ? NestworldRegionSystem.get().getDimensionRegion(level) : null;
            if (claim != null) {
                tk = claim == ExecutionDomains.CENSUS_KEYED ? T_KEYED : T_DOMAIN;
            } else if (dr == null) {
                tk = T_MAIN_UNSHARDED;
            } else {
                NestworldPins pins = NestworldRegionSystem.get().getPins();
                int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
                int policy = dr.blockEntityPolicy(pins, type, pos);
                if (policy == NestworldDimensionRegion.BE_POLICY_PINNED) {
                    tk = NestworldDimensionRegion.blockEntityTypePolicy(pins, type) == NestworldDimensionRegion.BE_POLICY_PINNED
                            ? T_MAIN_PINNED : T_MAIN_POSPIN;
                } else {
                    WorldRegion r = dr.blockEntityRegionFor(policy, cx, cz);
                    if (r == null) {
                        tk = dr.gridRegionFor(cx, cz) == null ? T_MAIN_NOREGION : T_MAIN_BORDER;
                    } else {
                        tk = T_REGION;
                        targetRegion = r.getId();
                        targetFree = r.isFreeRunning();
                    }
                }
            }

            boolean same = switch (f.kind) {
                case C_MAIN -> tk <= T_MAIN_UNSHARDED;
                case C_REGION -> tk == T_REGION && targetRegion == callerRegion;
                case C_DOMAIN -> tk == T_DOMAIN && claim.equals(f.domain);
                case C_KEYED -> tk == T_KEYED;
                default -> false;
            };

            Pair p = null;
            if (!same) {
                if (kind == K_WRITE) crossMutations.increment(); else if (kind == K_LOOKUP) crossLookups.increment(); else crossNeighbors.increment();
                String caller = f.be == null ? "-" : (f.type != null ? f.type : (f.type = typeId(f.be.getType())));
                String targetCtx = switch (tk) {
                    case T_MAIN_PINNED -> "MAIN(pinned)";
                    case T_MAIN_POSPIN -> "MAIN(position-pin)";
                    case T_MAIN_BORDER -> "MAIN(border-band)";
                    case T_MAIN_NOREGION -> "MAIN(no-region)";
                    case T_MAIN_UNSHARDED -> "MAIN(unsharded-dimension)";
                    case T_REGION -> f.kind == C_REGION ? (targetFree ? "REGION(other,free)" : "REGION(other)")
                            : (targetFree ? "REGION(free)" : "REGION");
                    case T_DOMAIN -> "DOMAIN(" + claim + ")";
                    default -> "KEYED";
                };
                PairKey k = new PairKey(callerCtx, caller, targetCtx, type);
                p = PAIRS.get(k);
                if (p == null) {
                    if (PAIRS.size() >= MAX_PAIRS) {
                        pairOverflow.increment();
                    } else {
                        p = PAIRS.computeIfAbsent(k, Pair::new);
                    }
                }
                if (p != null) {
                    if (kind == K_WRITE) p.mutations.increment(); else if (kind == K_LOOKUP) p.lookups.increment(); else p.neighbors.increment();
                    noteRegion(p, callerRegion);
                    noteRegion(p, targetRegion);
                    if (p.positionCount < MAX_POSITIONS) notePosition(p, level, pos);
                    long n = p.seen.getAndIncrement();
                    if (n < 16 || (n & 1023) == 0) noteOrigin(p, kind, be.getClass());
                }
            }

            // sampled true overlap on watched block entities
            if (w != null) {
                Thread ticking = w.ticking;
                if (ticking != null && ticking != f.thread && p != null) {
                    if (mutation) p.mutationsDuringTick.increment(); else p.lookupsDuringTick.increment();
                }
                if (mutation && p == null) {
                    ownerWrite(w, f.thread);
                } else if (mutation) {
                    long now = System.nanoTime();
                    Thread last = w.lastThread;
                    if (last != null && last != f.thread && now - w.lastNanos < NEAR_WINDOW_NANOS) {
                        Pair q = p != null ? p : w.lastPair;
                        if (q != null) q.nearConcurrent.increment();
                    }
                    w.lastThread = f.thread;
                    w.lastNanos = now;
                    w.lastPair = p;
                }
            } else if (p != null && kind == K_WRITE && p.watched.get() < WATCH_PER_PAIR && WATCH.size() < WATCH_MAX
                    && p.watched.incrementAndGet() <= WATCH_PER_PAIR) {   // spread the sample over pairs
                Watch nw = new Watch(be);
                nw.lastThread = f.thread;
                nw.lastNanos = System.nanoTime();
                nw.lastPair = p;
                WATCH.putIfAbsent(be, nw);
            }
        }

        /** A write by the owner context (incl. the BE's own setChanged): near-concurrent with a recent foreign write? */
        private static void ownerWrite(Watch w, Thread t) {
            long now = System.nanoTime();
            Thread last = w.lastThread;
            Pair q = w.lastPair;
            if (last != null && last != t && q != null && now - w.lastNanos < NEAR_WINDOW_NANOS) q.nearConcurrent.increment();
            w.lastThread = t;
            w.lastNanos = now;
            w.lastPair = null;
        }

        private static void noteRegion(Pair p, int id) {
            if (id < 0 || id >= 64) return;
            long bit = 1L << id;
            if ((p.regionBits.get() & bit) == 0) p.regionBits.getAndUpdate(v -> v | bit);
        }

        private static void notePosition(Pair p, Level level, BlockPos pos) {
            String s = level.dimension().location().getPath() + " " + pos.getX() + "," + pos.getY() + "," + pos.getZ();
            synchronized (p.positions) {
                if (p.positions.size() < MAX_POSITIONS && !p.positions.contains(s)) {
                    p.positions.add(s);
                    p.positionCount = p.positions.size();
                }
            }
        }

        /** First frame outside Minecraft / Forge / NestWorld / the JDK and outside the target block entity's own class
         *  hierarchy (its setChanged / markDirty overrides): the mod code that made the call. */
        private static void noteOrigin(Pair p, int kind, Class<?> targetClass) {
            String origin = WALKER.walk(st -> st
                    .filter(fr -> {
                        String c = fr.getClassName();
                        Class<?> d = fr.getDeclaringClass();
                        if (BlockEntity.class.isAssignableFrom(d) && d.isAssignableFrom(targetClass)) return false;
                        if (c.startsWith(targetClass.getName() + "$")) return false;   // its inner handlers (onContentsChanged)
                        return !(c.startsWith("net.minecraft.") || c.startsWith("net.minecraftforge.") || isCoreClass(c)
                                || c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.") || c.startsWith("com.mojang.")
                                || c.startsWith("it.unimi.") || c.startsWith("org.spongepowered."));
                    })
                    .map(fr -> fr.getClassName() + "#" + fr.getMethodName())
                    .findFirst().orElse("(vanilla/forge only)"));
            String key = (kind == K_WRITE ? "W " : kind == K_LOOKUP ? "R " : "N ") + origin;
            long[] c = p.origins.get(key);
            if (c == null) {
                if (p.origins.size() >= MAX_ORIGINS) return;
                c = p.origins.computeIfAbsent(key, x -> new long[1]);
            }
            synchronized (c) { c[0]++; }
        }

        /** Core's own packages (not every net.nestworld.* class: addons and example mods live there too). */
        private static boolean isCoreClass(String c) {
            if (!c.startsWith("net.nestworld.")) return false;
            for (String pkg : CORE_PACKAGES) if (c.startsWith(pkg)) return true;
            return false;
        }

        private static final String[] CORE_PACKAGES = {"net.nestworld.region.", "net.nestworld.chunk.", "net.nestworld.adapter.",
                "net.nestworld.api.", "net.nestworld.diagnostics.", "net.nestworld.inspect.", "net.nestworld.gmeil.",
                "net.nestworld.racedetect.", "net.nestworld.module.", "net.nestworld.startup.", "net.nestworld.modapi.",
                "net.nestworld.client.", "net.nestworld.addons.", "net.nestworld.compat.NestworldCoremodSupport",
                "net.nestworld.compat.NestworldModCompat"};   // addons (net.nestworld.compat.<addon>.*) stay visible as origins

        static void reset() {
            PAIRS.clear();
            WATCH.clear();
            lookupsSeen.reset(); mutationsSeen.reset(); neighborsSeen.reset(); crossNeighbors.reset(); crossLookups.reset(); crossMutations.reset();
            pairOverflow.reset(); hookErrors.reset();
            sinceNanos = System.nanoTime();
        }

        static synchronized void installReporting() {
            if (reportingInstalled) return;
            reportingInstalled = true;
            DiagReporter.every(REPORT_PERIOD_SEC, () -> {
                WATCH.values().removeIf(w -> w.be.isRemoved());
                if (server != null) writeFile();
            });
        }

        static List<Pair> sorted(boolean byOverlap) {
            List<Pair> l = new ArrayList<>(PAIRS.values());
            Comparator<Pair> byMut = Comparator.comparingLong((Pair p) -> p.mutations.sum() + p.neighbors.sum()).reversed()
                    .thenComparing(Comparator.comparingLong((Pair p) -> p.lookups.sum()).reversed());
            l.sort(byOverlap ? Comparator.comparingLong(Pair::overlaps).reversed().thenComparing(byMut) : byMut);
            return l;
        }

        static String header() {
            long secs = Math.max(1, (System.nanoTime() - sinceNanos) / 1_000_000_000L);
            return "cross-domain census: " + secs + " s; lookups seen " + lookupsSeen.sum() + " (cross " + crossLookups.sum()
                    + "), setChanged seen " + mutationsSeen.sum() + " (cross " + crossMutations.sum() + "), neighbour notifies seen "
                    + neighborsSeen.sum() + " (cross " + crossNeighbors.sum() + "); pairs " + PAIRS.size()
                    + " (overflow " + pairOverflow.sum() + "), watched " + WATCH.size() + "/" + WATCH_MAX + ", hook errors "
                    + hookErrors.sum() + (LOOKUPS ? "" : " [lookups OFF]");
        }

        static List<String> lines(int topN, boolean byOverlap) {
            List<String> out = new ArrayList<>();
            out.add(header());
            int i = 0;
            for (Pair p : sorted(byOverlap)) {
                if (i++ >= topN) break;
                out.add("#" + i + " " + describe(p, true));
            }
            return out;
        }

        static String describe(Pair p, boolean full) {
            PairKey k = p.key;
            StringBuilder sb = new StringBuilder();
            sb.append(k.caller()).append(" [").append(k.callerCtx()).append("] -> ").append(k.target()).append(" [")
                    .append(k.targetCtx()).append("]: writes ").append(p.mutations.sum()).append(", neighbour-notifies ").append(p.neighbors.sum())
                    .append(", lookups ").append(p.lookups.sum())
                    .append("; overlap: write-during-owner-tick ").append(p.mutationsDuringTick.sum())
                    .append(", near-concurrent writes ").append(p.nearConcurrent.sum())
                    .append(", lookup-during-owner-tick ").append(p.lookupsDuringTick.sum());
            long bits = p.regionBits.get();
            if (bits != 0) {
                sb.append("; regions");
                for (int b = 0; b < 64; b++) if ((bits & (1L << b)) != 0) sb.append(" #").append(b);
            }
            synchronized (p.positions) {
                sb.append("; positions ").append(p.positions.size()).append(full ? " " + p.positions : "");
            }
            if (full && !p.origins.isEmpty()) {
                sb.append("; sampled origins");
                p.origins.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
                        .forEach(e -> sb.append(" {").append(e.getKey()).append(" x").append(e.getValue()[0]).append('}'));
            }
            sb.append(" -- ").append(candidate(p));
            return sb.toString();
        }

        /** The actionable hint. Options only: the census never changes pins or routing. */
        static String candidate(Pair p) {
            PairKey k = p.key;
            String c = k.callerCtx(), t = k.targetCtx();
            String callerNs = k.caller().equals("-") ? null : k.caller().substring(0, Math.max(0, k.caller().indexOf(':')));
            String targetNs = k.target().substring(0, Math.max(0, k.target().indexOf(':')));
            if (c.startsWith("REGION") && t.equals("MAIN(pinned)")) {
                return callerNs != null && !callerNs.equals(targetNs)
                        ? "candidate: region-ticked " + callerNs + " BEs write into pinned " + targetNs + " -> pin namespace " + callerNs
                          + " (or BE type " + k.caller() + ") / or an addon routes the write to MAIN"
                        : "candidate: region code writes into pinned " + targetNs + " -> pin the caller or an addon routes the write";
            }
            if (c.startsWith("REGION") && t.startsWith("MAIN(")) {
                return "candidate: target is on MAIN only because of its position (" + t + "); position-pin the caller or the target,"
                        + " or accept if the overlap columns stay 0";
            }
            if (c.startsWith("REGION") && t.startsWith("REGION(other")) {
                return "candidate: cross-region write (Core protects cross-region READS only) -> co-locate, pin both, or an addon"
                        + " hands the write to the target's region";
            }
            if (c.startsWith("MAIN") && t.startsWith("REGION")) {
                return "candidate: MAIN-side code writes a region-owned BE" + (t.contains("free") ? " of a FREE-RUNNING region (concurrent)" : " (lockstep: concurrent only while that region runs)")
                        + " -> position-pin the target, pin " + targetNs + ", or an addon routes the write to the owner";
            }
            if (c.startsWith("DOMAIN") || c.equals("KEYED")) {
                return "candidate: domain job writes outside its claim -> claim the target or route through the owner";
            }
            if (t.startsWith("DOMAIN") || t.equals("KEYED")) {
                return "candidate: write into a domain-owned BE from outside the domain -> the owning addon must route it";
            }
            if (c.startsWith("OTHER")) {
                return "candidate: write from a non-tick thread -> investigate the origin (worldgen/IO/netty)";
            }
            return "candidate: review";
        }

        static CompoundTag section(int topN) {
            CompoundTag t = new CompoundTag();
            t.putString("summary", header());
            ListTag l = new ListTag();
            List<String> top = lines(topN, false);
            for (String s : top.subList(1, top.size())) l.add(StringTag.valueOf(s));
            t.put("topByWrites", l);
            return t;
        }

        static void writeFile() {
            try {
                StringBuilder sb = new StringBuilder();
                sb.append(header()).append("\n\n== top 50 by writes\n");
                List<String> top = lines(50, false);
                for (String s : top.subList(1, top.size())) sb.append(s).append('\n');
                sb.append("\n== top 20 by overlap\n");
                List<String> ov = lines(20, true);
                for (String s : ov.subList(1, ov.size())) sb.append(s).append('\n');
                sb.append("\n== all pairs (tsv: callerCtx caller targetCtx target writes neighbourNotifies lookups writeDuringTick nearConcurrent lookupDuringTick positions)\n");
                for (Pair p : sorted(false)) {
                    PairKey k = p.key;
                    sb.append(k.callerCtx()).append('\t').append(k.caller()).append('\t').append(k.targetCtx()).append('\t').append(k.target())
                            .append('\t').append(p.mutations.sum()).append('\t').append(p.neighbors.sum()).append('\t').append(p.lookups.sum()).append('\t').append(p.mutationsDuringTick.sum())
                            .append('\t').append(p.nearConcurrent.sum()).append('\t').append(p.lookupsDuringTick.sum()).append('\t').append(p.positionCount)
                            .append('\n');
                }
                Path dir = Path.of("logs");
                Files.createDirectories(dir);
                Path tmp = dir.resolve("nestworld-crossdomain.txt.tmp");
                Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
                Files.move(tmp, dir.resolve("nestworld-crossdomain.txt"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException e) {
                hookErrors.increment();
            }
        }
    }
}
