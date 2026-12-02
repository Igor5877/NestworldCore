package net.nestworld.region;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.CountDownLatch;

/**
 * One dedicated thread per active WorldRegion.
 *
 * Tick protocol each game tick:
 *   Main thread calls requestTick(latch) on every RegionThread.
 *   Each RegionThread wakes, acquires the region write-lock, ticks its entities
 *   and block-entities, then counts down the per-tick latch.
 *   The main thread waits on the latch while servicing the chunk-source task
 *   queue (ServerChunkCache.pollTask) so that any synchronous chunk request a
 *   region thread makes (getChunk().join()) is completed by the main thread
 *   instead of deadlocking.
 *
 * On crash: emergency-saves owned chunks, marks itself stopped; the
 * RegionThreadPool detects the dead thread and spawns a replacement.
 */
public class RegionThread extends Thread {

    private static final Logger LOGGER = LogManager.getLogger("NestWorld/RegionThread");

    /** Entity tick errors that have logged a full stack (across all regions). */
    /** Test-only: region id whose thread crashes every tick (-Dnestworld.crashTestRegion). */
    private static final int CRASH_TEST_REGION =
            Integer.getInteger("nestworld.crashTestRegion", -1);

    private static final java.util.concurrent.atomic.AtomicInteger TICK_ERROR_STACKS =
            new java.util.concurrent.atomic.AtomicInteger(0);

    final WorldRegion region;
    private final ServerLevel level;

    /** Public accessor for vanilla-patched files outside this package (e.g. Explosion's
     *  Stage 3 cross-region write classification) — {@code region} itself stays
     *  package-private since most callers are within net.nestworld.region. */
    public WorldRegion getRegion() { return region; }

    private volatile boolean running = true;
    /** Latch for the tick currently being requested; null when idle. */
    private volatile CountDownLatch tickLatch = null;
    /** When set, the next round executes this instead of an entity tick. */
    private java.util.List<Runnable> pendingWork = null; // guarded by tickSignal
    private final Object tickSignal = new Object();
    /** Work-round nanos folded into the next entity round's TPS record. */
    private long workRoundNanos = 0;

    // Timing diagnostics, logged every 200 ticks
    private long entNanos = 0;
    private int timedTicks = 0;
    // NestWorld: 2026-08-30 -- made volatile + given a getter (matches lastDeferredCount's
    // existing pattern) so the entity-fairness RCON report can read it cross-thread.
    private volatile int lastTickedCount = 0;

    public int getLastTickedCount() { return lastTickedCount; }

    // -----------------------------------------------------------------------
    // Per-thread chunk cache — read by ServerChunkCache.nestworldGetLoadedChunk
    // (see ServerChunkCache.java.patch). Entity ticking performs thousands of
    // block reads per tick; without this cache every read pays a chunk-holder
    // map lookup + future unwrap. Direct-mapped, 16 slots, cleared each tick.
    // -----------------------------------------------------------------------
    private final long[] chunkCacheKeys = new long[16];
    private final net.minecraft.world.level.chunk.LevelChunk[] chunkCacheVals =
            new net.minecraft.world.level.chunk.LevelChunk[16];

    public net.minecraft.world.level.chunk.LevelChunk getCachedChunk(long key) {
        int idx = (int) (key ^ (key >>> 32)) & 15;
        return chunkCacheKeys[idx] == key ? chunkCacheVals[idx] : null;
    }

    public void cacheChunk(long key, net.minecraft.world.level.chunk.LevelChunk chunk) {
        int idx = (int) (key ^ (key >>> 32)) & 15;
        chunkCacheKeys[idx] = key;
        chunkCacheVals[idx] = chunk;
    }

    private void clearChunkCache() {
        java.util.Arrays.fill(chunkCacheKeys, Long.MIN_VALUE);
        java.util.Arrays.fill(chunkCacheVals, null);
    }

    /**
     * Per-thread void-air chunk returned for a region thread's getChunk(load=true)
     * miss, so it never synchronously loads + blocks on the main thread (that is
     * the park/unpark herd). One instance per region thread: EmptyLevelChunk
     * inherits LevelChunk's mutable arrays (heightmaps/sections), so a single
     * shared instance raced across threads (AIOOBE) — a per-thread one is only
     * touched by this thread. Block reads ignore the position, so a fixed dummy
     * ChunkPos is fine.
     */
    private net.minecraft.world.level.chunk.EmptyLevelChunk nestworldEmptyChunk;

    public net.minecraft.world.level.chunk.LevelChunk nestworldEmptyChunk() {
        net.minecraft.world.level.chunk.EmptyLevelChunk c = this.nestworldEmptyChunk;
        if (c == null) {
            net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome =
                    level.registryAccess()
                            .registryOrThrow(net.minecraft.core.registries.Registries.BIOME)
                            .getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
            c = new net.minecraft.world.level.chunk.EmptyLevelChunk(
                    level, new net.minecraft.world.level.ChunkPos(0, 0), biome);
            this.nestworldEmptyChunk = c;
        }
        return c;
    }

    /** Stage 1 (region-sharding for Nether/End plan): region IDs restart at 0 per-{@link
     *  WorldGrid}, so once a second dimension is managed, "region #0" can exist in more than
     *  one dimension at once — collide-able thread names would break the exact "grep the thread
     *  name in a crash dump" technique this project relies on (see the Stage 0.5 deadlock fix,
     *  found via {@code NestWorld-Region-0}'s stack trace in a Watchdog crash report). The
     *  Overworld's own name stays byte-for-byte unchanged (zero-behavior-change bar for a
     *  single-dimension setup, and any existing log-scraping/dashboard tooling keeps working) —
     *  only a second, non-overworld dimension gets a disambiguating suffix. */
    private static String nestworldThreadName(WorldRegion region) {
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim = region.getDimension();
        String base = "NestWorld-Region-" + region.getId();
        return dim == net.minecraft.world.level.Level.OVERWORLD
                ? base : base + "-" + dim.location().getPath();
    }

    public RegionThread(WorldRegion region, ServerLevel level) {
        super(nestworldThreadName(region));
        setDaemon(true);
        this.region = region;
        this.level = level;
        region.owningThread = this;
        clearChunkCache();
    }

    // -----------------------------------------------------------------------
    // Per-thread Alternate Current handler, bounded to this region's chunks.
    // Wire updates triggered from this thread (scheduled ticks, entities on
    // pressure plates) run here; networks reaching outside the region abort
    // and are deferred to the main thread (see NestworldRedstone).
    // -----------------------------------------------------------------------
    private alternate.current.wire.WireHandler acWireHandler;

    /**
     * Re-entrancy depth of NestworldRedstone wire calls on this thread. A
     * NetworkOutOfBounds abort may only reset the handler at depth 1 —
     * resetting mid-update from a nested neighborChanged would corrupt the
     * outer update's queues (observed as NPEs in entity ticks).
     */
    int wireCallDepth = 0;

    /**
     * Per-thread neighbor-update collector. Level's CollectingNeighborUpdater
     * is a single shared ArrayDeque+counter with zero thread safety; region
     * threads mutating blocks (scheduled/random ticks, AC) raced the main
     * thread on it, corrupting the stack so that ALL world neighbor updates
     * were silently swallowed (plants stopped popping off, water stopped
     * flowing, levers went dead). Vanilla default chain limit (1,000,000).
     */
    private net.minecraft.world.level.redstone.CollectingNeighborUpdater neighborUpdater;

    public net.minecraft.world.level.redstone.NeighborUpdater neighborUpdater(net.minecraft.world.level.Level lvl) {
        if (neighborUpdater == null) {
            neighborUpdater = new net.minecraft.world.level.redstone.CollectingNeighborUpdater(lvl, 1_000_000);
        }
        return neighborUpdater;
    }

    public alternate.current.wire.WireHandler acWireHandler() {
        if (acWireHandler == null) {
            acWireHandler = new alternate.current.wire.WireHandler(
                    level, level.nestworldWireHandler.getConfig());
            acWireHandler.setBounds(
                    region.getMinChunkX() << 4, region.getMinChunkZ() << 4,
                    ((region.getMaxChunkX() + 1) << 4) - 1, ((region.getMaxChunkZ() + 1) << 4) - 1);
        }
        return acWireHandler;
    }

