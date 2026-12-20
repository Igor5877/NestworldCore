package net.nestworld.region;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Region-sharding for Nether/End, Stage 1: one dimension NestWorld manages, and everything
 * needed to run that dimension's own region-parallel tick — the "physical field migration"
 * explicitly deferred from Stage 0a (see that stage's own scope-correction, in project memory
 * as "nether-end-sharding-stage0a-done"). {@code NestworldRegionSystem} keeps exactly the state
 * that's genuinely dimension-agnostic (the {@code dimensions} map itself, shared {@code pins},
 * the single shared main-thread identity, the destination-keyed portal/dimension-change defer
 * queues, which were already built dimension-aware in Stage 0.5) and delegates everything else
 * — the actual tick machinery, one instance per managed dimension.
 *
 * <p>Field/method ownership here mirrors {@code NestworldRegionSystem}'s pre-Stage-1 shape
 * closely on purpose: most of {@link #tick(BooleanSupplier)}'s body is the former {@code
 * tickAllRegions()} moved verbatim, with {@code overworld} references replaced by {@code
 * this.level} — minimizing the risk of subtly changing tick-orchestration logic while moving it.
 */
public final class NestworldDimensionRegion {

    private static final Logger LOGGER = LogManager.getLogger("NestWorld/RegionSystem");
    private static final net.nestworld.gmeil.ExecutionGateway GMEIL_GATEWAY =
            new net.nestworld.gmeil.ExecutionGateway(net.nestworld.gmeil.PolicyRegistry.conservative());

    /** Phase 1 OBSERVE counters; this does not change where callbacks execute. */
    public static java.util.Map<net.nestworld.gmeil.ExecutionKey, net.nestworld.gmeil.ExecutionMetrics.Snapshot>
    gmeilObservationSnapshot() {
        return GMEIL_GATEWAY.metrics().snapshot();
    }

    /** Player-tick errors (both the main-thread path and the #31.3 region-thread experiment)
     *  logged only "tick error: null" forever -- {@code Throwable.getMessage()} on a bare NPE
     *  is null, so the actual cause was never captured. Mirrors {@link RegionThread}'s
     *  TICK_ERROR_STACKS: full stack for the first few occurrences, then just class+message. */
    private static final java.util.concurrent.atomic.AtomicInteger PLAYER_TICK_ERROR_STACKS =
            new java.util.concurrent.atomic.AtomicInteger();

    private final ServerLevel level;
    private final ResourceKey<Level> key;

    // --- Subsystems ---
    private final WorldGrid grid;
    private final RegionTree tree;
    private final RegionThreadPool pool;
    private final RegionSplitManager splitManager;
    private final BoundaryManager boundaryManager;
    /** CORE-SPLIT-DENSE-BE-GUARD-001 Stage 0 telemetry (measurement only); null when disabled. */
    private final SplitGuardTelemetry splitGuardTelemetry;
    private final BoundarySignalQueue signalQueue;
    private final BoundaryEntityTransfer entityTransfer;
    private final CrossRegionCapabilityBus capabilityBus;
    private final RegionChunkView chunkView;

    /** Per-chunk block-tick load signal, feeding the load-aware split scorer. Per-dimension:
     *  raw chunk coordinates numerically collide across dimensions (same hazard {@link WorldGrid}
     *  itself is stamped against), so a shared instance would let one dimension's block-tick
     *  load corrupt another's split scoring. */
    private final BlockTickHeat blockTickHeat = new BlockTickHeat();

    /** Layer 3: pre-generate the frontier ahead of moving players (default off). Per-dimension
     *  so a player's last-known position isn't mixed across a dimension crossing. */
    private final PredictiveChunkGen predictiveGen = new PredictiveChunkGen();

    public PredictiveChunkGen predictiveGen() { return this.predictiveGen; }

    /** Entities spawned by region threads (off-main addFreshEntity), drained on
     *  main each tick so ChunkMap entity tracking is never mutated concurrently.
     *  Bounded (anti-grief spawn-flood cap) — offer() refuses atomically when full,
     *  so there is no separate counter to fall out of sync with the queue. */
    private record PendingEntitySpawn(ServerLevel destination, Entity entity) {}
    private final LinkedBlockingQueue<PendingEntitySpawn> deferredSpawns =
            new LinkedBlockingQueue<>(NestworldTuning.DEFERRED_SPAWN_QUEUE_CAP);

    /** Entity-tracking removals queued by region threads (off-main discard, e.g.
     *  TNT consumed by an explosion), drained on main each tick so ChunkMap's
     *  non-thread-safe entityMap is never mutated concurrently with its own tick
     *  iteration. Symmetric with {@link #deferredSpawns}; bounded by the live
     *  entity count, so no cap is needed (you cannot remove more than exist). */
    private final Queue<Entity> deferredRemovals = new ConcurrentLinkedQueue<>();

    /** Entity-tracking ADDS queued by region threads: a section-move visibility transition
     *  (entity walks/teleports into an entity-ticking section during a region tick) calls
     *  ServerChunkCache.addEntity off-main, which must not touch ChunkMap's entityMap.
     *  Drained on main AFTER {@link #deferredRemovals}, so a leave+re-enter within one tick
     *  resolves to the correct final tracked state. Bounded by the live entity count. */
    private final Queue<Entity> deferredTrackingAdds = new ConcurrentLinkedQueue<>();

    /** Wire updates whose network left its region; re-run on main next tick. Stage 2
     *  (docs/LOCAL_TICK_STAGE4.md): wrapped in the tagged RegionMessage shape. */
    private final Queue<RegionMessage<BlockPos>> deferredWireUpdates = new ConcurrentLinkedQueue<>();

    private final Map<WorldRegion, List<Runnable>> randomTickBuckets = new IdentityHashMap<>();

    // Phase timing accumulators (ns), logged every TIMING_LOG_INTERVAL ticks.
    private static final boolean TIMING_LOG =
            !"false".equalsIgnoreCase(System.getProperty("nestworld.timingLog", "true"));
    private static final int TIMING_LOG_INTERVAL = 200;
    private final long[] phaseNanos = new long[NESTWORLD_PHASE_COUNT];
    private int timedTicks = 0;
    private final long[] phaseNanosCumulative = new long[NESTWORLD_PHASE_COUNT];
    private long timedTicksCumulative = 0;

    // Self-test driven by env var NESTWORLD_AUTOSPLIT=<tick>: forces a split at
    // that tick and a merge back 600 ticks later, exercising the full lifecycle.
    private static final int AUTOSPLIT_AT_TICK =
            Integer.parseInt(System.getenv().getOrDefault("NESTWORLD_AUTOSPLIT", "-1"));
    private long totalTicks = 0;
    private WorldRegion[] autosplitChildren = null;

    // Periodic layout save: shutdown is the primary save point, but a crash
    // between shutdowns would lose the topology and bring back the cold-start
    // freeze. Re-save every interval, but only when the layout actually changed
    // since the last write (a tiny NBT file, so the I/O is negligible).
    private static final long LAYOUT_SAVE_INTERVAL_TICKS =
            Long.getLong("nestworld.layoutSaveIntervalTicks", 6000L); // ~5 min
    private long layoutSaveTickCounter = 0;
    private int lastSavedLayoutVersion = -1;

    // Self-test driven by env var NESTWORLD_RANDOMTICK_TEST=<speed>.
    private static final int RANDOMTICK_TEST_SPEED =
            Integer.parseInt(System.getenv().getOrDefault("NESTWORLD_RANDOMTICK_TEST", "-1"));

    private static final int BORDER_BAND_CHUNKS = NestworldTuning.BORDER_BAND_CHUNKS;

    /** When true, region borders near players are outlined with particles (shared toggle,
     *  see {@link NestworldRegionSystem#showBorders}). */
    private static final int BORDER_VIEW_RANGE = 96;
    private int borderParticleTimer = 0;