    // -----------------------------------------------------------------------
    // Pool-facing control API
    // -----------------------------------------------------------------------

    /**
     * Signals this thread to execute one tick. Non-blocking.
     * The thread counts the latch down when its tick completes (or crashes).
     */
    public void requestTick(CountDownLatch latch) {
        synchronized (tickSignal) {
            // NestWorld: full-core-audit finding (2026-08-27) -- see the `busy` field's
            // comment. If this thread is still executing a PRIOR round (e.g. stuck in a slow/
            // hung mod tick past the pool's own await timeout), do NOT overwrite tickLatch --
            // that would silently lose whatever dispatch is already sitting there unconsumed
            // and, more importantly, this thread might still be actively mutating shared state
            // from the old round even after the pool believes it's safe to proceed. Count the
            // caller's latch down immediately instead (matches how a timed-out awaitLatch()
            // already treats an unresponsive region -- proceed without it) so the main thread's
            // own wait doesn't hang on a dispatch we're refusing to accept.
            if (busy.get()) {
                LOGGER.warn("NestWorld: region {} still busy from a prior round -- skipping this "
                        + "tick dispatch instead of overwriting its pending latch (see project "
                        + "memory p2-regionthreadpool-barrier-audit.md)", region.getId());
                latch.countDown();
                return;
            }
            tickLatch = latch;
            tickSignal.notifyAll();
        }
    }

    /**
     * Signals this thread to run an arbitrary work list (e.g. this region's
     * bucket of due scheduled block ticks) under the region write lock instead
     * of an entity tick. Non-blocking; the latch is counted down when done.
     */
    public void requestWork(java.util.List<Runnable> work, CountDownLatch latch) {
        synchronized (tickSignal) {
            // NestWorld: see requestTick()'s comment -- same busy-check, same reasoning. The
            // skipped work batch (e.g. due scheduled block ticks) is not permanently lost: its
            // source re-evaluates "what's due" fresh next round, it just doesn't run THIS round.
            if (busy.get()) {
                LOGGER.warn("NestWorld: region {} still busy from a prior round -- skipping this "
                        + "work dispatch instead of overwriting its pending batch (see project "
                        + "memory p2-regionthreadpool-barrier-audit.md)", region.getId());
                latch.countDown();
                return;
            }
            pendingWork = work;
            tickLatch = latch;
            tickSignal.notifyAll();
        }
    }

    public void shutdown() {
        running = false;
        synchronized (tickSignal) { tickSignal.notifyAll(); }
    }

    public boolean isCrashed() { return !running && isAlive(); }

    // -----------------------------------------------------------------------
    // Main loop
    // -----------------------------------------------------------------------

    /** One dispatched unit of work: either an entity round ({@code work == null}) or a
     *  work round ({@code work != null}), plus the latch to count down when done. */
    private record DispatchedTick(CountDownLatch latch, java.util.List<Runnable> work) {}

    @Override
    public void run() {
        while (running) {
            MailboxLifecycleTestHooks.beforeLoopIteration(region);
            if (NestworldTuning.FREE_RUNNING_REGIONS_ENABLED && region.isFreeRunning()) {
                runFreeRunningTick();
                continue;
            }
            DispatchedTick dispatched = awaitDispatch();
            if (dispatched == null) {
                if (!running) break; // genuine shutdown
                continue; // woken by a free-running toggle instead — loop back and branch above
            }
            // NestWorld: full-core-audit finding (2026-08-27), re-confirming
            // p2-regionthreadpool-barrier-audit.md (2026-08-12, previously deferred): mark this
            // thread busy for the FULL duration of runOneTick(), not just while dispatched --
            // requestTick()/requestWork() below check this and refuse to silently overwrite
            // tickLatch/pendingWork while still true, instead of clobbering a dispatch this
            // thread hasn't consumed yet (the root cause NestworldTickOwnership's own javadoc
            // cites for the second confirmed LevelTicks production crash).
            busy.set(true);
            try {
                runOneTick(dispatched.latch(), dispatched.work());
            } finally {
                busy.set(false);
            }
        }
    }

    /** True for the full duration of a runOneTick() call — see requestTick()/requestWork(). */
    private final java.util.concurrent.atomic.AtomicBoolean busy = new java.util.concurrent.atomic.AtomicBoolean(false);

    /** Persists across calls — the next scheduled local-tick deadline, self-paced. */
    private long freeRunningNextTickNanos = 0;

    /**
     * Step 3 (docs/LOCAL_TICK_STAGE4.md, "Step 3 — Single Free-Running Region"): one
     * iteration of this region's OWN self-paced loop, called repeatedly from {@link #run()}
     * instead of {@link #awaitDispatch()} while {@code region.isFreeRunning()}. No shared
     * latch or signal object — this region's pacing is entirely its own from here on.
     *
     * <p>Order matters: (1) the save rendezvous check MUST run first and ONLY here,
     * between local ticks — never mid-tick — since this is the one point guaranteed to
     * be a consistent, safe-to-serialize state (Gemini's review flagged this as the
     * critical detail to get right). (2) drain any main-thread-dispatched work batch
     * (design point 2) — queue-based, non-blocking, "drop if backlogged" same as
     * {@code RegionThreadPool.runWorkRoundDropIfBacklogged} elsewhere. (3) the self-paced
     * entity round itself, run only once {@code freeRunningNextTickNanos} has elapsed;
     * catches up without rubber-banding if behind, same philosophy vanilla's own tick
     * loop already uses; parks a short, bounded interval otherwise so this thread stays
     * responsive to shutdown/toggle-off/incoming work rather than sleeping long stretches.
     */
    private void runFreeRunningTick() {
        // Fix for "#3" (2026-09-03, persistence-contract gap -- see project memory): a lossless
        // scheduled tick already removed from vanilla's own LevelChunkTicks (the moment vanilla
        // decides it's due -- see LevelTicks.drainContainers()/LevelChunkTicks.poll()) sits ONLY
        // in region.scheduledTicks (and, once drained here, possibly this thread's own
        // runWorkBudgeted()-carried remainder) until this method gets around to it. The OLD
        // ordering here called nestworldCheckSaveRendezvous() FIRST, which -- once a pause was
        // pending -- blocked immediately, honoring the pause with that backlog still sitting
        // undrained; the save proceeds having never seen it, and nothing else in this codebase
        // ever persists that queue's contents. Fix: run scheduledTicks/carriedWork to true
        // completion FIRST, unbudgeted (bypassing runWorkBudgeted's normal per-tick pacing --
        // deliberate here: no new work can arrive in either while a rendezvous is pending, since
        // the ONLY producer for both is frozen -- WorldRegion#nestworldPostScheduledTicks only
        // ever runs from the main thread's runWorkRound, which cannot execute while that same
        // main thread is blocked awaiting this pause; see nestworldPauseFreeRunningRegionsForSave
        // -- so the total backlog is a fixed, finite quantity at the moment a pause is first
        // observed, and this loop is guaranteed to terminate), ONLY THEN check/honor the pause.
        if (region.nestworldSaveRendezvousPending()) {
            // Exception safety (per the "#3" ТЗ's explicit requirement): run()'s outer loop has
            // no surrounding try/catch around this method at all -- an uncaught exception here
            // would not just skip nestworldCheckSaveRendezvous() this iteration (leaving the
            // main thread's save coordinator to fall back on its bounded timeout, "saving
            // anyway" with a residual backlog), it would kill this RegionThread outright, never
            // to drain or tick again. drainOneScheduledTickBatch()'s actual tick EXECUTION is
            // already exception-safe (runOneTick() has its own outer catch+finally, per Runnable
            // besides) -- this guards the surrounding bookkeeping (queue-size checks, the
            // diagnostic audit hooks) so a failure there can never cost the region its one path
            // back to honoring the pause.
            try {
                drainScheduledTicksToCompletion();
            } catch (Throwable t) {
                LOGGER.warn("[{}] drainScheduledTicksToCompletion() failed unexpectedly -- "
                        + "honoring the pending save rendezvous anyway: {}", getName(), t.toString());
            }
        }
        if (region.nestworldCheckSaveRendezvous()) {
            return;
        }

        // Diagnostic-only (2026-09-03, "PROMOTE transition" investigation -- see project
        // memory): before/after scheduled-tick-queue depths bracketing exactly the portion of
        // this iteration relevant to that question (not the entity round or park/pacing logic
        // below, which don't touch these queues). Gated FIRST behind PromoteDiagnosticWindow
        // (per the project owner's explicit requirement: this must not run on every region
        // tick globally, only in a short window around an actual promotion) -- one volatile
        // read outside that window, no snapshot work, no field writes, nothing logged.
        boolean nestworldTickDiag = net.nestworld.region.jfr.PromoteDiagnosticWindow.isOpen();
        int nestworldSchedBefore = 0, nestworldCarriedBefore = 0;
        Thread nestworldTickThread = null;
        if (nestworldTickDiag) {
            nestworldTickThread = Thread.currentThread();
            nestworldSchedBefore = region.scheduledTicks.size();
            nestworldCarriedBefore = getLastWorkDeferred();
        }

        java.util.List<Runnable> work = region.nestworldPollFreeRunningWork();
        if (work != null) {
            RegionTimeCompatibility.noteWorkBatch(region, work.size(), level.getGameTime());
            runOneTick(null, work);
        }

        // Phase 2.1 (docs/SCHEDULED_TICK_COMPATIBILITY_CONTRACT.md): lossless BLOCK/FLUID
        // scheduled-tick queue, separate from the mailbox above -- drained fully every local
        // tick (never partially, never skipped): everything in it already passed vanilla's own
        // triggerTick <= gameTime check before being routed here, so there is no backlog that's
        // "not due yet" to leave behind.
        drainOneScheduledTickBatch();

        if (nestworldTickDiag) {
            int nestworldSchedAfter = region.scheduledTicks.size();
            int nestworldCarriedAfter = getLastWorkDeferred();
            // JFR attempt kept in place (see NwjfrLog's class javadoc for why this currently
            // never actually commits in this environment) -- not the sole delivery path.
            net.nestworld.region.jfr.RegionTickEvent nestworldTickEvt = new net.nestworld.region.jfr.RegionTickEvent();
            if (nestworldTickEvt.shouldCommit()) {
                nestworldTickEvt.regionId = region.getId();
                nestworldTickEvt.executionMode = "FREE_RUNNING";
                nestworldTickEvt.threadName = nestworldTickThread.getName();
                nestworldTickEvt.threadId = nestworldTickThread.getId();
                nestworldTickEvt.scheduledTicksDepthBefore = nestworldSchedBefore;
                nestworldTickEvt.scheduledTicksDepthAfter = nestworldSchedAfter;
                nestworldTickEvt.carriedWorkDepthBefore = nestworldCarriedBefore;
                nestworldTickEvt.carriedWorkDepthAfter = nestworldCarriedAfter;
                nestworldTickEvt.commit();
            }
            net.nestworld.region.jfr.NwjfrLog.regionTick(region.getId(), "FREE_RUNNING",
                    nestworldSchedBefore, nestworldSchedAfter, nestworldCarriedBefore, nestworldCarriedAfter,
                    nestworldTickThread.getName(), nestworldTickThread.getId());
        }

        long now = System.nanoTime();
        if (freeRunningNextTickNanos == 0) {
            freeRunningNextTickNanos = now;
        }
        if (now >= freeRunningNextTickNanos) {
            runOneTick(null, null);
            freeRunningNextTickNanos += NestworldTuning.FREE_RUNNING_TARGET_TICK_NANOS;
            // Don't rubber-band: if badly behind (e.g. this region was paused for a
            // save rendezvous, or genuinely overloaded), resync to now instead of
            // trying to burn through a backlog of missed deadlines back-to-back.
            long behindBy = now - freeRunningNextTickNanos;
            if (behindBy > NestworldTuning.FREE_RUNNING_TARGET_TICK_NANOS * 5) {
                freeRunningNextTickNanos = now;
            }
        } else {
            long parkNanos = Math.min(freeRunningNextTickNanos - now, 5_000_000L);
            if (parkNanos > 0) {
                java.util.concurrent.locks.LockSupport.parkNanos(parkNanos);
            }
        }
    }

    /** One normal, budgeted pass over {@link WorldRegion#scheduledTicks} -- extracted, ZERO
     *  behavior change, so {@link #drainScheduledTicksToCompletion()} (the "#3" save-safety
     *  fix) can reuse the exact same poll+audit+execute logic instead of duplicating it. */
    private void drainOneScheduledTickBatch() {
        java.util.List<Runnable> scheduledWork = region.nestworldPollScheduledTicks();
        if (scheduledWork.isEmpty()) return;
        // Diagnostic only (2026-09-03, "#2 both=true" investigation -- see project memory):
        // records whether >=2 of BlockTickWatcher's watched positions land in this SAME
        // batch, and their block state immediately before/after it runs. No effect on
        // scheduledWork's execution either way -- see RedstoneBatchAudit's class javadoc.
        RedstoneBatchAudit.PendingAudit nestworldBatchAudit = RedstoneBatchAudit.beforeBatch(level, scheduledWork);
        runOneTick(null, scheduledWork);
        RedstoneBatchAudit.afterBatch(level, nestworldBatchAudit);
    }

    /** Fix for "#3" (2026-09-03, persistence-contract gap -- see project memory): called ONLY
     *  from {@link #runFreeRunningTick()}, ONLY when a save rendezvous is pending, BEFORE that
     *  pause is actually honored. Unlike {@link #drainOneScheduledTickBatch()}'s normal single
     *  budgeted pass, this loops until {@link WorldRegion#scheduledTicks} AND this thread's own
     *  {@code runWorkBudgeted()}-carried remainder are BOTH genuinely empty -- a single pass
     *  isn't enough on its own: if the drained batch is large enough to exceed
     *  {@code REGION_ENTITY_BUDGET_NANOS} in one call, the leftover is deferred into this
     *  thread's private {@code carriedWork} field (a THIRD transient, unpersisted location,
     *  found auditing this exact fix) rather than executed -- which would otherwise still be
     *  sitting there, silently, the instant this region pauses for save. Safe to run
     *  unbudgeted/to-completion here specifically because no NEW work can be added to either
     *  location while a rendezvous is pending (see the caller's comment for why) -- the total
     *  is fixed and finite the moment this loop starts, so it is guaranteed to terminate. A
     *  generous iteration cap is kept anyway, purely as a non-hanging safety net consistent
     *  with this codebase's other bounded-wait conventions, not because unbounded growth is
     *  actually possible here. */
    private void drainScheduledTicksToCompletion() {
        int guard = 100_000;
        while (guard-- > 0) {
            boolean hadQueueWork = region.scheduledTicks.size() > 0;
            boolean hadCarriedWork = getLastWorkDeferred() > 0;
            if (!hadQueueWork && !hadCarriedWork) return;
            drainOneScheduledTickBatch();
            // drainOneScheduledTickBatch() is a no-op (doesn't call runOneTick at all) when
            // region.scheduledTicks is empty -- if only carriedWork remains, force one more
            // budgeted pass so runWorkBudgeted() picks it back up (it does so for ANY non-null
            // work list, including an empty one, whenever carriedWork is already set).
            if (!hadQueueWork && hadCarriedWork) {
                runOneTick(null, java.util.List.of());
            }
        }
        LOGGER.warn("[{}] drainScheduledTicksToCompletion() hit its iteration guard -- "
                + "region.scheduledTicks/carriedWork did not empty; save may proceed with a "
                + "residual backlog for this region", getName());
    }