    private int bePhaseLogCountdown = 0;
    private int beTraceCountdown = 0;
    static final BlockPos BE_TRACE_POS;
    /** #28 narrow instrumentation (2026-08-27): public accessor so LevelChunk's
     *  addAndRegisterBlockEntity() can reuse the same -Dnestworld.beTracePos flag without a new
     *  system property. */
    public static boolean nestworldMatchesTracePos(BlockPos pos) {
        return BE_TRACE_POS != null && BE_TRACE_POS.equals(pos);
    }
    static {
        String s = System.getProperty("nestworld.beTracePos");
        BlockPos p = null;
        if (s != null) {
            String[] parts = s.split(",");
            p = new BlockPos(Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()), Integer.parseInt(parts[2].trim()));
        }
        BE_TRACE_POS = p;
    }

    /** P0.1 per-tick correlation accumulator (cumulative averages + max, main-thread-only). */
    private final TickCorrelation correlation = new TickCorrelation();

    static final class TickCorrelation {
        long ticks = 0;
        long tickWallSum = 0, tickWallMax = 0;
        long pollSum = 0;
        long regionMaxSum = 0;
        long latchWaitSum = 0;
        long outsideSum = 0, outsideMax = 0;

        void record(long tickWall, long poll, long regionMax, long latchWait, long outside) {
            ticks++;
            tickWallSum += tickWall;
            if (tickWall > tickWallMax) tickWallMax = tickWall;
            pollSum += poll;
            regionMaxSum += regionMax;
            latchWaitSum += latchWait;
            outsideSum += outside;
            if (outside > outsideMax) outsideMax = outside;
        }

        String snapshot() {
            if (ticks == 0) return "no ticks recorded yet";
            return String.format(
                "tick correlation over %,d ticks (avg ms, tick_wall max=%.3fms):%n" +
                "  tick_wall=%.3f%n" +
                "   +-- pollTask_total     =%.3f%n" +
                "   +-- region_tick_total  =%.3f (max single region, summed across this tick's rounds)%n" +
                "   +-- actual_latch_wait  =%.3f (idle park, NOT doing pollTask work)%n" +
                "   +-- outside_pollTask   =%.3f (max=%.3fms) (ghostzones/splitmerge/entityXfer/vanilla-tick/etc.)%n",
                ticks, tickWallMax / 1e6,
                tickWallSum / 1e6 / ticks,
                pollSum / 1e6 / ticks,
                regionMaxSum / 1e6 / ticks,
                latchWaitSum / 1e6 / ticks,
                outsideSum / 1e6 / ticks, outsideMax / 1e6);
        }
    }

    /**
     * Constructs every subsystem for {@code level}. {@code sharedPins} is the ONE
     * cross-dimension pin table (operator-facing pin/unpin is dimension-independent by
     * nature — see {@link NestworldRegionSystem#getPins()}), passed in rather than owned here.
     * {@code savedLayoutOrNull} is this dimension's own persisted BSP layout, if any.
     */
    NestworldDimensionRegion(ServerLevel level, NestworldPins sharedPins, CompoundTag savedLayoutOrNull) {
        this.level = level;
        this.key = level.dimension();

        this.grid = new WorldGrid(key);
        boolean restored = savedLayoutOrNull != null;
        if (restored) {
            this.tree = new RegionTree(grid, savedLayoutOrNull);
        } else {
            int r = NestworldRegionSystem.INITIAL_REGION_HALF_SPAN;
            this.tree = new RegionTree(grid, new WorldRegion(grid.nextId(), key, -r, -r, r, r));
        }
        this.pool = new RegionThreadPool(level);
        this.boundaryManager = new BoundaryManager(level, grid);
        this.signalQueue = new BoundarySignalQueue(level);
        this.entityTransfer = new BoundaryEntityTransfer(level, grid, sharedPins);
        this.capabilityBus = new CrossRegionCapabilityBus(level, grid, boundaryManager);
        this.chunkView = new RegionChunkView(grid, boundaryManager);
        this.splitManager = new RegionSplitManager(tree, pool, blockTickHeat);
        if (SplitGuardTelemetry.ENABLED) {
            this.splitGuardTelemetry = new SplitGuardTelemetry(level);
            boundaryManager.splitGuardTelemetry = splitGuardTelemetry;
            final SplitGuardTelemetry nestworldTel = splitGuardTelemetry;
            splitGuardTelemetry.merger = (a, b) -> splitManager.doMerge(a, b, "split-regret");
            // SPLIT-GUARD-ENFORCE-001: border view + the same merge path, used only with -Dnestworld.splitGuardEnforce=true
            splitGuardTelemetry.tree = tree;
            splitGuardTelemetry.borderMerger = (a, b) -> splitManager.doMerge(a, b, "split-guard-border");
            splitManager.splitObserver = new RegionSplitManager.SplitObserver() {
                @Override
                public void beforeSplit(WorldRegion region, SplitAxis axis, int cut, String reason) {
                    nestworldTel.predict(region, axis, cut, reason, NestworldRegionSystem.get().getPins(), NestworldDimensionRegion.this);
                }

                @Override
                public void afterSplit(WorldRegion[] children) {
                    nestworldTel.splitApplied(children);
                }

                @Override
                public void wantsSplit(WorldRegion region, String reason, SplitAxis axis, Integer cut) {
                    if (!"off".equals(SplitGuardTelemetry.MODE)) {
                        nestworldTel.shadowScore(region, reason, axis, cut, NestworldRegionSystem.get().getPins(), NestworldDimensionRegion.this);
                    }
                }

                @Override
                public boolean enforcing() {
                    return SplitGuardTelemetry.ENFORCE;
                }

                @Override
                public RegionSplitManager.CutChoice decide(WorldRegion region, String reason, SplitAxis axis, Integer cut) {
                    SplitGuardTelemetry.Verdict v = nestworldTel.decide(region, reason, axis, cut,
                            NestworldRegionSystem.get().getPins(), NestworldDimensionRegion.this);
                    return v == null ? null : new RegionSplitManager.CutChoice(v.axis(), v.cut());
                }
            };
        } else {
            this.splitGuardTelemetry = null;
        }

        for (WorldRegion region : tree.getActiveRegions()) pool.spawn(region);

        if (restored) {
            LOGGER.info("NestWorld restored saved layout for {} — {} region(s): {}",
                    key.location(), tree.getActiveRegions().size(), tree.getActiveRegions());
        } else {
            LOGGER.info("NestWorld started for {} — initial region: {}",
                    key.location(), tree.getActiveRegions().get(0));
        }
    }

    // --- Identity/accessors ---

    public ServerLevel getLevel() { return level; }
    public ResourceKey<Level> getKey() { return key; }
    public WorldGrid getGrid() { return grid; }
    public RegionTree getTree() { return tree; }
    public RegionThreadPool getPool() { return pool; }
    public RegionSplitManager getSplitManager() { return splitManager; }
    public BoundaryManager getBoundaryManager() { return boundaryManager; }
    public SplitGuardTelemetry getSplitGuardTelemetry() { return splitGuardTelemetry; }
    public BoundarySignalQueue getSignalQueue() { return signalQueue; }
    public BoundaryEntityTransfer getEntityTransfer() { return entityTransfer; }
    public CrossRegionCapabilityBus getCapabilityBus() { return capabilityBus; }
    public RegionChunkView getChunkView() { return chunkView; }
    BlockTickHeat getBlockTickHeat() { return blockTickHeat; }

    /** The region owning chunk (cx,cz) if the chunk sits strictly inside its interior (outside
     *  the border band); null routes the work to the main-thread bucket. */
    WorldRegion interiorRegionFor(int cx, int cz) {
        WorldRegion region = grid.getRegionForChunk(cx, cz);
        if (region != null
                && cx >= region.getMinChunkX() + BORDER_BAND_CHUNKS && cx <= region.getMaxChunkX() - BORDER_BAND_CHUNKS
                && cz >= region.getMinChunkZ() + BORDER_BAND_CHUNKS && cz <= region.getMaxChunkZ() - BORDER_BAND_CHUNKS) {
            return region;
        }
        return null;
    }

    // -----------------------------------------------------------------------
    // Block-entity execution domain (AE2-BE-READY-001 R1-a scope 1). The ONE place that decides
    // which thread ticks a block entity: runBlockEntityPhase buckets with it, and
    // BlockEntityExecutionDomain resolves/re-resolves enqueued work with it, so the two cannot
    // drift. Not grid ownership: a border-band block entity belongs to grid region R but executes
    // on main.
    // -----------------------------------------------------------------------

    static final int BE_POLICY_NORMAL = 0, BE_POLICY_PINNED = 1, BE_POLICY_CASCADE_SAFE = 2;

    /** Type-level exception for a block-entity type id ({@code TickingBlockEntity.getType()} form);
     *  {@code null} means no type exception applies. */
    static int blockEntityTypePolicy(NestworldPins pins, String typeId) {
        if (typeId == null) return BE_POLICY_NORMAL;
        if (!pins.isBeEmpty() && pins.isBePinned(typeId)) return BE_POLICY_PINNED;
        if (!pins.isCascadeSafeBeEmpty() && pins.isCascadeSafeBe(typeId)) return BE_POLICY_CASCADE_SAFE;
        return BE_POLICY_NORMAL;
    }

    /** {@link #blockEntityTypePolicy} plus the position pins (CORE-PINZONE-001): a pinned position is PINNED whatever
     *  its type. */
    int blockEntityPolicy(NestworldPins pins, String typeId, BlockPos pos) {
        int policy = blockEntityTypePolicy(pins, typeId);
        if (policy != BE_POLICY_PINNED && !pins.isBePositionPinEmpty() && pins.isBePositionPinned(key, pos.asLong())) {
            return BE_POLICY_PINNED;
        }
        return policy;
    }

    // -----------------------------------------------------------------------
    // BEPOLICY-001: MAIN-only cache of blockEntityPolicy() per ticker (see NestworldTuning.BE_POLICY_CACHE).
    // An entry is reused only while (a) the ticker's CURRENT underlying BlockEntityType is the same object
    // (RebindableTickingBlockEntityWrapper may rebind to another type at the same position), (b) the position is
    // the same, (c) NestworldPins.bePolicyVersion() is unchanged and (d) the pins instance is the same. The entry holds the
    // TYPE part only (BEPOLICY-002, 2026-11-30): position pins are applied live on every lookup and do not bump the version. The
    // routing step (blockEntityRegionFor) is NOT cached: the grid can change on split/merge.
    // -----------------------------------------------------------------------
    private static final class BePolicyEntry {
        Object typeKey;
        long pos;
        long version;
        int policy;
        int seenPhase;
    }

    private final it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap<net.minecraft.world.level.block.entity.TickingBlockEntity, BePolicyEntry>
            bePolicyCache = new it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap<>();
    private NestworldPins bePolicyCachePins;
    private int bePolicyPhase;
    private long bePolicyVerifyCounter;
    /** Set when verify found a mismatch: the cache stays off for the rest of the run (all dimensions). */
    static volatile boolean bePolicyCacheDisabled;
    static final java.util.concurrent.atomic.AtomicLong BE_POLICY_HITS = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong BE_POLICY_MISSES = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong BE_POLICY_VERIFIED = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong BE_POLICY_MISMATCHES = new java.util.concurrent.atomic.AtomicLong();

    /** Same result as {@code blockEntityPolicy(pins, ticker.getType(), ticker.getPos())}; MAIN thread only. */
    private int cachedBlockEntityPolicy(NestworldPins pins,
                                        net.minecraft.world.level.block.entity.TickingBlockEntity ticker, BlockPos pos) {
        Object typeKey;
        if (!NestworldTuning.BE_POLICY_CACHE || bePolicyCacheDisabled || (typeKey = ticker.nestworldTypeKey()) == null) {
            return blockEntityPolicy(pins, ticker.getType(), pos);
        }
        if (pins != bePolicyCachePins) {
            bePolicyCache.clear();
            bePolicyCachePins = pins;
        }
        long posLong = pos.asLong();
        BePolicyEntry e = bePolicyCache.get(ticker);
        long version = pins.bePolicyVersion();   // sampled BEFORE any recompute (writers bump after mutating)
        if (e != null && e.typeKey == typeKey && e.pos == posLong && e.version == version) {
            e.seenPhase = bePolicyPhase;
            BE_POLICY_HITS.incrementAndGet();
            int cached = withPositionPin(pins, e.policy, posLong);   // BEPOLICY-002: entry = type part, position pins live
            if (NestworldTuning.BE_POLICY_CACHE_VERIFY > 0 && ++bePolicyVerifyCounter % NestworldTuning.BE_POLICY_CACHE_VERIFY == 0) {
                String typeId = ticker.getType();
                int stock = blockEntityPolicy(pins, typeId, pos);
                BE_POLICY_VERIFIED.incrementAndGet();
                if (stock != cached) {
                    BE_POLICY_MISMATCHES.incrementAndGet();
                    bePolicyCacheDisabled = true;
                    LOGGER.error("BEPOLICY-001 verify MISMATCH in {} at {} type {}: cached policy {} (version {}) != stock {} "
                                    + "(version now {}) -- policy cache DISABLED for this run",
                            key.location(), pos, typeId, e.policy, e.version, stock, pins.bePolicyVersion());
                    return stock;
                }
            }
            return cached;
        }
        BE_POLICY_MISSES.incrementAndGet();
        int policy = blockEntityTypePolicy(pins, ticker.getType());     // BEPOLICY-002: cache the type part only
        if (e == null) {
            e = new BePolicyEntry();
            bePolicyCache.put(ticker, e);
        }
        e.typeKey = typeKey;
        e.pos = posLong;
        e.version = version;
        e.policy = policy;
        e.seenPhase = bePolicyPhase;
        return withPositionPin(pins, policy, posLong);
    }

    /** BEPOLICY-002: {@link #blockEntityPolicy} = type part + position pins (CORE-PINZONE-001), position read live. Position
     *  pin churn (AE2 neighbour affinity on chunk load/unload) no longer invalidates the whole per-ticker cache. */
    private int withPositionPin(NestworldPins pins, int typePolicy, long posLong) {
        if (typePolicy != BE_POLICY_PINNED && !pins.isBePositionPinEmpty() && pins.isBePositionPinned(key, posLong)) {
            return BE_POLICY_PINNED;
        }
        return typePolicy;
    }

    /** BEPOLICY-001: BlockEntityType identity -> getType() string, for TickAttribution only (any thread). The id of a
     *  registered type never changes; tickers without a type key fall back to getType(). */
    private static final java.util.concurrent.ConcurrentHashMap<Object, String> BE_TYPE_IDS = new java.util.concurrent.ConcurrentHashMap<>();

    private static String beTypeIdForAttribution(net.minecraft.world.level.block.entity.TickingBlockEntity ticker) {
        Object typeKey = NestworldTuning.BE_POLICY_CACHE ? ticker.nestworldTypeKey() : null;
        if (typeKey == null) return ticker.getType();
        String id = BE_TYPE_IDS.get(typeKey);
        if (id == null) {
            id = ticker.getType();
            BE_TYPE_IDS.putIfAbsent(typeKey, id);
        }
        return id;
    }

    /** Called once per BE phase (MAIN): drops entries for tickers that were not due in the previous phase. */
    private void bePolicyCacheNextPhase() {
        int phase = ++bePolicyPhase;
        if ((phase & 127) == 0 && !bePolicyCache.isEmpty()) {
            int keepFrom = phase - 1;
            bePolicyCache.values().removeIf(en -> en.seenPhase < keepFrom);
        }
    }

    /** One-line status for /nestworld (BEPOLICY-001). */
    static String bePolicyCacheStatus() {
        return "bePolicyCache=" + (NestworldTuning.BE_POLICY_CACHE && !bePolicyCacheDisabled ? "on" : "off")
                + (bePolicyCacheDisabled ? "(disabled by verify mismatch)" : "")
                + " hits=" + BE_POLICY_HITS.get() + " misses=" + BE_POLICY_MISSES.get()
                + " verified=" + BE_POLICY_VERIFIED.get() + " mismatches=" + BE_POLICY_MISMATCHES.get()
                + " verifyEvery=" + NestworldTuning.BE_POLICY_CACHE_VERIFY;
    }

    /** The region whose thread executes block-entity work of {@code policy} at chunk (cx,cz), or
     *  null for the main thread: pinned → main; cascade-safe → its grid region (band included);
     *  otherwise the region whose interior contains the chunk; border band / no region → main. */
    WorldRegion blockEntityRegionFor(int policy, int cx, int cz) {
        return policy == BE_POLICY_PINNED ? null
                : policy == BE_POLICY_CASCADE_SAFE ? grid.getRegionForChunk(cx, cz)
                : interiorRegionFor(cx, cz);
    }

    /** Canonical BE execution-domain resolution for chunk (cx,cz) and block-entity type
     *  {@code typeId}: the region whose thread runs it, or null for main. Safe from any thread. */
    public WorldRegion resolveBlockEntityRegion(BlockPos pos, String typeId) {
        return blockEntityRegionFor(blockEntityPolicy(NestworldRegionSystem.get().getPins(), typeId, pos),
                pos.getX() >> 4, pos.getZ() >> 4);
    }

    /** MAIN-domain block-entity tasks of this dimension, drained on the main thread by {@link #tick}. */
    private final Queue<BlockEntityExecutionDomain.Task> mainBlockEntityTasks = new ConcurrentLinkedQueue<>();

    void enqueueMainBlockEntityTask(BlockEntityExecutionDomain.Task task) {
        mainBlockEntityTasks.add(task);
    }

    int mainBlockEntityTaskCount() {
        return mainBlockEntityTasks.size();
    }

    /** Runs (or re-routes) the MAIN-domain tasks queued before this call; tasks re-routed back to
     *  main during the pass wait for the next pass. Main thread only. */
    private void drainMainBlockEntityTasks() {
        for (int n = mainBlockEntityTasks.size(); n > 0; n--) {
            BlockEntityExecutionDomain.Task task = mainBlockEntityTasks.poll();
            if (task == null) break;
            BlockEntityExecutionDomain.runOnMain(task);
        }
    }

    void routeScheduledTick(BlockPos pos, Runnable run,
                             Map<WorldRegion, List<Runnable>> buckets, List<Runnable> mainBucket) {
        routeScheduledTick(pos, run, ScheduledTickHandoffMetrics.Tagged.OTHER, buckets, mainBucket);
    }

    /** {@code kind} is one of {@link ScheduledTickHandoffMetrics.Tagged}'s BLOCK/FLUID/OTHER --
     *  see that class's javadoc for why this tag needs to survive past this bucketing step. */
    void routeScheduledTick(BlockPos pos, Runnable run, int kind,
                             Map<WorldRegion, List<Runnable>> buckets, List<Runnable> mainBucket) {
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        blockTickHeat.recordVetoable(cx, cz);
        WorldRegion region = interiorRegionFor(cx, cz);
        Runnable tagged = switch (kind) {
            case ScheduledTickHandoffMetrics.Tagged.BLOCK -> ScheduledTickHandoffMetrics.tagBlock(run, pos);
            case ScheduledTickHandoffMetrics.Tagged.FLUID -> ScheduledTickHandoffMetrics.tagFluid(run, pos);
            default -> run;
        };
        if (net.nestworld.region.jfr.RedstoneDiagFilter.matches(pos)) {
            Thread nestworldT = Thread.currentThread();
            net.nestworld.region.jfr.NwDiagLog.route(pos.toShortString(),
                    region != null ? ("region-" + region.getId()) : "main",
                    nestworldT.getName(), nestworldT.getId());
        }
        if (region != null) {
            buckets.computeIfAbsent(region, r -> new ArrayList<>()).add(tagged);
        } else {
            mainBucket.add(tagged);
        }
    }

    void deferWireUpdate(WorldRegion sourceRegion, BlockPos pos) {
        deferredWireUpdates.add(RegionMessage.wireUpdate(sourceRegion, level.getServer().getTickCount(), pos.immutable()));
    }

    boolean queueEntitySpawn(Entity e) {
        if (e.level() != level) return false;
        return deferredSpawns.offer(new PendingEntitySpawn(level, e));
    }

    private void drainDeferredSpawns() {
        long deadlineNanos = System.nanoTime() + NestworldTuning.DEFERRED_SPAWN_BUDGET_NANOS;
        PendingEntitySpawn pending;
        int nestworldProcessed = 0;
        while ((pending = deferredSpawns.poll()) != null) {
            Entity e = pending.entity();
            try {
                // Preserve the exact destination, even if dimension keys are changed by a
                // simulation. If an entity legitimately moved while queued, use its current
                // server world rather than registering it in two different worlds.
                ServerLevel destination = pending.destination();
                if (e.level() != destination) {
                    if (!(e.level() instanceof ServerLevel current)) {
                        throw new IllegalStateException("Queued server entity changed to a non-server world");
                    }
                    destination = current;
                }
                destination.addFreshEntity(e);
            } catch (Throwable t) {
                LOGGER.warn("Deferred entity spawn failed: {}", t.toString());
            }
            nestworldProcessed++;
            if (nestworldProcessed >= NestworldTuning.MAX_DEFERRED_SPAWNS_PER_TICK) break;
            if ((nestworldProcessed & 15) == 0 && System.nanoTime() >= deadlineNanos) break;
        }
    }

    void queueEntityRemoval(Entity e) {
        deferredRemovals.add(e);
    }

    private void drainDeferredRemovals() {
        Entity e;
        while ((e = deferredRemovals.poll()) != null) {
            try {
                level.getChunkSource().removeEntity(e);
            } catch (Throwable t) {
                LOGGER.warn("Deferred entity removal failed: {}", t.toString());
            }
        }
    }

    void queueEntityTrackingAdd(Entity e) {
        deferredTrackingAdds.add(e);
    }

    private void drainDeferredTrackingAdds() {
        Entity e;
        while ((e = deferredTrackingAdds.poll()) != null) {
            if (e.isRemoved()) continue;
            try {
                level.getChunkSource().addEntity(e);
            } catch (IllegalStateException dup) {
                LOGGER.debug("Deferred tracking add skipped (already tracked): {}", e.getUUID());
            } catch (Throwable t) {
                LOGGER.warn("Deferred entity tracking add failed: {}", t.toString());
            }
        }
    }

    /** Called from the patched ServerLevel.tickChunk (via {@link NestworldRegionSystem#queueRandomTicksFor}). */
    void queueRandomTick(WorldRegion region, Runnable work) {
        randomTickBuckets.computeIfAbsent(region, r -> new ArrayList<>()).add(work);
    }

    /** Runs the queued per-chunk random ticks on their region threads (parallel). */
    void flushRandomTicksPhase() {
        if (randomTickBuckets.isEmpty()) return;
        pool.runWorkRound(randomTickBuckets, RegionPhase.RANDOM_TICK);
        randomTickBuckets.clear();
    }

    void runScheduledTicksPhase(long gameTime) {
        // NestworldTickOwnership / nestworldMainThreadIdentity / nestworldLevelTicksIterating /
        // nestworldDrainPendingScheduleTicks stay on NestworldRegionSystem — genuinely shared
        // (one main thread across every dimension); see NestworldRegionSystem.runScheduledTicksPhase.
        Map<WorldRegion, List<Runnable>> buckets = new IdentityHashMap<>();
        List<Runnable> mainBucket = new ArrayList<>();

        NestworldRegionSystem.nestworldLevelTicksIterating = true;
        try {
            level.getBlockTicks().tick(gameTime, 65536, (pos, block) ->
                    routeScheduledTick(pos, () -> level.nestworldRunBlockTick(pos, block),
                            ScheduledTickHandoffMetrics.Tagged.BLOCK, buckets, mainBucket));
            level.getFluidTicks().tick(gameTime, 65536, (pos, fluid) ->
                    routeScheduledTick(pos, () -> level.nestworldRunFluidTick(pos, fluid),
                            ScheduledTickHandoffMetrics.Tagged.FLUID, buckets, mainBucket));
        } finally {
            NestworldRegionSystem.nestworldLevelTicksIterating = false;
        }

        for (Runnable r : mainBucket) {
            try {
                r.run();
            } catch (Throwable t) {
                LOGGER.warn("Main-band scheduled tick failed: {}", t.toString());
            }
        }
        pool.runWorkRound(buckets, RegionPhase.SCHEDULED_TICK);
    }

    /** Drains and runs the level's block-event queue, bucketed per region. */
    void runBlockEventsPhase() {
        List<net.minecraft.world.level.BlockEventData> due = level.nestworldDrainBlockEvents();
        if (due.isEmpty()) return;

        Map<WorldRegion, List<Runnable>> buckets = new IdentityHashMap<>();
        List<Runnable> mainBucket = new ArrayList<>();
        for (net.minecraft.world.level.BlockEventData e : due) {
            Runnable run = () -> {
                if (level.nestworldShouldTickBlocksAt(e.pos())) {
                    if (level.nestworldDoBlockEvent(e)) {
                        level.nestworldBroadcastBlockEvent(e);
                    }
                } else {
                    level.nestworldRescheduleBlockEvent(e);
                }
            };
            routeScheduledTick(e.pos(), run, buckets, mainBucket);
        }
        for (Runnable r : mainBucket) {
            try {
                r.run();
            } catch (Throwable t) {
                LOGGER.warn("Main-band block event failed: {}", t.toString());
            }
        }
        pool.runWorkRound(buckets, RegionPhase.BLOCK_EVENT);
    }

    /** Ticks a bucket of block entities with per-BE isolation. {@code pins} is the shared
     *  cross-dimension pin table (passed in — not owned here, see the constructor javadoc). */
    private void tickBlockEntityList(NestworldPins pins,
                                      List<net.minecraft.world.level.block.entity.TickingBlockEntity> list) {
        // MINING-STALL-001: attribution collected per list, published once per chunk/type (TickAttribution.BlockEntityBatch).
        TickAttribution.BlockEntityBatch nestworldAttr = new TickAttribution.BlockEntityBatch(level.dimension().location().toString());
        try {
        for (net.minecraft.world.level.block.entity.TickingBlockEntity ticker : list) {
            if (BE_TRACE_POS != null && BE_TRACE_POS.equals(ticker.getPos())) {
                BlockPos pos = ticker.getPos();
                int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
                net.minecraft.world.level.chunk.LevelChunk c = level.getChunkSource().getChunkNow(cx, cz);
                LOGGER.info("BE trace exec {} on [{}]: removed={} fullStatus={} entitiesLoaded={}",
                        pos, Thread.currentThread().getName(), ticker.isRemoved(),
                        c == null ? "NO_CHUNK" : c.getFullStatus(),
                        level.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(cx, cz)));
            }
            try {
                long nestworldTickAttrStart = System.nanoTime();
                if (NestworldTuning.GMEIL_OBSERVE) {
                    String typeId = ticker.getType();
                    int separator = typeId.indexOf(':');
                    String modId = separator < 0 ? "unknown" : typeId.substring(0, separator);
                    var key = new net.nestworld.gmeil.ExecutionKey("forge",
                            net.nestworld.gmeil.ExecutionSource.BLOCK_ENTITY_TICK, modId,
                            ticker.getClass().getName(), "tick", "()V");
                    int regionId = Thread.currentThread() instanceof RegionThread regionThread
                            ? regionThread.getRegion().getId()
                            : net.nestworld.gmeil.ExecutionContext.NO_REGION;
                    GMEIL_GATEWAY.observe(key, level.getServer().getTickCount(), "BLOCK_ENTITY",
                            regionId, level.getServer().isSameThread(), () -> BlockEntityDomainHandoff.tickOrRoute(level, ticker));
                } else {
                    BlockEntityDomainHandoff.tickOrRoute(level, ticker);
                }
                long nestworldTickAttrNanos = System.nanoTime() - nestworldTickAttrStart;
                BlockPos nestworldBePos = ticker.getPos();
                nestworldAttr.add(beTypeIdForAttribution(ticker),
                        net.minecraft.world.level.ChunkPos.asLong(nestworldBePos.getX() >> 4, nestworldBePos.getZ() >> 4),
                        nestworldTickAttrNanos);
            } catch (Throwable err) {
                if (pins.isAutoPinEnabled()) {
                    BlockPos p = ticker.getPos();
                    pins.noteBlockEntityTickError(ticker.getType(), err, AutoPinDiagnostics.context(
                            key.location().toString(), p.getX() + "," + p.getY() + "," + p.getZ()));
                }
                LOGGER.warn("Block entity tick failed at {}: {}", ticker.getPos(), err.toString());
            }
        }
        } finally {
            nestworldAttr.flush();
        }
    }

    /** Buckets and runs the tickers collected by the patched tickBlockEntities. */
    void runBlockEntityPhase(NestworldPins pins,
                              List<net.minecraft.world.level.block.entity.TickingBlockEntity> due) {
        Map<WorldRegion, List<net.minecraft.world.level.block.entity.TickingBlockEntity>> beBuckets =
                new IdentityHashMap<>();
        List<net.minecraft.world.level.block.entity.TickingBlockEntity> mainBes = new ArrayList<>();
        boolean traced = false;
        bePolicyCacheNextPhase();   // BEPOLICY-001
        for (net.minecraft.world.level.block.entity.TickingBlockEntity ticker : due) {
            BlockPos pos = ticker.getPos();
            if (BE_TRACE_POS != null && BE_TRACE_POS.equals(pos)) traced = true;
            int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
            int policy = cachedBlockEntityPolicy(pins, ticker, pos);   // BEPOLICY-001
            if (policy != BE_POLICY_NORMAL) {
                blockTickHeat.record(cx, cz);
            } else {
                blockTickHeat.recordVetoable(cx, cz);
            }
            WorldRegion region = blockEntityRegionFor(policy, cx, cz);
            if (region == null) {
                mainBes.add(ticker);
            } else {
                beBuckets.computeIfAbsent(region, r -> new ArrayList<>()).add(ticker);
            }
        }
        if (BE_TRACE_POS != null && !traced && ++beTraceCountdown >= 40) {
            beTraceCountdown = 0;
            LOGGER.info("BE trace {}: NOT in due list (not collected on main)", BE_TRACE_POS);
        }
        boolean logNow = ++bePhaseLogCountdown >= 200;
        if (logNow) {
            bePhaseLogCountdown = 0;
            StringBuilder sb = new StringBuilder();
            for (var e : beBuckets.entrySet()) {
                sb.append(" #").append(e.getKey().getId()).append('=').append(e.getValue().size());
            }
            DiagReporter.log(LOGGER, org.apache.logging.log4j.Level.INFO,   // CORE-LOG-HOTPATH-001: off the Server thread
                    "BE phase [{}]: due={} main={} buckets:{}", key.location().toString(), due.size(), mainBes.size(), sb.toString());
        }
        long nestworldMainBeStart = System.nanoTime();
        tickBlockEntityList(pins, mainBes);
        if (splitGuardTelemetry != null) splitGuardTelemetry.mainBePhase(System.nanoTime() - nestworldMainBeStart, mainBes.size());
        final int nestworldBeBatch = 32;
        Map<WorldRegion, List<Runnable>> buckets = new IdentityHashMap<>();
        for (var e : beBuckets.entrySet()) {
            final List<net.minecraft.world.level.block.entity.TickingBlockEntity> list = e.getValue();
            List<Runnable> runs = new ArrayList<>((list.size() + nestworldBeBatch - 1) / nestworldBeBatch);
            for (int i = 0; i < list.size(); i += nestworldBeBatch) {
                final List<net.minecraft.world.level.block.entity.TickingBlockEntity> slice =
                        list.subList(i, Math.min(i + nestworldBeBatch, list.size()));
                runs.add(() -> tickBlockEntityList(pins, slice));
            }
            buckets.put(e.getKey(), runs);
        }
        int before = buckets.size();
        pool.runWorkRoundDropIfBacklogged(buckets, RegionPhase.BLOCK_ENTITY);
        if (logNow && buckets.size() != before) {
            LOGGER.info("BE phase [{}]: {} region bucket(s) dropped (backlog)", key.location(), before - buckets.size());
        }
    }

    /**
     * Ticks every loaded entity whose type is pinned, on the main thread. {@code pins} is the
     * shared cross-dimension pin table (passed in — not owned here).
     */
    private void tickPinnedEntitiesOnMain(NestworldPins pins) {
        List<Entity> snapshot = new ArrayList<>();
        for (Entity e : level.getAllEntities()) snapshot.add(e);
        for (Entity entity : snapshot) {
            if (entity.isRemoved() || entity.isPassenger()) continue;
            if (!pins.isPinned(entity.getType())) continue;
            try {
                entity.checkDespawn();
                if (entity.isRemoved()) continue;
                if (!level.isPositionEntityTicking(entity.blockPosition())) continue;
                long nestworldTickAttrStart = System.nanoTime();
                level.tickNonPassenger(entity);
                long nestworldTickAttrNanos = System.nanoTime() - nestworldTickAttrStart;
                TickAttribution.recordEntityTick(
                        net.minecraft.world.entity.EntityType.getKey(entity.getType()).getNamespace(),
                        nestworldTickAttrNanos);
                TickAttribution.recordChunkCost(level.dimension().location().toString(),
                        entity.chunkPosition(), nestworldTickAttrNanos);
            } catch (Throwable t) {
                LOGGER.warn("Pinned entity {} tick error: {}", entity.getType().getDescriptionId(), t.toString());
            }
        }
    }

    // -----------------------------------------------------------------------
    // Persistent region layout
    // -----------------------------------------------------------------------

    /** NBT file holding this dimension's saved BSP layout, under the world's data folder.
     *  The Overworld keeps the pre-Stage-1 unsuffixed filename (existing saves load with zero
     *  migration, and matches the "indistinguishable from today" bar for a single-dimension
     *  setup); any other managed dimension gets a disambiguated filename. */
    private Path layoutFile() {
        String suffix = key == Level.OVERWORLD ? "" : "-" + key.location().getNamespace() + "_" + key.location().getPath();
        return level.getServer().getWorldPath(LevelResource.ROOT)
                .resolve("data").resolve("nestworld-regions" + suffix + ".dat");
    }

    /** Reads this dimension's saved layout, or returns null if there is none / it is
     *  unreadable (first boot, or a world that predates persistence). Static so it can run
     *  BEFORE a {@code NestworldDimensionRegion} exists (the constructor needs the result). */
    static CompoundTag loadSavedLayout(ServerLevel level, ResourceKey<Level> key) {
        String suffix = key == Level.OVERWORLD ? "" : "-" + key.location().getNamespace() + "_" + key.location().getPath();
        File file = level.getServer().getWorldPath(LevelResource.ROOT)
                .resolve("data").resolve("nestworld-regions" + suffix + ".dat").toFile();
        if (!file.isFile()) return null;
        try {
            CompoundTag tag = NbtIo.read(file);
            return (tag != null && tag.contains("root")) ? tag : null;
        } catch (Throwable t) {
            LOGGER.warn("Could not read saved region layout for {} ({}) — starting fresh",
                    key.location(), t.toString());
            return null;
        }
    }

    /** Writes the current BSP layout so the next boot starts already sharded. */
    void saveLayout() {
        try {
            File file = layoutFile().toFile();
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            NbtIo.write(tree.writeNbt(), file);
            lastSavedLayoutVersion = grid.getLayoutVersion();
            LOGGER.info("Saved region layout for {} ({} region(s))",
                    key.location(), tree.getActiveRegions().size());
        } catch (Throwable t) {
            LOGGER.warn("Could not save region layout for {}: {}", key.location(), t.toString());
        }
    }

    private void runRandomTickTest() {
        if (RANDOMTICK_TEST_SPEED <= 0) return;
        net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(0, 0);
        if (chunk != null) {
            net.minecraft.world.level.ChunkPos pos = chunk.getPos();
            WorldRegion region = grid.getRegionForChunk(pos.x, pos.z);
            if (region != null
                    && pos.x >= region.getMinChunkX() + BORDER_BAND_CHUNKS && pos.x <= region.getMaxChunkX() - BORDER_BAND_CHUNKS
                    && pos.z >= region.getMinChunkZ() + BORDER_BAND_CHUNKS && pos.z <= region.getMaxChunkZ() - BORDER_BAND_CHUNKS) {
                queueRandomTick(region, () -> level.nestworldRandomTickChunk(chunk, RANDOMTICK_TEST_SPEED));
                flushRandomTicksPhase();
            }
        }
    }

    private void runAutosplitTest() {
        if (AUTOSPLIT_AT_TICK < 0) return;
        totalTicks++;
        if (totalTicks == AUTOSPLIT_AT_TICK) {
            WorldRegion target = tree.getActiveRegions().get(0);
            LOGGER.info("[AUTOSPLIT TEST] forcing split of {}", target);
            autosplitChildren = splitManager.doSplit(target);
            LOGGER.info("[AUTOSPLIT TEST] split result: {}", (Object) autosplitChildren);
        } else if (totalTicks == AUTOSPLIT_AT_TICK + 600 && autosplitChildren != null) {
            LOGGER.info("[AUTOSPLIT TEST] forcing merge of {} + {}", autosplitChildren[0], autosplitChildren[1]);
            WorldRegion merged = splitManager.doMerge(autosplitChildren[0], autosplitChildren[1]);
            LOGGER.info("[AUTOSPLIT TEST] merge result: {}", merged);
        }
    }

    // -----------------------------------------------------------------------
    // Region border visualisation (/nestworld borders)
    // -----------------------------------------------------------------------

    private void renderBorderParticles() {
        if (!NestworldRegionSystem.showBorders || (++borderParticleTimer % 10) != 0) return;

        for (ServerPlayer player : level.players()) {
            int px = player.getBlockX(), py = player.getBlockY(), pz = player.getBlockZ();

            for (WorldRegion r : grid.getAllRegions()) {
                int west = r.getMinChunkX() << 4;
                int east = (r.getMaxChunkX() + 1) << 4;
                int north = r.getMinChunkZ() << 4;
                int south = (r.getMaxChunkZ() + 1) << 4;

                drawBorderPlaneX(player, west,  north, south, px, py, pz);
                drawBorderPlaneX(player, east,  north, south, px, py, pz);
                drawBorderPlaneZ(player, north, west,  east,  px, py, pz);
                drawBorderPlaneZ(player, south, west,  east,  px, py, pz);
            }
        }
    }

    private void drawBorderPlaneX(ServerPlayer player, int x, int zMin, int zMax, int px, int py, int pz) {
        if (Math.abs(px - x) > BORDER_VIEW_RANGE) return;
        int from = Math.max(zMin, pz - BORDER_VIEW_RANGE);
        int to   = Math.min(zMax, pz + BORDER_VIEW_RANGE);
        for (int z = from; z <= to; z += 2) {
            for (int y = py - 8; y <= py + 12; y += 4) {
                level.sendParticles(player, net.minecraft.core.particles.ParticleTypes.END_ROD,
                        false, x + 0.0, y + 0.5, z + 0.5, 1, 0, 0, 0, 0);
            }
        }
    }

    private void drawBorderPlaneZ(ServerPlayer player, int z, int xMin, int xMax, int px, int py, int pz) {
        if (Math.abs(pz - z) > BORDER_VIEW_RANGE) return;
        int from = Math.max(xMin, px - BORDER_VIEW_RANGE);
        int to   = Math.min(xMax, px + BORDER_VIEW_RANGE);
        for (int x = from; x <= to; x += 2) {
            for (int y = py - 8; y <= py + 12; y += 4) {
                level.sendParticles(player, net.minecraft.core.particles.ParticleTypes.END_ROD,
                        false, x + 0.5, y + 0.5, z + 0.0, 1, 0, 0, 0, 0);
            }
        }
    }

    /**
     * Stage 5 tick-scheduler architecture, Part 3 (docs/LOCAL_TICK_STAGE4.md): applies {@code
     * applyWork} only after acquiring the {@code chunkLock} of every region within {@link
     * NestworldTuning#CASCADE_SAFETY_MARGIN_BLOCKS} of every position in {@code positions}.
     */
    /**
     * Batch-apply Phase 1 (docs/BATCH_APPLY_COALESCING_DESIGN.md): acquires ONE combined
     * lock set for a whole batch of same-type, same-destination messages, applies every
     * message in the batch in its original order, releases once — instead of one lock
     * acquire/release cycle per message (the confirmed remaining Fix 3 bottleneck under
     * Step 5). Whole-batch fail on timeout: nothing is ever half-applied, so no rollback
     * logic is needed (see design doc's "Lock-timeout behavior" section). Fault
     * isolation is per-MESSAGE even though the lock is shared — one message's apply
     * throwing does not skip its batch-mates or leak the lock, matching the old
     * per-message method's behavior exactly (each drain-site call used to be wrapped in
     * its own try/catch; that granularity is preserved here, just inside the batch loop).
     *
     * <p>The lock-acquisition wait is clamped to BOTH this call's own {@code
     * CASCADE_LOCK_TIMEOUT_NANOS} window AND {@code sharedDeadlineNanos} (the same
     * deadline the caller's outer drain loop uses across every region/type in one
     * barrier pass) — Gemini review finding, 2026-08-19: a count-only batch cap does not
     * bound an in-progress batch's lock-wait duration, which would reintroduce the exact
     * starvation shape Fix 3 already fixed once at message granularity (one region's
     * unbounded floor of work ignoring the shared deadline). Whichever deadline is
     * sooner wins.
     */
    void applyBatchWithCascadeGuard(WorldRegion destination, List<RegionMessage<?>> batch,
            java.util.Collection<BlockPos> combinedPositions, long sharedDeadlineNanos,
            java.util.function.Consumer<RegionMessage<?>> perMessageApply) {
        TreeSet<WorldRegion> toLock = new TreeSet<>(Comparator.comparingInt(WorldRegion::getId));
        for (BlockPos pos : combinedPositions) {
            toLock.addAll(grid.getRegionsWithinMargin(pos, NestworldTuning.CASCADE_SAFETY_MARGIN_BLOCKS));
        }
        BatchApplyStats.recordBatchFormed(batch.size(), toLock.size());
        List<WorldRegion> locked = new ArrayList<>(toLock.size());
        List<Long> stamps = new ArrayList<>(toLock.size());
        long batchOwnDeadline = System.nanoTime() + NestworldTuning.CASCADE_LOCK_TIMEOUT_NANOS;
        long deadline = Math.min(batchOwnDeadline, sharedDeadlineNanos);
        try {
            for (WorldRegion r : toLock) {
                long remainingNanos = deadline - System.nanoTime();
                long stamp = 0L;
                if (remainingNanos > 0) {
                    try {
                        stamp = r.getChunkLock().tryWriteLock(remainingNanos, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (stamp == 0L) {
                    LOGGER.warn("Batch cascade guard: timed out locking region {} for a deferred batch of {} "
                            + "message(s) near {} — whole batch re-queued for a later pass",
                            r.getId(), batch.size(), combinedPositions);
                    for (RegionMessage<?> msg : batch) destination.nestworldRequeueMessage(msg);
                    BatchApplyStats.recordBatchTimeout(batch.size());
                    return;
                }
                locked.add(r);
                stamps.add(stamp);
            }
            for (RegionMessage<?> msg : batch) {
                try {
                    perMessageApply.accept(msg);
                    MailboxAudit.recordApplied(msg.auditId(), destination, msg.messageType());
                } catch (Throwable t) {
                    LOGGER.warn("Deferred batch message apply failed: {}", t.toString());
                }
            }
            BatchApplyStats.recordBatchApplied();
        } finally {
            for (int i = locked.size() - 1; i >= 0; i--) {
                locked.get(i).getChunkLock().unlockWrite(stamps.get(i));
            }
        }
    }

    /**
     * Batch-apply Phase 1: forms and applies successive batches (see {@link
     * WorldRegion#nestworldDrainMailboxBatch}/{@link #applyBatchWithCascadeGuard}) of one
     * message type for one destination region until either the mailbox has no more
     * messages of that type or {@code deadlineNanos} passes — the batch-granularity
     * equivalent of the old {@code nestworldDrainMailboxBudgeted} loop.
     */
    private void nestworldDrainAndApplyBatched(WorldRegion region, RegionMessage.Type type, long deadlineNanos) {
        while (System.nanoTime() < deadlineNanos) {
            List<RegionMessage<?>> batch = region.nestworldDrainMailboxBatch(type, NestworldTuning.BATCH_APPLY_MAX_SIZE);
            if (batch.isEmpty()) return;

            List<BlockPos> combinedPositions = new ArrayList<>(batch.size());
            java.util.function.Consumer<RegionMessage<?>> applier;
            if (type == RegionMessage.Type.EXPLOSION_APPLY) {
                for (RegionMessage<?> msg : batch) {
                    combinedPositions.addAll(((net.minecraft.world.level.Explosion.NestworldExplosionBatch) msg.payload()).positions());
                }
                applier = msg -> net.minecraft.world.level.Explosion.nestworldApplyBatch(
                        (net.minecraft.world.level.Explosion.NestworldExplosionBatch) msg.payload());
            } else {
                for (RegionMessage<?> msg : batch) {
                    combinedPositions.add(((RegionMessage.BlockWrite) msg.payload()).pos());
                }
                applier = msg -> {
                    RegionMessage.BlockWrite write = (RegionMessage.BlockWrite) msg.payload();
                    level.setBlock(write.pos(), write.newState(), write.flags(), write.recursionLeft());
                };
            }

            BatchApplyStats.recordPositionDuplicates(combinedPositions);
            applyBatchWithCascadeGuard(region, batch, combinedPositions, deadlineNanos, applier);

            if (batch.size() < NestworldTuning.BATCH_APPLY_MAX_SIZE) return; // mailbox had no more of this type
        }
    }

    /** NestWorld: Stage 3 generic block-write guard (docs/LOCAL_TICK_STAGE4.md) — called from
     *  {@code Level.setBlock()}'s NestWorld guard when a region thread targets a position
     *  outside its own bounds, within THIS dimension (source and destination are always the
     *  same dimension for this call — a region thread never targets a foreign dimension's
     *  blocks directly, only via the portal machinery Stage 0.5 already guards separately). */
    boolean deferForeignBlockWrite(WorldRegion source, WorldRegion destination,
            BlockPos pos, net.minecraft.world.level.block.state.BlockState newState,
            int flags, int recursionLeft) {
        boolean nestworldWouldChange = !level.getBlockState(pos).equals(newState);
        source.nestworldSendOrQueue(destination, RegionMessage.blockWrite(source, destination,
                level.getServer().getTickCount(),
                new RegionMessage.BlockWrite(pos.immutable(), newState, flags, recursionLeft)));
        return nestworldWouldChange;
    }

    // -----------------------------------------------------------------------
    // Per-tick entry point
    // -----------------------------------------------------------------------

    // TICKPHASE-SPLIT-001 (2026-11-30): "entityXfer" used to time t2..t3, which also contained the MAIN player tick,
    // pinned entities on MAIN and predictive generation. It now covers checkAndReassign only; the other three are
    // separate phases APPENDED after the original six (indices 0-5 and their names unchanged for parsers).
    private static final String[] NESTWORLD_PHASE_NAMES =
            {"vanilla(+3-pool-phases)", "signals", "entityXfer", "regionPool(entity)", "ghostZones+tracker", "splitMerge",
             "playerTick", "pinnedEntities", "predictiveGen"};
    private static final int NESTWORLD_PHASE_COUNT = 9;

    private void nestworldLogSpike(long tickWallNanos, long t0, long t1, long t2, long t2x, long t2p, long t2q, long t3,
            long t4, long t5, long t6) {
        long[] phaseNs = {t1 - t0, t2 - t1, t2x - t2, t4 - t3, t5 - t4, t6 - t5, t2p - t2x, t2q - t2p, t3 - t2q};
        int dominant = 0;
        for (int i = 1; i < phaseNs.length; i++) if (phaseNs[i] > phaseNs[dominant]) dominant = i;
        double tickWallMs = tickWallNanos / 1e6;
        double dominantMs = phaseNs[dominant] / 1e6;
        double dominantPct = tickWallMs > 0 ? dominantMs / tickWallMs * 100.0 : 0.0;
        String stamp = java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"));
        String line = String.format("[%s] %s  tick_wall=%.1fms  dominant=%s(%.1fms,%.0f%%)  regions=%d",
                key.location(), stamp, tickWallMs, NESTWORLD_PHASE_NAMES[dominant], dominantMs, dominantPct,
                grid.getAllRegions().size());
        // MINING-STALL-001: ServerLevel records these sub-phases for the OVERWORLD only (see its patch); printing
        // them on another dimension's spike attributed the overworld's last tick to that dimension.
        if (dominant == 0 && key == net.minecraft.world.level.Level.OVERWORLD) {
            long[] sub = ServerLevel.nestworldLastSubphaseNanos;
            line += String.format("  [preChunkSource=%.1fms chunkSource=%.1fms blockEvents=%.1fms entitiesAndBE=%.1fms entityMgmt=%.1fms]",
                    sub[0] / 1e6, sub[1] / 1e6, sub[2] / 1e6, sub[3] / 1e6, sub[4] / 1e6);
        }
        // TICKPHASE-SPLIT-001: full per-phase breakdown, appended (existing prefix unchanged for grep/cut parsers).
        line += String.format("  phases[vanilla=%.1f signals=%.1f entityXfer=%.1f playerTick=%.1f pinnedEntities=%.1f"
                        + " predictiveGen=%.1f regionPool=%.1f ghostZones=%.1f splitMerge=%.1f]",
                phaseNs[0] / 1e6, phaseNs[1] / 1e6, phaseNs[2] / 1e6, phaseNs[6] / 1e6, phaseNs[7] / 1e6,
                phaseNs[8] / 1e6, phaseNs[3] / 1e6, phaseNs[4] / 1e6, phaseNs[5] / 1e6);
        net.nestworld.inspect.InspectorSpikes.record(key.location().toString(), tickWallMs, NESTWORLD_PHASE_NAMES, phaseNanos, dominant);   // INSPECTOR-001
        LOGGER.warn("NestWorld tick spike: {}", line);
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("spark-spikes.txt"),
                    line + System.lineSeparator(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Throwable t) {
            LOGGER.warn("spike log: failed to write spark-spikes.txt", t);
        }
    }

    /** Cumulative-since-boot average of the same 6-phase sum {@link #tickPhaseReport()}
     *  breaks down -- i.e. how much of a tick THIS dimension's own main-thread call
     *  (vanilla+signals+entityXfer+regionPool+ghostZones+splitMerge) costs, as opposed to
     *  region-thread work that runs in parallel off the main thread. {@code 0.0} before the
     *  first tick is recorded. Presentation callers (e.g. {@code /nestworld status}) should
     *  label this "avg since boot", not "current" -- there's no rolling window for it, same
     *  cumulative-only data {@link #tickPhaseReport()} already exposed. */
    public double getAvgTickWallMs() {
        if (timedTicksCumulative == 0) return 0.0;
        double totalMs = 0;
        for (long v : phaseNanosCumulative) totalMs += v / 1e6;
        return totalMs / timedTicksCumulative;
    }

    /** One tick phase's cumulative-since-boot average + share of the total, already
     *  reduced to display-ready numbers -- structured equivalent of one line of {@link
     *  #tickPhaseReport()}'s output. */
    public record TickPhaseEntry(String name, double avgMs, double pct) {}

    /** How many ticks {@link #tickPhaseReport()}/{@link #tickPhaseEntries()} have been
     *  averaged over since boot -- 0 before the first tick is recorded. */
    public long getTimedTicksCumulative() {
        return timedTicksCumulative;
    }

    /** INSPECTOR-001: copy of the cumulative per-phase nanoseconds (racy read of MAIN-written longs: the inspector
     *  collector diffs two copies one second apart; a torn pair only skews one second of one phase). Names:
     *  {@link #phaseNames()}. */
    public long[] inspectorPhaseNanosCumulative() {
        return phaseNanosCumulative.clone();
    }

    /** INSPECTOR-001: tick phase names, index-aligned with {@link #inspectorPhaseNanosCumulative()}. */
    public static String[] phaseNames() {
        return NESTWORLD_PHASE_NAMES.clone();
    }

    /** Structured equivalent of {@link #tickPhaseReport()} for /nestworld tickphases --
     *  same underlying counters, same computation, just returned as data. Empty before
     *  the first tick is recorded. */
    public java.util.List<TickPhaseEntry> tickPhaseEntries() {
        if (timedTicksCumulative == 0) return java.util.List.of();
        double totalMs = 0;
        for (long v : phaseNanosCumulative) totalMs += v / 1e6;
        java.util.List<TickPhaseEntry> out = new java.util.ArrayList<>();
        for (int i = 0; i < NESTWORLD_PHASE_COUNT; i++) {
            double avgMs = phaseNanosCumulative[i] / 1e6 / timedTicksCumulative;
            double pct = totalMs > 0 ? (phaseNanosCumulative[i] / 1e6) / totalMs * 100.0 : 0.0;
            out.add(new TickPhaseEntry(NESTWORLD_PHASE_NAMES[i], avgMs, pct));
        }
        return out;
    }

    /** Cumulative-since-boot breakdown of the 6 sequential tick phases for THIS dimension —
     *  the metric Stage 1's own acceptance bar needs ("Overworld's timing stays flat while a
     *  second dimension is under load" is only checkable with a per-dimension breakdown). */
    public String tickPhaseReport() {
        if (timedTicksCumulative == 0) return "NW tick phases [" + key.location() + "]: no ticks recorded yet";
        double n = timedTicksCumulative;
        double totalMs = 0;
        for (long v : phaseNanosCumulative) totalMs += v / 1e6;
        StringBuilder sb = new StringBuilder(String.format(
                "NW tick phases [%s] (cumulative since boot, %,d ticks, avg tick_wall=%.3fms):%n",
                key.location(), timedTicksCumulative, totalMs / n));
        for (int i = 0; i < NESTWORLD_PHASE_COUNT; i++) {
            double avgMs = phaseNanosCumulative[i] / 1e6 / n;
            double pct = totalMs > 0 ? (phaseNanosCumulative[i] / 1e6) / totalMs * 100.0 : 0.0;
            sb.append(String.format("  %-24s avg=%.4fms (%.1f%%)%n", NESTWORLD_PHASE_NAMES[i], avgMs, pct));
        }
        return sb.toString();
    }

    public String pollTaskReport() {
        return "[" + key.location() + "] " + net.nestworld.region.PollTaskAttribution.snapshot()
                + "\n" + correlation.snapshot()
                + "\n" + net.nestworld.region.DistanceManagerAttribution.snapshot();
    }

    /**
     * Replaces the vanilla {@code serverlevel.tick(hasTime)} call inside
     * {@code MinecraftServer.tickChildren()} for THIS dimension. {@code pins} is the shared
     * cross-dimension pin table (passed in each tick — not owned here). Same 7-phase structure
     * as the pre-Stage-1 {@code NestworldRegionSystem.tickAllRegions()} this replaces.
     */
    void tick(NestworldPins pins, BooleanSupplier hasTime) {
        // CORE-MAILBOX-MERGE-001: re-resolve messages orphaned by a retirement since the last
        // pass (split/merge at the end of the previous tick, or any off-tick split) BEFORE any
        // consumer phase of this tick, so a redelivered message is drained this same tick.
        MailboxRetargeting.redeliver(this);
        drainMainBlockEntityTasks();
        runAutosplitTest();
        runRandomTickTest();
        pool.nestworldResetTickAccumulators();
        long nestworldTickWallStart = System.nanoTime();
        long t0 = System.nanoTime();
        // Publish the loaded-FULL chunk snapshot for region threads to read
        // lock-free this tick (avoids missing already-loaded chunks off-main and
        // the getChunk park/unpark herd that dominated the main thread under load).
        level.getChunkSource().nestworldRefreshLoadedChunks();
        // 1. Vanilla global tick (time, weather, chunk I/O) — entity tick skipped by
        // patch; due scheduled block/fluid ticks are parallelized from within it
        // via runScheduledTicksPhase (ServerLevel patch calls back into us).
        level.tick(hasTime);
        long t1 = System.nanoTime();

        // 1b. Region-Owned Chunk Scheduler, Phase 2 -- SHADOW MODE ONLY (docs/
        // REGION_CHUNK_SCHEDULER_SPEC.md). No-op unless CHUNK_SCHEDULER_SHADOW_MODE is on.
        net.nestworld.chunk.ChunkSchedulerShadow.drainObservationsAndEnqueue(this);
        net.nestworld.chunk.ChunkSchedulerShadow.drainForStats(this);

        // 2. Apply boundary redstone signals + wire updates whose network left
        // their region last tick (deferred by NestworldRedstone)
        signalQueue.flush();
        RegionMessage<BlockPos> wireMsg;
        while ((wireMsg = deferredWireUpdates.poll()) != null) {
            try {
                level.nestworldWireHandler.onWireUpdated(wireMsg.payload());
            } catch (Throwable t) {
                LOGGER.warn("Deferred wire update at {} failed: {}", wireMsg.payload(), t.toString());
            }
        }
        long t2 = System.nanoTime();

        // 3. Reassign entities that moved between regions
        entityTransfer.checkAndReassign();
        long t2x = System.nanoTime();   // TICKPHASE-SPLIT-001: end of entityXfer proper

        // 3b. Tick players on the main thread — their state is shared with the
        // network thread, so region-thread ticking races on position and causes
        // rubber-banding. Passengers are ticked by their vehicle's region.
        //
        // Phase 11 #31.3 (docs/PHASE11_PLAYER_REGION_EXECUTION_SPEC.md) — this IS the execution
        // choke point the whole #31 project exists to move. Minimal routing experiment, per
        // explicit user instruction: do NOT rewrite Player.tick() or the scheduler -- reuse the
        // EXISTING pool.runWorkRound() mechanism (already used for random ticks/block-entity
        // ticking) to route the SAME level.tickNonPassenger(player) call onto a player's
        // position-resolved owner region's own thread, for an explicit per-player opt-in set
        // only (PlayerTickExperiment — empty by default, grown incrementally Stage A->D). Every
        // player NOT in the opt-in set (i.e. everyone, until an operator explicitly adds one)
        // keeps ticking exactly as before, unconditionally.
        Map<WorldRegion, List<Runnable>> playerTickBuckets = null;
        for (ServerPlayer player : List.copyOf(level.players())) {
            if (player.isRemoved()) continue;
            if (player.isPassenger()) {
                // MENU-PIN-AFFINITY-001: a passenger is ticked by its vehicle, usually on the vehicle owner's region
                // thread; a menu pinned to MAIN is ticked HERE instead (once per server tick, before the region
                // round) and skipped at the call site in the passenger's tick. No-op for unpinned menus / flag off.
                try {
                    NestworldPlayerMenuDeferral.preRunPassengerOnMain(level, player);
                } catch (Throwable t) {
                    LOGGER.warn("[MENU-PIN-AFFINITY] menu tick of passenger {} on main failed: {}",
                            player.getGameProfile().getName(), t.toString());
                    pins.noteCallbackError(t);
                }
                continue;
            }
            if (NestworldTuning.PLAYER_TICK_REGION_EXECUTION && PlayerTickExperiment.isEnabled(player.getUUID())) {
                int cx = player.getBlockX() >> 4;
                int cz = player.getBlockZ() >> 4;
                WorldRegion owner = grid.getRegionForChunk(cx, cz);
                if (owner != null) {
                    // PLAYER-TICK-MENU-SPLIT-001: the player's menu (broadcastChanges + stillValid/close) is ticked
                    // HERE on MAIN, at the point of the player's tick where vanilla runs it (start of
                    // ServerPlayer.tick); the routed tick below skips it (no-op with -Dnestworld.playerTickMenuOnMain=false).
                    try {
                        NestworldPlayerMenuDeferral.preRunOnMain(player);
                    } catch (Throwable t) {
                        LOGGER.warn("[PLAYER-TICK-MENU-SPLIT] menu tick of {} on main failed: {}",
                                player.getGameProfile().getName(), t.toString());
                        pins.noteCallbackError(t);
                    }
                    if (playerTickBuckets == null) playerTickBuckets = new IdentityHashMap<>();
                    playerTickBuckets.computeIfAbsent(owner, r -> new ArrayList<>()).add(() -> {
                        NestworldPlayerMenuDeferral.enterRouted(player);
                        try {
                            level.tickNonPassenger(player);
                        } catch (Throwable t) {
                            if (PLAYER_TICK_ERROR_STACKS.getAndIncrement() < 10) {
                                LOGGER.warn("[#31.3 experiment] Player {} region-thread tick error (full stack)",
                                        player.getGameProfile().getName(), t);
                            } else {
                                LOGGER.warn("[#31.3 experiment] Player {} region-thread tick error: {}: {}",
                                        player.getGameProfile().getName(),
                                        t.getClass().getSimpleName(), t.getMessage());
                            }
                            pins.noteCallbackError(t);
                        } finally {
                            NestworldPlayerMenuDeferral.exitRouted();
                        }
                    });
                    continue;
                }
                // owner resolution failed (unmanaged/edge case) -- fall through to main, same
                // "safe direct fallback" precedent as every other Phase 9/10/11 dispatcher.
            }
            try {
                level.tickNonPassenger(player);
            } catch (Throwable t) {
                if (PLAYER_TICK_ERROR_STACKS.getAndIncrement() < 10) {
                    LOGGER.warn("Player {} tick error (full stack)", player.getGameProfile().getName(), t);
                } else {
                    LOGGER.warn("Player {} tick error: {}: {}", player.getGameProfile().getName(),
                            t.getClass().getSimpleName(), t.getMessage());
                }
                pins.noteCallbackError(t);
            }
        }
        if (playerTickBuckets != null) {
            pool.runWorkRound(playerTickBuckets, RegionPhase.PLAYER_TICK_EXPERIMENT);
        }
        // PLAYER-TICK-MENU-SPLIT-001: other broadcastChanges() calls reached inside a routed player tick (queued
        // there) run here on MAIN, right after the round. Empty-queue no-op for everyone else.
        NestworldPlayerMenuDeferral.drainOnMain();
        long t2p = System.nanoTime();   // TICKPHASE-SPLIT-001: end of playerTick
        // 3c. Tick pinned entity types on the main thread (mod-compat escape hatch).
        if (!pins.isEmpty()) tickPinnedEntitiesOnMain(pins);
        long t2q = System.nanoTime();   // TICKPHASE-SPLIT-001: end of pinnedEntities

        // 3d. Predictive frontier: request generation of chunks ahead of moving players.
        predictiveGen.tick(level);
        long t3 = System.nanoTime();

        // 4. Parallel tick — blocks until all region threads finish
        pool.tickAllRegions();
        long t4 = System.nanoTime();

        // 4b/4c. Apply cross-region explosion/block-write batches deferred THIS tick.
        // Batch-apply Phase 1 (docs/BATCH_APPLY_COALESCING_DESIGN.md): groups each
        // region/type's queued messages under one combined cascade-guard lock instead of
        // one lock cycle per message — see nestworldDrainAndApplyBatched.
        long nestworldMailboxDeadline = System.nanoTime() + NestworldTuning.MAILBOX_DRAIN_BUDGET_NANOS;
        for (WorldRegion region : grid.getAllRegions()) {
            nestworldDrainAndApplyBatched(region, RegionMessage.Type.EXPLOSION_APPLY, nestworldMailboxDeadline);
            nestworldDrainAndApplyBatched(region, RegionMessage.Type.BLOCK_WRITE, nestworldMailboxDeadline);
        }

        // 5. Refresh ghost zones (runs while region threads are paused at barrier)
        boundaryManager.syncGhostZones();
        // 5b. Register/unregister entities that region threads spawned or removed this tick.
        drainDeferredRemovals();
        drainDeferredTrackingAdds();
        drainDeferredSpawns();
        NestworldRegionSystem.get().drainDeferredDimensionChanges();
        NestworldRegionSystem.get().drainDeferredGatewayTeleports();
        // 5c. Vanilla visibility/broadcast tracker (ChunkMap.tick()), deferred strictly after
        // region threads finish their tick — see the pre-Stage-1 method's javadoc for why.
        level.getChunkSource().chunkMap.tick();
        long t5 = System.nanoTime();

        // 6. Adaptive split / merge
        splitManager.onTick();
        if (splitGuardTelemetry != null) splitGuardTelemetry.tick();
        // 6b. CORE-MAILBOX-MERGE-001: messages orphaned by THIS tick's retirements are
        // re-addressed to their successor owners immediately (drained next tick).
        MailboxRetargeting.redeliver(this);
        // 6c. BE execution-domain tasks re-routed to main by this tick's retirements.
        drainMainBlockEntityTasks();
        long t6 = System.nanoTime();

        // 7. Optional border visualisation for players
        renderBorderParticles();

        phaseNanos[0] += t1 - t0;
        phaseNanos[1] += t2 - t1;
        phaseNanos[2] += t2x - t2;
        phaseNanos[3] += t4 - t3;
        phaseNanos[4] += t5 - t4;
        phaseNanos[5] += t6 - t5;
        phaseNanos[6] += t2p - t2x;
        phaseNanos[7] += t2q - t2p;
        phaseNanos[8] += t3 - t2q;
        phaseNanosCumulative[0] += t1 - t0;
        phaseNanosCumulative[1] += t2 - t1;
        phaseNanosCumulative[2] += t2x - t2;
        phaseNanosCumulative[3] += t4 - t3;
        phaseNanosCumulative[4] += t5 - t4;
        phaseNanosCumulative[5] += t6 - t5;
        phaseNanosCumulative[6] += t2p - t2x;
        phaseNanosCumulative[7] += t2q - t2p;
        phaseNanosCumulative[8] += t3 - t2q;
        timedTicksCumulative++;

        // 2026-09-03 live redstone-desync investigation: every-tick (not averaged) block-state
        // + timing sample, for a user-configured watch list. Diagnostic-only, no-op unless
        // explicitly started via /nestworld blockwatch. mainMs = this tick's full t0..t6 wall
        // time for this dimension; regionMs = just the regionPool dispatch phase (t3..t4),
        // matching the existing "Tick phases avg ms" breakdown's own phase boundaries.
        if (net.nestworld.region.BlockTickWatcher.isEnabled()) {
            net.nestworld.region.BlockTickWatcher.sample(level, (t6 - t0) / 1e6, (t4 - t3) / 1e6);
        }
        if (++timedTicks >= TIMING_LOG_INTERVAL) {
            if (TIMING_LOG) {
                DiagReporter.log(LOGGER, org.apache.logging.log4j.Level.INFO,   // CORE-LOG-HOTPATH-001: off the Server thread
                        "[{}] Tick phases avg ms over {} ticks: vanilla={} signals={} entityXfer={} regionPool={} ghostZones={} splitMerge={}"
                                + " playerTick={} pinnedEntities={} predictiveGen={}",
                        key.location(), timedTicks,
                        String.format("%.2f", phaseNanos[0] / 1e6 / timedTicks),
                        String.format("%.2f", phaseNanos[1] / 1e6 / timedTicks),
                        String.format("%.2f", phaseNanos[2] / 1e6 / timedTicks),
                        String.format("%.2f", phaseNanos[3] / 1e6 / timedTicks),
                        String.format("%.2f", phaseNanos[4] / 1e6 / timedTicks),
                        String.format("%.2f", phaseNanos[5] / 1e6 / timedTicks),
                        String.format("%.2f", phaseNanos[6] / 1e6 / timedTicks),
                        String.format("%.2f", phaseNanos[7] / 1e6 / timedTicks),
                        String.format("%.2f", phaseNanos[8] / 1e6 / timedTicks));
            }
            java.util.Arrays.fill(phaseNanos, 0L);
            timedTicks = 0;
        }

        if (++layoutSaveTickCounter >= LAYOUT_SAVE_INTERVAL_TICKS) {
            layoutSaveTickCounter = 0;
            int layout = grid.getLayoutVersion();
            if (layout != lastSavedLayoutVersion) saveLayout();
        }

        long nestworldTickWallNanos = System.nanoTime() - nestworldTickWallStart;
        long[] nestworldTickAcc = pool.nestworldDrainTickAccumulators();
        long nestworldDispatchTotal = nestworldTickAcc[0];
        long nestworldWaitTotal = nestworldTickAcc[1];
        long nestworldPollTotal = nestworldTickAcc[2];
        long nestworldRegionMaxTotal = nestworldTickAcc[3];
        long nestworldLatchWaitOnly = nestworldWaitTotal - nestworldPollTotal;
        long nestworldOutsidePollTask = nestworldTickWallNanos - nestworldDispatchTotal - nestworldWaitTotal;
        correlation.record(nestworldTickWallNanos, nestworldPollTotal, nestworldRegionMaxTotal,
                nestworldLatchWaitOnly, nestworldOutsidePollTask);

        if (NestworldTuning.SPIKE_LOG_THRESHOLD_NANOS > 0
                && nestworldTickWallNanos >= NestworldTuning.SPIKE_LOG_THRESHOLD_NANOS) {
            nestworldLogSpike(nestworldTickWallNanos, t0, t1, t2, t2x, t2p, t2q, t3, t4, t5, t6);
        }
    }

    /** Called once, at server shutdown: persist this dimension's layout and stop its threads. */
    void shutdown() {
        saveLayout();
        for (BlockEntityExecutionDomain.Task task; (task = mainBlockEntityTasks.poll()) != null; ) {
            BlockEntityExecutionDomain.terminal(task, BlockEntityExecutionDomain.Terminal.LEVEL_GONE);
        }
        for (RegionThread t : pool.getThreads()) {
            t.shutdown();
        }
    }
}