    /**
     * Stage 5 tick-scheduler architecture, Part 5a (docs/LOCAL_TICK_STAGE4.md, "Stage 5
     * tick-scheduler architecture — DECIDED"): pure structural extraction, ZERO behavior
     * change from the original inline synchronized/wait block this replaced — separates
     * "how does this thread learn it's time to tick" from "what does one tick actually
     * do" ({@link #runOneTick}), so a later step (free-running regions) can replace ONLY
     * this method's body (self-paced timing instead of waiting for the pool's shared
     * signal) without touching the tick body at all. Blocks until the pool requests a
     * tick/work round, or shutdown is signalled. Returns null on shutdown — any latch
     * that was already pending at that point is still counted down first, exactly as
     * the original inline code did.
     *
     * <p>Step 3: also wakes (and returns null, WITHOUT it meaning shutdown) when this
     * region gets toggled free-running WHILE this thread is blocked here from a PRIOR
     * barrier-dispatched iteration — found live during Step 3's first test: without
     * this, the pool stops dispatching to a newly-free-running region entirely (by
     * design), so nothing would ever wake a thread already parked in the old
     * indefinite {@code wait()}, and it would sit stuck forever instead of transitioning
     * into {@link #runFreeRunningTick()}. {@link WorldRegion#nestworldSetFreeRunning}
     * calls {@link #nestworldWakeForFreeRunningToggle()} specifically to cover this.
     */
    private DispatchedTick awaitDispatch() {
        CountDownLatch latch;
        java.util.List<Runnable> work;
        // Block until the pool requests a tick or a work round, or this region is
        // toggled free-running (see above).
        synchronized (tickSignal) {
            while (running && tickLatch == null
                    && !(NestworldTuning.FREE_RUNNING_REGIONS_ENABLED && region.isFreeRunning())) {
                try { tickSignal.wait(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            latch = tickLatch;
            tickLatch = null;
            work = pendingWork;
            pendingWork = null;
        }
        if (!running) {
            if (latch != null) latch.countDown();
            return null;
        }
        if (latch == null) {
            // Woken by a free-running toggle with nothing actually dispatched (the
            // normal shutdown case was already handled above) — tell run() to loop
            // back and re-check, not that this was a shutdown.
            return null;
        }
        return new DispatchedTick(latch, work);
    }

    /** Wakes this thread if it's blocked in {@link #awaitDispatch()} — called when this
     *  region transitions INTO free-running mode, since the pool stops dispatching to
     *  it from that point on and nothing else would ever wake an already-waiting thread. */
    public void nestworldWakeForFreeRunningToggle() {
        synchronized (tickSignal) { tickSignal.notifyAll(); }
    }

    /**
     * Stage 5 tick-scheduler architecture, Part 5a: pure structural extraction of the
     * tick body — acquire the region's write lock, run either a work round or an entity
     * round, record timing/accounting, count down the latch. ZERO behavior change from
     * the original inline code this replaced.
     *
     * <p>Step 3: {@code latch} is nullable — a free-running region's self-paced local
     * tick has no shared latch (nobody is waiting on it), so the final countdown is
     * skipped when null. Every other caller (the barrier-dispatched path) still always
     * passes a real latch, unchanged.
     */
    // P0 RegionThreadPool redesign, Phase 1 (docs/P0_REGIONTHREADPOOL_REDESIGN_SPEC.md): wall-
    // clock duration of THIS region thread's most recent dispatched round (whichever phase --
    // entity or a work round), written in runOneTick()'s finally block BEFORE latch.countDown(),
    // so the main thread reading it after awaitLatch() returns is safe (CountDownLatch's own
    // happens-before guarantee covers this write). Lets RegionThreadPool distinguish "how long did
    // the slowest region actually take" from "how long did the main thread wait" (which also
    // includes dispatch overhead + opportunistic pollTask() work + OS scheduling latency).
    private volatile long nestworldLastDispatchNanos = 0;
    public long getLastDispatchNanos() { return nestworldLastDispatchNanos; }

    private void runOneTick(CountDownLatch latch, java.util.List<Runnable> work) {
        long tickStart = System.nanoTime();
        try {
            if (work == null) MailboxLifecycleTestHooks.beforeWorkerLock(region);
            long stamp = region.getChunkLock().writeLock();
            try {
                // CORE-MAILBOX-MERGE-001 (C3, old-worker exclusion): retirement publishes RETIRED
                // and drains this region's queues while holding this same write lock. A worker
                // that acquires the lock afterwards (e.g. a free-running worker that was blocked
                // in writeLock() above) must consume nothing and tick nothing: its mailbox was
                // handed off and its entities belong to the successor regions now. Work rounds
                // (work != null: scheduled ticks / runWorkRound batches) are NOT mailbox
                // transport and keep their existing behavior (out of scope, see fix-spec).
                if (work == null && region.nestworldIsRetired()) {
                    MailboxLifecycle.workerSkippedRetired.incrementAndGet();
                    return;
                }
                clearChunkCache(); // chunks may have unloaded since last tick
                // Test hook: force this region's thread to crash every tick,
                // exercising the pool's backoff + disable path.
                if (CRASH_TEST_REGION == region.getId()) {
                    throw new RuntimeException("nestworld crash-test injection (region "
                            + region.getId() + ")");
                }
                if (work != null) {
                    runWorkBudgeted(work);
                } else {
                    applyPendingEntityImpacts();
                    applyPendingEntityPushes();
                    applyPendingEntityMutations();
                    applyPendingPlayerInputs();
                    applyPendingPlayerAttacks();
                    RegionLoopProbe.tick(region.getId());
                    applyPendingPlayerBlockInteractions();
                    applyPendingPlayerUseItems();
                    applyPendingPlayerUseItemOnBlock();
                    applyPendingPlayerUseControl();
                    applyPendingPlayerEntityInteractions();
                    applyPendingBlockEntityDomainTasks();
                    region.nestworldFlushOutboundPending(NestworldTuning.MAILBOX_BACKPRESSURE_FLUSH_BUDGET);
                    long e0 = System.nanoTime();
                    tickEntities();
                    entNanos += System.nanoTime() - e0;
                    publishEntitySnapshot();
                    if (++timedTicks >= 200) {
                        // CORE-LOG-HOTPATH-001: written by DiagReporter, not here (this runs under the region's chunk
                        // write lock); an idle region (nothing owned, ticked or deferred) logs at DEBUG
                        boolean nestworldIdle = region.getOwnedEntityIds().isEmpty() && lastTickedCount == 0
                                && lastDeferredCount == 0 && lastWorkDeferred == 0;
                        DiagReporter.log(LOGGER, nestworldIdle ? org.apache.logging.log4j.Level.DEBUG : org.apache.logging.log4j.Level.INFO,
                                "[{}] avg ms over {} ticks: entities={} ({} owned, {} ticked{}) localTick={}",
                                getName(), timedTicks,
                                String.format("%.2f", entNanos / 1e6 / timedTicks),
                                region.getOwnedEntityIds().size(), lastTickedCount,
                                (lastDeferredCount > 0 ? ", " + lastDeferredCount + " deferred by budget" : "")
                                        + (lastWorkDeferred > 0 ? ", " + lastWorkDeferred + " work deferred" : ""),
                                region.getLocalTickCount());
                        entNanos = 0; timedTicks = 0;
                    }
                }
            } finally {
                region.getChunkLock().unlockWrite(stamp);
            }
        } catch (Throwable crash) {
            handleCrash(crash);
            // after crash, running == false; latch is still counted down below
        } finally {
            // Work rounds and the entity round are halves of the same game
            // tick — fold work time into the entity round's TPS record so
            // region cost (split heuristic) reflects the full tick.
            if (work != null) {
                workRoundNanos += System.nanoTime() - tickStart;
                // Entity-less regions are skipped by the entity round, so
                // record here or their cost would never update.
                if (region.getOwnedEntityIds().isEmpty()) {
                    region.recordTickDuration(workRoundNanos);
                    region.nestworldAdvanceLocalTick();
                    workRoundNanos = 0;
                }
            } else {
                region.recordTickDuration(System.nanoTime() - tickStart + workRoundNanos);
                region.nestworldAdvanceLocalTick();
                workRoundNanos = 0;
            }
            nestworldLastDispatchNanos = System.nanoTime() - tickStart;
            if (latch != null) latch.countDown();
        }
    }

    // -----------------------------------------------------------------------
    // Tick logic
    // -----------------------------------------------------------------------

    /**
     * Work runnables (scheduled block/fluid ticks) deferred by the budget.
     * Run before the next work round — or at the start of the next entity
     * round if no work round arrives — so a deferred tick is late by at most
     * one game tick and vanilla relative order within the region is kept.
     * Only touched by this thread.
     */
    private java.util.ArrayList<Runnable> carriedWork = null;
    /** Work runnables deferred in the last round; main thread reads for status. */
    private volatile int lastWorkDeferred = 0;

    public int getLastWorkDeferred() { return lastWorkDeferred; }

    /** Minimum entity-round slice even when work rounds ate the whole budget. */
    private static final long MIN_ENTITY_SLICE_NANOS = 10_000_000L;

    /**
     * Runs carried-over plus newly assigned work under the per-tick budget;
     * whatever does not fit is carried to the next tick. An unsplittable
     * scheduled-tick hotspot (giant redstone machine in one chunk) thus slows
     * down locally instead of dragging the lockstep tick, mirroring the
     * entity budget.
     */
    private void runWorkBudgeted(java.util.List<Runnable> newWork) {
        java.util.ArrayList<Runnable> all;
        if (carriedWork != null) {
            all = carriedWork;
            carriedWork = null;
            if (newWork != null) all.addAll(newWork);
        } else if (newWork != null) {
            all = new java.util.ArrayList<>(newWork);
        } else {
            return;
        }
        long deadline = System.nanoTime() + NestworldTuning.REGION_ENTITY_BUDGET_NANOS;
        int done = 0;
        for (; done < all.size(); done++) {
            Runnable r = all.get(done);
            // Diagnostic-only (2026-09-03, "PROMOTE transition" JFR ТЗ -- see project memory):
            // EXECUTE stage, immediately before this drained entry's real work runs. Reuses
            // ScheduledTickHandoffMetrics.Tagged's already-public pos/kind fields for
            // position/tickType -- no scheduler signature change, per the ТЗ's explicit
            // instruction not to add a correlation ID if doing so requires one. Gated FIRST
            // behind PromoteDiagnosticWindow -- per the project owner's explicit requirement,
            // a server with a large scheduled-tick volume must not pay this cost on every one
            // globally, only in the narrow window around an actual promotion.
            if (net.nestworld.region.jfr.PromoteDiagnosticWindow.isOpen()) {
                int nestworldQueueDepth = all.size() - done;
                Thread nestworldT = Thread.currentThread();
                String nestworldPosStr = null, nestworldTickTypeStr = null;
                if (r instanceof ScheduledTickHandoffMetrics.Tagged nestworldTagged) {
                    net.minecraft.core.BlockPos nestworldPos = net.minecraft.core.BlockPos.of(nestworldTagged.pos);
                    nestworldPosStr = nestworldPos.getX() + "," + nestworldPos.getY() + "," + nestworldPos.getZ();
                    nestworldTickTypeStr = nestworldTagged.kind == ScheduledTickHandoffMetrics.Tagged.BLOCK ? "BLOCK"
                            : nestworldTagged.kind == ScheduledTickHandoffMetrics.Tagged.FLUID ? "FLUID" : "OTHER";
                }
                // JFR attempt kept in place (see NwjfrLog's class javadoc) -- not the sole path.
                net.nestworld.region.jfr.ScheduledTickLifecycleEvent nestworldEvt =
                        new net.nestworld.region.jfr.ScheduledTickLifecycleEvent();
                if (nestworldEvt.shouldCommit()) {
                    nestworldEvt.regionId = region.getId();
                    nestworldEvt.eventType = "EXECUTE";
                    nestworldEvt.queueDepth = nestworldQueueDepth;
                    nestworldEvt.threadName = nestworldT.getName();
                    nestworldEvt.threadId = nestworldT.getId();
                    nestworldEvt.position = nestworldPosStr;
                    nestworldEvt.tickType = nestworldTickTypeStr;
                    nestworldEvt.commit();
                }
                net.nestworld.region.jfr.NwjfrLog.scheduledTick("EXECUTE", region.getId(), nestworldQueueDepth,
                        nestworldPosStr, nestworldTickTypeStr, nestworldT.getName(), nestworldT.getId());
            }
            // Diagnostic-only (2026-09-03, "startup freeze" follow-up -- see project memory):
            // independent of PromoteDiagnosticWindow (this must catch a recurrence even if it
            // doesn't happen to land in the ~1s window around a promotion) -- gated ONLY by
            // RedstoneDiagFilter's narrow position match, so it's inert everywhere else.
            if (r instanceof ScheduledTickHandoffMetrics.Tagged nestworldChunkTag) {
                net.minecraft.core.BlockPos nestworldChunkPos = net.minecraft.core.BlockPos.of(nestworldChunkTag.pos);
                if (net.nestworld.region.jfr.RedstoneDiagFilter.matches(nestworldChunkPos)) {
                    Thread nestworldChunkT = Thread.currentThread();
                    net.nestworld.region.jfr.NwDiagLog.chunkState(
                            nestworldChunkPos.getX() + "," + nestworldChunkPos.getY() + "," + nestworldChunkPos.getZ(),
                            level.isLoaded(nestworldChunkPos),
                            level.isLoaded(nestworldChunkPos.above()),
                            level.isLoaded(nestworldChunkPos.below()),
                            level.isLoaded(nestworldChunkPos.north()),
                            level.isLoaded(nestworldChunkPos.south()),
                            level.isLoaded(nestworldChunkPos.east()),
                            level.isLoaded(nestworldChunkPos.west()),
                            nestworldChunkT.getName(), nestworldChunkT.getId());
                }
            }
            try {
                r.run();
            } catch (Throwable t) {
                LOGGER.warn("[{}] scheduled-tick error: {}", getName(), t.toString());
            } finally {
                // Phase 2.2 (docs/SCHEDULED_TICK_COMPATIBILITY_CONTRACT.md #2/#3): dedup index
                // stays truthful until an entry has genuinely run, including on the exception
                // path -- a tick that threw still "happened" from vanilla's perspective (it
                // won't be retried), so leaving it marked pending here would be its own bug.
                if (r instanceof ScheduledTickHandoffMetrics.Tagged t) {
                    region.scheduledTicks.markExecuted(t.pos, t.kind);
                }
            }
            if ((done & 7) == 7 && System.nanoTime() > deadline) {
                done++;
                break;
            }
        }
        if (done < all.size()) {
            carriedWork = new java.util.ArrayList<>(all.subList(done, all.size()));
            lastWorkDeferred = all.size() - done;
        } else {
            lastWorkDeferred = 0;
        }
    }

    /**
     * Round-robin start index into the owned-entity snapshot. Carries across
     * ticks so that when the budget cuts a round short, the next round resumes
     * where this one stopped and every entity still ticks eventually.
     */
    private int entityCursor = 0;
    /** Entities deferred to the next tick by the budget in the last round.
     *  Volatile: read by the main thread for /nestworld status. */
    private volatile int lastDeferredCount = 0;

    public int getLastDeferredCount() { return lastDeferredCount; }

    /**
     * Stage 3 EXTENSION (docs/LOCAL_TICK_STAGE4.md, "Entity Safety Layer" — the
     * Explosion.explode() entity-damage race, found during the Stage 5 audit):
     * applies every ENTITY_IMPACT message posted to this region since its last tick
     * — always on THIS region's own thread, the entity's sole owner, before this
     * tick's own AI/physics processing runs (same "drain inbox first" ordering the
     * mailbox already uses elsewhere). A foreign explosion's damage/knockback on one
     * of this region's own entities is computed HERE, via a safe same-thread read of
     * the entity's live position — never by the triggering region's thread. Runs
     * every entity round unconditionally; a tick with nothing queued is a cheap
     * empty-queue check, not worth budgeting separately.
     */
    private void applyPendingEntityImpacts() {
        for (RegionMessage<?> msg : region.nestworldDrainMailbox(RegionMessage.Type.ENTITY_IMPACT)) {
            RegionMessage.EntityImpact impact = (RegionMessage.EntityImpact) msg.payload();
            try {
                net.minecraft.world.entity.Entity entity = level.getEntity(impact.entityId());
                // NestWorld: belt-and-braces live re-check -- this message was posted to
                // `region` as the owner at post time, but a second reassignment could in
                // principle have happened before this drain (same TOCTOU class as
                // freerunning-neighbor-boundary-race.md, just a much narrower window).
                // Zero Mixin risk here (this method, unlike Explosion.explode(), is
                // entirely NestWorld's own code) so this check is cheap insurance.
                if (entity != null && !entity.isRemoved() && EntityOwnershipRecheck.stillOwns(region, impact.entityId())) {
                    impact.explosion().nestworldApplyEntityImpact(entity);
                }
            } catch (Throwable t) {
                LOGGER.warn("Deferred entity impact on {} failed: {}", impact.entityId(), t.toString());
            }
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.ENTITY_IMPACT);
        }
    }

    /**
     * Stage 5 "Entity Safety Layer" follow-up (docs/LOCAL_TICK_STAGE4.md): applies every
     * ENTITY_PUSH message posted to this region since its last tick — same "owner applies,
     * sender never mutates" discipline as {@link #applyPendingEntityImpacts()}. Found via
     * {@link EntityOwnershipGuard} catching real violations on ATM9 (vanilla's entity-
     * collision push-apart, {@code Entity.push(Entity)} reached through {@code LivingEntity
     * .doPush}, mutates BOTH colliding entities' deltaMovement directly — a foreign-owned
     * entity near a region border got mutated from the wrong thread). The delta vector was
     * already fully computed by the sender from a safe snapshot read; this only re-checks
     * isVehicle()/isPushable() — the vanilla guard on the push's OWN side — since that is
     * only safe to read here, on the entity's owning thread.
     */
    private void applyPendingEntityPushes() {
        for (RegionMessage<?> msg : region.nestworldDrainMailbox(RegionMessage.Type.ENTITY_PUSH)) {
            RegionMessage.EntityPush push = (RegionMessage.EntityPush) msg.payload();
            try {
                net.minecraft.world.entity.Entity entity = level.getEntity(push.entityId());
                // NestWorld (2026-08-13, found live via EntityOwnershipGuard during the
                // LevelTicks soak test): belt-and-braces live re-check, same TOCTOU class
                // and same fix as applyPendingEntityImpacts() above -- this message was
                // posted to `region` as the owner at post time, but a reassignment can
                // happen before this drain (free-running regions especially -- no barrier
                // pause guarantees BoundaryEntityTransfer's scan ran in between). Missing
                // here was the actual live bug: two confirmed violations, region thread
                // calling entity.push() -> setDeltaMovement() on an entity another region
                // now owns.
                if (entity != null && !entity.isRemoved() && !entity.isVehicle() && entity.isPushable()
                        && EntityOwnershipRecheck.stillOwns(region, push.entityId())) {
                    entity.push(push.dx(), push.dy(), push.dz());
                }
            } catch (Throwable t) {
                LOGGER.warn("Deferred entity push on {} failed: {}", push.entityId(), t.toString());
            }
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.ENTITY_PUSH);
        }
    }

    /**
     * Entity Safety Layer "Bucket A" generic primitive (docs/LOCAL_TICK_STAGE4.md): applies
     * every ENTITY_MUTATE message posted to this region since its last tick — same "owner
     * applies" discipline as {@link #applyPendingEntityImpacts()}/{@link #applyPendingEntityPushes()}.
     * Covers the AOE-style "scan radius, mutate every entity found" call sites found beyond
     * Explosion/push (ThrownPotion, EvokerFangs, AreaEffectCloud, Guardian, Axolotl,
     * Ravager.roar(), ...) via a small closed op-code union instead of a bespoke message
     * type per site.
     */
    private void applyPendingEntityMutations() {
        for (RegionMessage<?> msg : region.nestworldDrainMailbox(RegionMessage.Type.ENTITY_MUTATE)) {
            RegionMessage.EntityMutate mutate = (RegionMessage.EntityMutate) msg.payload();
            try {
                // Phase 9.2 (EntityMutationDispatcher): re-validates target existence AND current
                // ownership fresh before applying, instead of trusting this mailbox's own
                // destination as ground truth -- see EntityMutationDispatcher.applyQueued's
                // javadoc for why (a split/merge/handover between send and apply used to be
                // silently ignored here).
                EntityMutationDispatcher.applyQueued(mutate.entityId(), mutate.op(), mutate.rerouteHops(), mutate.opId(), region, level);
            } catch (Throwable t) {
                LOGGER.warn("Deferred entity mutation on {} failed: {}", mutate.entityId(), t.toString());
            }
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.ENTITY_MUTATE);
        }
    }

    /** Phase 11 #31.2 — SHADOW MODE ONLY (docs/PHASE11_PLAYER_REGION_EXECUTION_SPEC.md): drains
     *  and validates queued player-input snapshots. Does not mutate anything -- see
     *  PlayerInputDispatcher.applyQueued's javadoc. No-op entirely (mailbox will always be empty)
     *  when NestworldTuning.PLAYER_INPUT_REGION_EXECUTION is off, since nothing gets posted. */
    private void applyPendingPlayerInputs() {
        for (RegionMessage<?> msg : region.nestworldDrainMailbox(RegionMessage.Type.PLAYER_INPUT)) {
            RegionMessage.PlayerInput input = (RegionMessage.PlayerInput) msg.payload();
            try {
                PlayerInputDispatcher.applyQueued(input, region, level);
            } catch (Throwable t) {
                LOGGER.warn("Player input shadow-apply for {} failed: {}", input.playerId(), t.toString());
            }
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.PLAYER_INPUT);
        }
    }

    /** Phase 11 #31.4 — drains and applies queued {@code Player.attack()} calls routed here for
     *  a per-player opt-in set. See {@link RegionMessage.Type#PLAYER_ATTACK}'s javadoc for why
     *  this uses a real mailbox instead of {@code RegionThreadPool.runWorkRound()}. */
    private void applyPendingPlayerAttacks() {
        for (RegionMessage<?> msg : region.nestworldDrainMailbox(RegionMessage.Type.PLAYER_ATTACK)) {
            RegionMessage.PlayerAttack attack = (RegionMessage.PlayerAttack) msg.payload();
            try {
                PlayerAttackDispatcher.applyQueued(attack, region, level);
            } catch (Throwable t) {
                LOGGER.warn("Player attack apply for {} on {} failed: {}",
                        attack.attackerId(), attack.targetId(), t.toString());
            }
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.PLAYER_ATTACK);
        }
    }

    /** Phase 11 #31.4 step 2 — drains and applies queued block interactions ({@code
     *  BlockState.use()}, lever/button/door-class) for a per-player opt-in set. Unlike every
     *  other {@code applyPendingXxx()} here, {@link PlayerInteractionDispatcher#applyQueued}
     *  itself counts down the message's result latch (in a finally block) even on failure --
     *  the waiting main thread must always be released, never left blocked until its own
     *  timeout fires unnecessarily. */
    /** Position-based resolve for a player's OWN region -- used only to classify a sync-dispatch
     *  apply as same/cross-region for {@link PlayerInteractionWaitBudget}'s latency distribution
     *  (2026-08-28 measurement request), never for ownership/routing decisions. */
    private WorldRegion nestworldResolvePlayerOwnRegion(java.util.UUID playerId) {
        net.minecraft.server.level.ServerPlayer p = level.getServer().getPlayerList().getPlayer(playerId);
        if (p == null || !NestworldRegionSystem.isInitialised()) {
            return null;
        }
        int cx = ((int) Math.floor(p.getX())) >> 4;
        int cz = ((int) Math.floor(p.getZ())) >> 4;
        return NestworldRegionSystem.get().getDimensionRegion(level).getGrid().getRegionForChunk(cx, cz);
    }

    private void applyPendingPlayerBlockInteractions() {
        java.util.List<RegionMessage<?>> drained = region.nestworldDrainMailbox(RegionMessage.Type.PLAYER_BLOCK_INTERACTION);
        for (RegionMessage<?> msg : drained) {
            RegionMessage.BlockInteraction interaction = (RegionMessage.BlockInteraction) msg.payload();
            PlayerInteractionWaitBudget.recordApplyLatencySplit(msg.ageNanos(),
                    region == nestworldResolvePlayerOwnRegion(interaction.playerId()));
            PlayerInteractionDispatcher.applyQueued(interaction, region, level);
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.PLAYER_BLOCK_INTERACTION);
        }
    }

    /** Phase 11 #31.4 step 3 — drains and applies queued {@code useItem()} calls for a per-player
     *  opt-in set. Same real-mailbox-not-runWorkRound reasoning as {@link
     *  #applyPendingPlayerBlockInteractions}. */
    private void applyPendingPlayerUseItems() {
        java.util.List<RegionMessage<?>> drained = region.nestworldDrainMailbox(RegionMessage.Type.PLAYER_USE_ITEM);
        for (RegionMessage<?> msg : drained) {
            RegionMessage.UseItem useItem = (RegionMessage.UseItem) msg.payload();
            PlayerInteractionWaitBudget.recordApplyLatencySplit(msg.ageNanos(),
                    region == nestworldResolvePlayerOwnRegion(useItem.playerId()));
            PlayerUseItemDispatcher.applyQueued(useItem, region, level);
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.PLAYER_USE_ITEM);
        }
    }

    /** Phase 11 #31.4 step 4 — drains and applies queued {@code useOn()} (item-on-block) calls
     *  for a per-player opt-in set. Same real-mailbox reasoning as the other #31.4 steps. */
    private void applyPendingPlayerUseItemOnBlock() {
        java.util.List<RegionMessage<?>> drained = region.nestworldDrainMailbox(RegionMessage.Type.PLAYER_USE_ITEM_ON_BLOCK);
        for (RegionMessage<?> msg : drained) {
            RegionMessage.UseItemOnBlock useItemOnBlock = (RegionMessage.UseItemOnBlock) msg.payload();
            PlayerInteractionWaitBudget.recordApplyLatencySplit(msg.ageNanos(),
                    region == nestworldResolvePlayerOwnRegion(useItemOnBlock.playerId()));
            PlayerUseItemOnBlockDispatcher.applyQueued(useItemOnBlock, region, level);
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.PLAYER_USE_ITEM_ON_BLOCK);
        }
    }

    /** Phase 11 #31.3/#31.4 player-action-ownership hardening — drains and applies queued
     *  {@code releaseUsingItem()}/{@code stopUsingItem()} control ops for players whose tick
     *  already runs on this region via {@link PlayerTickExperiment}. See {@link
     *  RegionMessage.Type#PLAYER_USE_CONTROL}'s javadoc: fire-and-forget, no result channel,
     *  so unlike its neighbors here there is no {@code claimed}/latch — {@code msg.ageNanos()}
     *  is read for {@link PlayerUseControlTiming}'s mailbox-latency visibility since the packet
     *  handler that posted it never waits for a result and has no other way to observe it. */
    private void applyPendingPlayerUseControl() {
        java.util.List<RegionMessage<?>> drained = region.nestworldDrainMailbox(RegionMessage.Type.PLAYER_USE_CONTROL);
        for (RegionMessage<?> msg : drained) {
            RegionMessage.UseControl control = (RegionMessage.UseControl) msg.payload();
            try {
                PlayerUseControlDispatcher.applyQueued(control, region, level, msg.ageNanos());
            } catch (Throwable t) {
                LOGGER.warn("Player use-control apply for {} ({}) failed: {}",
                        control.playerId(), control.op(), t.toString());
            }
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.PLAYER_USE_CONTROL);
        }
    }

    /** Phase 11 #31.4 item-on-entity — drains and applies queued {@code Entity.interact()}/
     *  {@code interactAt()} calls for a per-player opt-in set. Same real-mailbox reasoning as the
     *  other #31.4 steps; owner is the TARGET entity's current region, not the region this thread
     *  happens to be, so no ownership-mismatch fallback loop here -- {@code applyQueued} itself
     *  re-checks and no-ops (leaving {@code resultRef} unset -> main-thread fallback) if stale. */
    private void applyPendingPlayerEntityInteractions() {
        java.util.List<RegionMessage<?>> drained = region.nestworldDrainMailbox(RegionMessage.Type.PLAYER_ENTITY_INTERACT);
        for (RegionMessage<?> msg : drained) {
            RegionMessage.EntityInteract interact = (RegionMessage.EntityInteract) msg.payload();
            PlayerInteractionWaitBudget.recordApplyLatencySplit(msg.ageNanos(),
                    region == nestworldResolvePlayerOwnRegion(interact.playerId()));
            EntityInteractionDispatcher.applyQueued(interact, region, level);
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.PLAYER_ENTITY_INTERACT);
        }
    }

    /** AE2-BE-READY-001 R1-a scope 1: runs block-entity execution-domain tasks addressed to this
     *  region. The leg is consumed here either way (recordApplied); {@link
     *  BlockEntityExecutionDomain#runOnRegion} re-resolves the domain and runs the task only if it
     *  is still this region, otherwise re-routes it (bounded). */
    private void applyPendingBlockEntityDomainTasks() {
        for (RegionMessage<?> msg : region.nestworldDrainMailbox(RegionMessage.Type.BE_DOMAIN_TASK)) {
            MailboxAudit.recordApplied(msg.auditId(), region, RegionMessage.Type.BE_DOMAIN_TASK);
            BlockEntityExecutionDomain.runOnRegion((BlockEntityExecutionDomain.Task) msg.payload(), region);
        }
    }

    /**
     * Stage 5 "Entity Safety Layer" (docs/LOCAL_TICK_STAGE4.md): publishes this
     * region's {@link WorldRegion.EntitySnapshot} — a detached, immutable copy of
     * every owned entity's position fields — for {@code BoundaryEntityTransfer}'s
     * main-thread scan to read instead of the live {@code Entity} objects this
     * thread itself just finished mutating. Runs AFTER {@code tickEntities()} so the
     * snapshot reflects this tick's final, settled positions. A fresh {@code HashMap}
     * is built and handed to the region's {@code AtomicReference} as one unit —
     * readers on other threads never see a partially-populated map. A deliberately
     * SEPARATE pass over {@code ownedEntityIds} (not piggybacked on tickEntities()'s
     * own budgeted round-robin) — correctness first; folding this into that loop is
     * a possible follow-up if profiling ever shows the extra pass matters, not
     * attempted now.
     */
    private void publishEntitySnapshot() {
        java.util.Map<java.util.UUID, WorldRegion.EntitySnapshot> snapshot =
                new java.util.HashMap<>(region.getOwnedEntityIds().size());
        for (java.util.UUID uuid : region.getOwnedEntityIds()) {
            net.minecraft.world.entity.Entity e = level.getEntity(uuid);
            if (e == null) continue;
            snapshot.put(uuid, new WorldRegion.EntitySnapshot(
                    e.getX(), e.getY(), e.getZ(), e.xo, e.yo, e.zo, e.isRemoved()));
        }
        region.nestworldPublishEntitySnapshot(snapshot);
    }

    /**
     * Ticks the entities assigned to this region, stopping when the round
     * exceeds {@link NestworldTuning#REGION_ENTITY_BUDGET_NANOS}. An
     * unsplittable point hotspot (see RegionSplitManager's split guard) then
     * runs at reduced speed locally instead of dragging the lockstep tick of
     * the whole server. Entity ownership is maintained by
     * BoundaryEntityTransfer each tick.
     *
     * Note: ServerLevel's own entity-tick loop is patched (see
     * patches/minecraft/net/minecraft/server/level/ServerLevel.java.patch)
     * to skip the vanilla loop entirely while NestWorld manages the overworld —
     * preventing double-ticking.
     */
    private void tickEntities() {
        // Work deferred from a budget-cut round runs first if no work round
        // claimed it this tick (scheduled ticks precede entities in vanilla).
        long w0 = System.nanoTime();
        if (carriedWork != null) {
            runWorkBudgeted(null);
        }
        long carriedNanos = System.nanoTime() - w0;

        java.util.UUID[] ids = region.getOwnedEntityIds().toArray(new java.util.UUID[0]);
        // NestWorld: unconditional, unbudgeted cleanup pass BEFORE the budgeted
        // ticking loop below. A dead/removed UUID is only ever discovered (and
        // cleaned via region.removeEntity()) when the round-robin ticking window
        // happens to reach it -- bounded by REGION_ENTITY_BUDGET_NANOS, so under a
        // large owned-set a genuinely-dead entry can sit for many ticks before the
        // cursor cycles back to it (confirmed live: 16/100 killed entities still
        // stuck in ownedEntityIds after 300+ ticks in one measured case). Checking
        // isRemoved() is orders of magnitude cheaper than actually ticking an
        // entity, so doing it for the WHOLE set every tick (not just the budgeted
        // slice) is cheap even at thousands of owned entities, and guarantees
        // cleanup keeps pace with death rate regardless of round-robin budget
        // pressure.
        for (java.util.UUID id : ids) {
            Entity e = level.getEntity(id);
            if (e == null || e.isRemoved()) { region.removeEntity(id); region.fairness.forget(id); }
        }
        ids = region.getOwnedEntityIds().toArray(new java.util.UUID[0]);
        int n = ids.length;
        if (n == 0) {
            lastTickedCount = 0;
            lastDeferredCount = 0;
            return;
        }
        // One shared per-tick budget: whatever this tick's work rounds (and
        // carried work just now) consumed comes out of the entity slice, with
        // a floor so entities always make progress.
        long remaining = Math.max(MIN_ENTITY_SLICE_NANOS,
                NestworldTuning.REGION_ENTITY_BUDGET_NANOS - workRoundNanos - carriedNanos);
        long deadline = System.nanoTime() + remaining;
        int start = entityCursor < n ? entityCursor : 0;
        int ticked = 0;
        int processed = 0;
        // Phase 2 (REGIONALIZED_TRACKER): this region tracks its own entities here, in the region
        // phase, instead of the serial main-thread ChunkMap.tick. Resolve the tracker + player list
        // + tick stamp once. Only the owning region touches a given entity's tracker state, and this
        // pass never overlaps main's tick()/move(), so no lock is needed.
        final boolean nestworldTrack = NestworldTuning.REGIONALIZED_TRACKER;
        final net.minecraft.server.level.ChunkMap nestworldChunkMap = nestworldTrack ? level.getChunkSource().chunkMap : null;
        final long nestworldTickNo = nestworldTrack ? level.getServer().getTickCount() : -1L;
        final java.util.List<net.minecraft.server.level.ServerPlayer> nestworldPlayers = nestworldTrack ? level.players() : null;
        while (processed < n) {
            int idx = start + processed;
            if (idx >= n) idx -= n;
            processed++;
            java.util.UUID uuid = ids[idx];
            Entity entity = level.getEntity(uuid);
            // NestWorld: a null/removed entity's UUID was never cleaned out of
            // ownedEntityIds -- only BoundaryEntityTransfer (border crossing) and
            // RegionSplitManager (split/merge) ever called removeEntity(); plain
            // death/discard/despawn never did. Confirmed as a real, unbounded leak
            // (not just a cosmetic /nestworld status display issue): ownedEntityIds
            // grew to 21000+ stale UUIDs on a live ATM9 region after a mass
            // falling-block kill, and this loop re-copies + re-looks-up every one of
            // them, every tick, forever, since the array is rebuilt from the live set
            // each call. isPassenger() is deliberately NOT cleaned up here -- a
            // passenger is still a live, owned entity, just skipped for direct
            // ticking this pass (its vehicle ticks it).
            if (entity == null || entity.isRemoved()) { region.removeEntity(uuid); region.fairness.forget(uuid); continue; }
            if (entity.isPassenger()) continue;

            try {
                entity.checkDespawn();
                // NestWorld: checkDespawn() can itself remove the entity (natural
                // despawn) -- same cleanup as the null/isRemoved() check above.
                if (entity.isRemoved()) { region.removeEntity(uuid); region.fairness.forget(uuid); continue; }
                // Mirror vanilla: only tick entities inside entity-ticking chunks,
                // otherwise idle mobs at the edge of loaded terrain burn CPU on AI.
                if (!level.isPositionEntityTicking(entity.blockPosition())) continue;
                // NestWorld: live re-check immediately before ticking -- the snapshot at
                // the top of this method only decided who was a CANDIDATE for this pass;
                // a free-running region's pass can run long enough for BoundaryEntityTransfer
                // (main thread) to have handed this uuid to a neighbor in the meantime (see
                // project memory: freerunning-neighbor-boundary-race.md). Skipping here is
                // safe -- the new owner picks it up on its own next pass -- and cheap (one
                // ConcurrentHashMap.contains).
                if (!EntityOwnershipRecheck.stillOwns(region, uuid)) continue;
                long nestworldTickAttrStart = System.nanoTime();
                level.tickNonPassenger(entity);
                long nestworldTickAttrNanos = System.nanoTime() - nestworldTickAttrStart;
                TickAttribution.recordEntityTick(
                        net.minecraft.world.entity.EntityType.getKey(entity.getType()).getNamespace(),
                        nestworldTickAttrNanos);
                TickAttribution.recordChunkCost(level.dimension().location().toString(),
                        entity.chunkPosition(), nestworldTickAttrNanos, false);
                ticked++;
                region.fairness.recordTick(uuid, nestworldTickAttrStart);
                // Phase 2: track this owned entity now (region phase). Skip if the tick removed it.
                if (entity.isRemoved()) {
                    // NestWorld: the MOST common death path -- fall/fire/void/combat
                    // damage taken during the entity's own tick call. Same cleanup.
                    region.removeEntity(uuid);
                    region.fairness.forget(uuid);
                } else if (nestworldTrack) {
                    nestworldChunkMap.nestworldTrackOwned(entity, nestworldTickNo, nestworldPlayers);
                }
            } catch (Throwable t) {
                // Most of these are NPEs with a null message ("tick error: null"),
                // suspected ClassInstanceMultiMap section-content race. Full
                // stacks for the first few are the diagnostic; after that just
                // the class so the log stays readable.
                if (TICK_ERROR_STACKS.getAndIncrement() < 10) {
                    LOGGER.warn("[{}] Entity {} ({}) tick error (full stack)",
                            getName(), uuid, entity.getType().getDescriptionId(), t);
                } else {
                    LOGGER.warn("[{}] Entity {} ({}) tick error: {}: {}",
                            getName(), uuid, entity.getType().getDescriptionId(),
                            t.getClass().getSimpleName(), t.getMessage());
                }
                // Feed the auto-pin detector: a type that keeps throwing here
                // gets pinned to main (no-op unless -Dnestworld.autoPin=true).
                if (NestworldRegionSystem.isInitialised()) {
                    NestworldRegionSystem.get().getPins().noteEntityTickError(entity.getType(), t,
                            AutoPinDiagnostics.context(entity.level().dimension().location().toString(),
                                    entity.blockPosition().getX() + "," + entity.blockPosition().getY() + ","
                                            + entity.blockPosition().getZ() + " uuid=" + entity.getUUID()));
                }
            }
            // Check the budget every 4 entities, not every 16: a single dense-pack
            // entity tick (movement collision among thousands) can cost ~2 ms, so a
            // 16-wide check window overshoots the budget by tens of ms — enough to
            // sink TPS under a deliberate mob crush. Tighter granularity keeps each
            // region near its REGION_ENTITY_BUDGET_NANOS so the lockstep floor holds.
            if ((processed & 3) == 0 && System.nanoTime() > deadline) break;
        }
        entityCursor = (start + processed) % n;
        lastTickedCount = ticked;
        lastDeferredCount = n - processed;
    }

    // Block entities are ticked by the vanilla path on the main thread
    // (the ServerLevel patch skips only the entity loop), which applies the
    // correct ticking-chunk gating for regions of any size.

    // -----------------------------------------------------------------------
    // Crash recovery
    // -----------------------------------------------------------------------

    private void handleCrash(Throwable t) {
        LOGGER.error("[{}] CRASH in region {} — starting emergency save", getName(), region, t);
        try {
            level.getChunkSource().save(false);
            LOGGER.info("[{}] Emergency save complete for {}", getName(), region);
        } catch (Throwable saveErr) {
            LOGGER.error("[{}] Emergency save failed for {}", getName(), region, saveErr);
        }
        running = false;
        // Pool monitors thread liveness and will spawn a replacement
    }
}
