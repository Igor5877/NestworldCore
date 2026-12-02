package net.nestworld.region;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Monitors per-region tick cost and decides when to split or merge regions.
 *
 * <p>Called by NestworldRegionSystem every tick; evaluates cost every 20 ticks
 * (1 second of game time). Split/merge operations are applied while all
 * region threads are parked between ticks, so the BSP tree mutates atomically.
 *
 * <p>Thresholds are expressed as the region's own tick cost in milliseconds
 * rather than per-region TPS: region TPS is capped at 20, so a region eating
 * 45 of the 50 ms budget still reported a "healthy" 20 TPS while the server
 * as a whole fell behind. Comparing raw cost against a share of the budget
 * makes the heuristic see overload the way the server does.
 *
 * <p>Hysteresis prevents thrashing:
 * <ul>
 *   <li>Split: cost &gt; {@value #SPLIT_MS_THRESHOLD} ms for {@value #SPLIT_CHECKS_REQUIRED} consecutive evaluations (100 game ticks)</li>
 *   <li>Merge: cost &lt; {@value #MERGE_MS_THRESHOLD} ms for {@value #MERGE_CHECKS_REQUIRED} consecutive evaluations (500 game ticks);
 *       two 10 ms siblings merge into ≤ ~20 ms, comfortably under the split threshold</li>
 * </ul>
 *
 * <p>A region at minimum size (1×1 chunk) is never split further.
 */
public class RegionSplitManager {

    private static final Logger LOGGER = LogManager.getLogger("NestWorld/SplitManager");

    // --- Thresholds ---
    // Counters advance once per evaluation (every 20 game ticks), so the design
    // targets "100 ticks above 25 ms" = 5 evaluations, "500 ticks under 10 ms" = 25.
    // Package-private (not private) so NestworldChat can reuse the exact same bands to
    // color displayed region cost -- presentation reads the engine's own threshold
    // rather than duplicating a second number that could drift out of sync.
    static final double SPLIT_MS_THRESHOLD = 25.0; // half the 50 ms tick budget

    /** Emergency kill switch (owner 2026-11-09, live watchdog incidents): {@code -Dnestworld.autoSplit=false} stops the
     *  automatic split heuristic from queuing splits. Nothing else changes: manual /nestworld split, merges (manual and
     *  auto), layout restore and free-running behave exactly as with the default {@code true}. */
    public static final boolean AUTO_SPLIT = !"false".equalsIgnoreCase(System.getProperty("nestworld.autoSplit"));
    /** MODAPI-AUTHOR-KIT-001 (test layouts): {@code -Dnestworld.autoMerge=false} keeps manually split regions apart
     *  (an idle region is otherwise merged back after ~25 s). Default true = unchanged behaviour. */
    public static final boolean AUTO_MERGE = !"false".equalsIgnoreCase(System.getProperty("nestworld.autoMerge"));
    static final double MERGE_MS_THRESHOLD = 10.0;
    private static final int    SPLIT_CHECKS_REQUIRED = 5;  // 100 game ticks
    private static final int    MERGE_CHECKS_REQUIRED = 25; // 500 game ticks

    // --- Fill-idle-cores split (load balancing) ---
    // Spark profiling (ZombieCraft, 1580 entities) showed the main thread parked
    // ~110 s on the barrier while CPU sat at ~28 % of 8 cores: work concentrates
    // in a few regions and most cores idle. When fewer regions are active than we
    // have cores to run them on, split the single most expensive region at a
    // lower bar so its load spreads onto an idle core. Bounded by the target so
    // we never create more region threads than cores (extra threads beyond that
    // only add context-switch + barrier overhead, not parallelism). Merge is
    // suppressed while regions <= target so these balance-splits stay put instead
    // of merging back the next window (no split/merge thrash). Set
    // nestworld.splitFillCoresMs very high to disable (restores pure 25 ms rule).
    private static final int SPLIT_TARGET_PARALLELISM =
            Math.max(1, Integer.getInteger("nestworld.splitTargetParallelism",
                    Math.max(1, Runtime.getRuntime().availableProcessors() - 1)));
    private static final double SPLIT_FILL_CORES_MS =
            Double.parseDouble(System.getProperty("nestworld.splitFillCoresMs", "12.0"));

    // Hard cap on the total number of active regions. Each region is its own
    // thread; past ~2x cores, extra regions only add context-switch + barrier
    // overhead (and more chunk-source churn, which stresses the POI/lighting
    // trackers) without adding parallelism. A dense, barely-separable mob crowd
    // would otherwise keep clearing the 25 ms threshold and split into dozens of
    // tiny still-overloaded regions (observed: 30 regions on 8 cores at 2-3 TPS).
    // At the cap we stop splitting and let the per-region budget absorb the load.
    private static final int MAX_REGIONS_TOTAL =
            Math.max(4, Integer.getInteger("nestworld.maxRegions",
                    Runtime.getRuntime().availableProcessors() * 2));

    // --- Point-hotspot split guard ---
    // A split only helps when each child receives a meaningful share of the
    // load; below this share the cut just peels off a near-idle region.
    private static final double MIN_SPLIT_SEPARATION_SHARE = 0.10;
    // Combined load (owned entities at weight 1 + block-tick heat scaled by
    // CUT_HEAT_WEIGHT) below which a region is too quiet to profile: keep the
    // weighted-median cut and let the per-tick budget contain whatever cost
    // there is. Above it, candidate lines are scored and a band-slicing cut is
    // vetoed.
    private static final double GUARD_MIN_LOAD = 50.0;

    private final RegionTree tree;
    private final RegionThreadPool pool;
    private final BlockTickHeat blockTickHeat;

    // Pending splits applied at the next evaluation
    private final List<WorldRegion> pendingSplits = new ArrayList<>();
    // NestWorld: 2026-08-28 split/merge event-log instrumentation -- the automatic-heuristic
    // reason for each pending split, captured at decision time in onTick() since doSplit() itself
    // has no visibility into WHICH condition (avg threshold / p95 tail / fill-cores) fired.
    // Keyed by identity, cleared as each entry is consumed in applyPending().
    private final java.util.Map<WorldRegion, String> pendingSplitReasons = new java.util.IdentityHashMap<>();
    /** Stage 2 enforce: the guard-chosen line per queued split (absent = today's scorer). */
    private final java.util.Map<WorldRegion, CutChoice> pendingSplitChoices = new java.util.IdentityHashMap<>();
    /**
     * Merge candidates persist across evaluations (insertion-ordered) because
     * sibling regions rarely cross the threshold in the same second. A candidate
     * is dropped when its tick cost rises back above the merge threshold or it
     * is no longer an active region.
     */
    private final Set<WorldRegion> mergeCandidates = new LinkedHashSet<>();

    // NestWorld: wall-clock evaluation gate — see onTick()'s javadoc for why
    // this replaced a tick-counted interval.
    private static final long EVAL_INTERVAL_NANOS = 1_000_000_000L; // 1 real second
    private long nestworldLastEvalNanos = 0L;

    private static final java.util.concurrent.atomic.AtomicBoolean AUTO_SPLIT_LOGGED = new java.util.concurrent.atomic.AtomicBoolean();

    public RegionSplitManager(RegionTree tree, RegionThreadPool pool, BlockTickHeat blockTickHeat) {
        if (AUTO_SPLIT_LOGGED.compareAndSet(false, true)) {
            if (AUTO_SPLIT) LOGGER.info("autoSplit=true (automatic region splitting enabled)");
            else LOGGER.warn("autoSplit=false — automatic region splitting DISABLED by -Dnestworld.autoSplit=false "
                    + "(manual split, merges, layout restore and free-running unchanged)");
        }
        this.tree = tree;
        this.pool = pool;
        this.blockTickHeat = blockTickHeat;
    }

    // -----------------------------------------------------------------------
    // Called every tick from main thread (cheap path most of the time)
    // -----------------------------------------------------------------------

    /**
     * Must be called from the main thread each tick, after all region threads
     * have finished their tick. Evaluates roughly once per real second.
     *
     * <p>NestWorld: wall-clock-gated, not tick-counted. The original "every 20
     * ticks" gate implicitly assumed 20 TPS — under degraded TPS (exactly the
     * condition split/merge decisions matter most for), 20 ticks stretches well
     * past a real second, so SPLIT_CHECKS_REQUIRED/MERGE_CHECKS_REQUIRED (counts
     * of consecutive EVALUATIONS, unchanged) end up spanning far more real time
     * than their "100/500 game ticks" doc comment implies — confirmed live on
     * ATM9: 20 regions lingered well after their individual cost had dropped to
     * near-zero, because the 500-tick merge window took 35-90+s of real time
     * at 14 and 5-6 TPS respectively, instead of the intended ~25s. Gating on
     * elapsed real time instead makes the hysteresis window's real-time meaning
     * hold regardless of current TPS — merge candidacy now accrues at a
     * consistent rate in wall-clock time, recovering region count faster
     * specifically during/after the degraded-TPS episodes where it matters.
     */
    private long mergeHysteresisBlocks;

    public void onTick() {
        long nestworldNow = System.nanoTime();
        if (nestworldLastEvalNanos == 0L) nestworldLastEvalNanos = nestworldNow;
        if (nestworldNow - nestworldLastEvalNanos < EVAL_INTERVAL_NANOS) return;
        nestworldLastEvalNanos = nestworldNow;

        // Once per second: age the block-tick heat window so the scorer reacts
        // to where load is now, not where it was minutes ago.
        blockTickHeat.decay();
        // Same cadence/reasoning for the per-mod/per-chunk tick-attribution hotspot
        // window (TickAttribution) -- keeps /nestworld hotspots and the Prometheus
        // top-N chunk export reacting to recent load, not accumulating since boot.
        TickAttribution.decayChunks();

        List<WorldRegion> active = tree.getActiveRegions();
        SplitMergeEventLog.recordRegionCount(active.size());

        // Load balancing: when fewer regions are active than we have cores, the
        // tick is gated by the most expensive region while cores idle (spark:
        // ~28 % CPU, main parked on the barrier). Pick the hottest region so it
        // can split at the lower fill-cores bar and spread onto an idle core.
        // Merge is suppressed while regions <= target so the balance-splits don't
        // immediately merge back (no thrash).
        // Only regions that actually tick (own entities) consume a core, so empty
        // regions must not count as "using up" parallelism — otherwise a handful
        // of stale empty regions would block fill-splitting a newly hot one.
        int busy = 0;
        for (WorldRegion region : active) {
            if (!region.getOwnedEntityIds().isEmpty()) busy++;
        }
        boolean spareCores = busy < SPLIT_TARGET_PARALLELISM;
        WorldRegion hottest = null;
        double hottestMs = 0.0;
        if (spareCores) {
            for (WorldRegion region : active) {
                double c = region.getAvgTickMs();
                if (c > hottestMs) { hottestMs = c; hottest = region; }
            }
        }

        // Stop splitting once we hit the region cap (see MAX_REGIONS_TOTAL): more
        // threads than this only add overhead; the per-region budget absorbs the
        // overload instead of fragmenting into dozens of tiny busy regions.
        //
        // NestWorld: must be re-checked against pendingSplits.size() as it grows
        // WITHIN this same loop, not just active.size() once up front. A single
        // frozen "at cap" boolean computed before the loop lets every region that
        // independently exceeds SPLIT_MS_THRESHOLD in the SAME evaluation queue a
        // split, since none of them see each other's additions to pendingSplits —
        // under a flood hitting many regions at once (confirmed live on ATM9
        // during a mass-TNT stress test) this jumped straight from 19 to 26
        // regions in one evaluation cycle, blowing past the cap of 20 (10 cores)
        // and landing in exactly the fragmentation failure mode the cap exists
        // to prevent (this class's own doc comment: "30 regions on 8 cores at
        // 2-3 TPS").
        for (WorldRegion region : active) {
            double costMs = region.getAvgTickMs();
            // NestWorld: Stage 4.5 conclusion (docs/LOCAL_TICK_STAGE4.md) — the barrier's
            // wait tracks the SLOWEST region's tick, not its average. A region whose
            // average looks healthy but whose tick cost spikes intermittently (long tail)
            // is invisible to an average-only heuristic yet can still be the tick's
            // bottleneck on the ticks that matter. p95 over the same 100-tick window
            // catches this — reuses existing raw samples, no new tracking added.
            double p95Ms = region.getPercentileTickMs(0.95);
            boolean tailHot = p95Ms > SPLIT_MS_THRESHOLD;
            boolean fillSplit = spareCores && region == hottest && costMs > SPLIT_FILL_CORES_MS;
            boolean atRegionCap = active.size() + pendingSplits.size() >= MAX_REGIONS_TOTAL;

            if (!atRegionCap && (costMs > SPLIT_MS_THRESHOLD || tailHot || fillSplit)) {
                region.mergePressureChecks = 0;
                mergeCandidates.remove(region);
                if (++region.splitPressureChecks >= SPLIT_CHECKS_REQUIRED && region.canSplit()) {
                    CutChoice[] nestworldShadowCut = nestworldShadow(region, fillSplit ? "fill-cores(spare)" : tailHot ? String.format("p95-tail(%.1fms)", p95Ms)
                            : String.format("avg-threshold(%.1fms)", costMs));
                    SplitObserver nestworldGuard = splitObserver;
                    if (!AUTO_SPLIT) {
                        logSuppressedAutoSplit(region, costMs, p95Ms);
                    } else if (nestworldGuard != null && nestworldGuard.enforcing()) {
                        // CORE-SPLIT-DENSE-BE-GUARD-001 Stage 2: the guard picks the line (or vetoes the split)
                        CutChoice today = nestworldShadowCut != null ? nestworldShadowCut[0] : loadAwareCut(region), chosen = null;
                        try {
                            chosen = nestworldGuard.decide(region, fillSplit ? "fill-cores(spare)" : tailHot ? "p95-tail" : "avg-threshold",
                                    today == null ? null : today.axis, today == null ? null : today.cut);
                        } catch (Throwable t) {
                            LOGGER.warn("split-guard enforce failed (split vetoed this round): {}", t.toString());
                        }
                        if (chosen != null) {
                            pendingSplits.add(region);
                            pendingSplitChoices.put(region, chosen);
                            pendingSplitReasons.put(region, (fillSplit ? "fill-cores(spare)" : tailHot ? "p95-tail" : "avg-threshold")
                                    + "+guard(" + chosen.axis + "=" + chosen.cut + ")");
                        }
                    } else if (splitWouldSeparateLoad(region)) {
                        pendingSplits.add(region);
                        pendingSplitReasons.put(region, fillSplit ? "fill-cores(spare)"
                                : tailHot ? String.format("p95-tail(%.1fms>%.0f)", p95Ms, SPLIT_MS_THRESHOLD)
                                        : String.format("avg-threshold(%.1fms>%.0f)", costMs, SPLIT_MS_THRESHOLD));
                        if (tailHot && costMs <= SPLIT_MS_THRESHOLD) {
                            LOGGER.info("Split of {} triggered by p95 tail ({} ms) despite average"
                                            + " looking healthy ({} ms)", region,
                                    String.format("%.1f", p95Ms), String.format("%.1f", costMs));
                        }
                    } else {
                        logSkippedSplit(region);
                    }
                    region.resetThresholdCounters();
                }
            } else if (costMs < MERGE_MS_THRESHOLD && !tailHot
                    && (active.size() > SPLIT_TARGET_PARALLELISM || region.getOwnedEntityIds().isEmpty())) {
                // NestWorld: also require the tail to be quiet, not just the average —
                // merging two siblings back together when one still spikes above the
                // split threshold would just reproduce the same bottleneck one step later
                // (split/merge thrash), defeating the point of catching it here at all.
                region.splitPressureChecks = 0;
                if (++region.mergePressureChecks >= MERGE_CHECKS_REQUIRED && !region.pinned && AUTO_MERGE) {
                    mergeCandidates.add(region); // persists until merged or cost rises
                }
            } else {
                region.splitPressureChecks = 0;
                region.mergePressureChecks = 0;
                mergeCandidates.remove(region);
            }
        }
        // Drop candidates that are no longer active leaves (already merged/split)
        mergeCandidates.retainAll(active);

        evaluateAutoFreeRunning(active);

        applyPending();
    }

    // -----------------------------------------------------------------------
    // Step 5 (docs/LOCAL_TICK_STAGE4.md, "Step 5 — N free-running regions"):
    // automatic free-running promotion/demotion, built on Step 3's manual
    // /nestworld freerun toggle. Off by default (NestworldTuning.AUTO_FREE_RUNNING_ENABLED).
    // Only ever promotes/demotes regions THIS policy itself promoted
    // (WorldRegion.autoFreeRunning) -- never touches a manually-toggled region, so it
    // can't fight or silently undo an operator's explicit choice.
    //
    // Hard-capped by availableProcessors() - FREE_RUNNING_RESERVED_CORES (2026-08-13
    // scaling test: free-running is a clean win with spare cores, a net LOSS when
    // uncoordinated free-running threads oversubscribe a small core count -- see
    // project memory target-hardware-priority-tiers.md). On a weak-CPU box this
    // evaluates the cap to 0 (or near it), so this policy safely promotes little/nothing
    // there -- matches the "must not break, needn't scale" floor for that tier.
    // -----------------------------------------------------------------------

    private static final int FREE_RUN_PROMOTE_CHECKS_REQUIRED =
            Integer.getInteger("nestworld.freeRunPromoteChecks", 5);   // ~5s sustained top-K busy
    private static final int FREE_RUN_DEMOTE_IDLE_CHECKS_REQUIRED =
            Integer.getInteger("nestworld.freeRunDemoteIdleChecks", 5); // ~5s idle/over-cap -> demote
    private static final double FREE_RUN_DEMOTE_MS_THRESHOLD =
            Double.parseDouble(System.getProperty("nestworld.freeRunDemoteMs", "2.0"));
    private static final int FREE_RUN_DEMOTE_QUIET_CHECKS_REQUIRED =
            Integer.getInteger("nestworld.freeRunDemoteQuietChecks", 20); // ~20s sustained low cost

    /**
     * Demotes first (idle or over the current cap, then sustained-quiet), so a
     * shrinking cap or a now-idle region frees headroom THIS SAME evaluation before
     * promotion considers anyone else for it. Promotes the busiest currently-barrier
     * regions first (biggest barrier-wait contributors — same "hottest first" idiom
     * {@link #onTick}'s fill-cores split logic already uses above), up to whatever
     * headroom remains under the cap. No structural mutation here (unlike split/merge,
     * toggling free-running is just a volatile flag flip + a thread wake — see {@link
     * WorldRegion#nestworldSetFreeRunning}), so this runs directly, not via {@link
     * #applyPending()}.
     */
    private void evaluateAutoFreeRunning(List<WorldRegion> active) {
        if (!NestworldTuning.FREE_RUNNING_REGIONS_ENABLED || !NestworldTuning.AUTO_FREE_RUNNING_ENABLED) {
            return;
        }

        int cap = Math.max(0, Runtime.getRuntime().availableProcessors()
                - NestworldTuning.FREE_RUNNING_RESERVED_CORES);

        long freeRunningNow = 0;
        for (WorldRegion region : active) {
            if (!region.isFreeRunning()) continue;
            freeRunningNow++;
            if (!region.autoFreeRunning) continue; // never touch a manual toggle

            boolean idle = region.getOwnedEntityIds().isEmpty();
            boolean overCap = freeRunningNow > cap;
            boolean quiet = region.getAvgTickMs() < FREE_RUN_DEMOTE_MS_THRESHOLD;

            if (idle || overCap) {
                if (++region.freeRunDemoteChecks >= FREE_RUN_DEMOTE_IDLE_CHECKS_REQUIRED) {
                    demoteFreeRunning(region);
                    freeRunningNow--;
                }
            } else if (quiet) {
                if (++region.freeRunDemoteChecks >= FREE_RUN_DEMOTE_QUIET_CHECKS_REQUIRED) {
                    demoteFreeRunning(region);
                    freeRunningNow--;
                }
            } else {
                region.freeRunDemoteChecks = 0;
            }
        }

        if (cap <= 0 || freeRunningNow >= cap) return;

        List<WorldRegion> candidates = new ArrayList<>();
        for (WorldRegion region : active) {
            if (region.isFreeRunning()) continue;
            if (region.getOwnedEntityIds().isEmpty()) {
                region.freeRunPromoteChecks = 0;
                continue;
            }
            candidates.add(region);
        }
        candidates.sort((a, b) -> Double.compare(b.getAvgTickMs(), a.getAvgTickMs()));

        long headroom = cap - freeRunningNow;
        for (WorldRegion region : candidates) {
            if (headroom <= 0) {
                region.freeRunPromoteChecks = 0;
                continue;
            }
            if (++region.freeRunPromoteChecks >= FREE_RUN_PROMOTE_CHECKS_REQUIRED) {
                promoteFreeRunning(region);
                headroom--;
            }
        }
    }

    /** Diagnostic-only (2026-09-03, "PROMOTE transition" JFR ТЗ -- see project memory): how
     *  long after PROMOTE_BEGIN the narrow per-tick/per-scheduled-tick tracing window in {@link
     *  net.nestworld.region.jfr.PromoteDiagnosticWindow} stays open -- per the project owner's
     *  explicit requirement, detailed tracing must NOT run unconditionally on every tick
     *  globally, only around an actual promotion. 1s covers PROMOTE_COMMIT plus several
     *  FREE_RUNNING ticks/scheduled-tick lifecycle events immediately after. */
    private static final long PROMOTE_DIAGNOSTIC_WINDOW_NANOS = 1_000_000_000L;

    private void promoteFreeRunning(WorldRegion region) {
        region.autoFreeRunning = true;
        region.freeRunPromoteChecks = 0;
        region.freeRunDemoteChecks = 0;
        net.nestworld.region.jfr.PromoteDiagnosticWindow.open(PROMOTE_DIAGNOSTIC_WINDOW_NANOS);
        nestworldEmitPromoteEvent(region, "BEGIN", "DISPATCHED", "FREE_RUNNING");
        region.nestworldSetFreeRunning(true);
        nestworldEmitPromoteEvent(region, "COMMIT", "DISPATCHED", "FREE_RUNNING");
        LOGGER.info("Auto-promoted {} to free-running (cost {} ms)",
                region, String.format("%.1f", region.getAvgTickMs()));
    }

    /** Diagnostic-only (2026-09-03, "PROMOTE transition" JFR ТЗ -- see project memory): every
     *  field is a read-only snapshot -- taking one never drains, polls, blocks, or otherwise
     *  mutates the region/queues it reports on. {@code shouldCommit()} (not just {@code
     *  isEnabled()}, per the project owner's explicit review) also accounts for any configured
     *  threshold, so this is a no-op check when the event type is off, no snapshot work at all.
     *  Called from the main thread only (RegionSplitManager#onTick's own caller contract,
     *  unchanged by this diagnostic). PROMOTE_BEGIN/COMMIT are inherently rare (once per actual
     *  promotion, not per-tick), so this is NOT itself gated behind {@link
     *  net.nestworld.region.jfr.PromoteDiagnosticWindow} -- it's what OPENS that window for the
     *  higher-frequency per-tick/per-scheduled-tick events below. */
    private void nestworldEmitPromoteEvent(WorldRegion region, String phase,
                                            String oldMode, String newMode) {
        // Snapshot at emission time -- see class-level note: region.scheduledTicks.size() takes
        // that structure's own existing lock briefly (pre-existing, not added by this
        // diagnostic); acceptable here since PROMOTE events are rare (once per promotion, not
        // per-tick), unlike the per-tick/per-scheduled-tick events below which avoid this same
        // read entirely outside the diagnostic window. Computed unconditionally (not gated
        // behind the JFR event's shouldCommit()) since NwjfrLog needs it regardless of JFR's
        // own (currently always-false, see NwjfrLog's class javadoc) enabled state.
        int nestworldScheduledDepth = region.scheduledTicks.size();
        RegionThread nestworldOwning = region.owningThread;
        int nestworldCarriedDepth = nestworldOwning == null ? 0 : nestworldOwning.getLastWorkDeferred();
        int nestworldPendingDepth = NestworldRegionSystem.nestworldPendingScheduleTicksDepth();
        Thread nestworldT = Thread.currentThread();

        net.nestworld.region.jfr.RegionPromoteEvent nestworldEvt = new net.nestworld.region.jfr.RegionPromoteEvent();
        if (nestworldEvt.shouldCommit()) {
            nestworldEvt.regionId = region.getId();
            nestworldEvt.phase = phase;
            nestworldEvt.oldExecutionMode = oldMode;
            nestworldEvt.newExecutionMode = newMode;
            nestworldEvt.threadName = nestworldT.getName();
            nestworldEvt.threadId = nestworldT.getId();
            nestworldEvt.scheduledTicksDepth = nestworldScheduledDepth;
            nestworldEvt.carriedWorkDepth = nestworldCarriedDepth;
            nestworldEvt.pendingMainThreadScheduleTicksDepth = nestworldPendingDepth;
            nestworldEvt.commit();
        }

        // Log-based transport (2026-09-03, per project owner's review -- see NwjfrLog's class
        // javadoc): independent of JFR's own enabled state, always fires for these rare events.
        net.nestworld.region.jfr.NwjfrLog.promote(phase, region.getId(), oldMode, newMode,
                nestworldScheduledDepth, nestworldCarriedDepth, nestworldPendingDepth,
                nestworldT.getName(), nestworldT.getId());
    }

    private void demoteFreeRunning(WorldRegion region) {
        region.autoFreeRunning = false;
        region.freeRunPromoteChecks = 0;
        region.freeRunDemoteChecks = 0;

        // Diagnostic only (2026-09-03, "#1 ~4s freeze" investigation -- see project memory).
        // region.scheduledTicks (RegionScheduledTicks) has exactly one consumer in the whole
        // codebase: RegionThread#runFreeRunningTick(), which only runs while region.isFreeRunning()
        // is true. The next line flips that to false -- if anything is still sitting in the queue
        // at this exact instant, nothing will drain it until this region is promoted back. This
        // converts the "code-level mechanism" hypothesis for the freeze into a directly observed
        // fact the next time it happens, without changing any behavior.
        int strandedCount = region.scheduledTicks.size();
        if (strandedCount > 0) {
            LOGGER.warn("NestWorld DIAG (#1 freeze investigation): {} scheduled tick(s) still "
                    + "pending in {}'s free-running queue at demote time -- will NOT run until "
                    + "promoted back (no other consumer drains this queue): [{}]",
                    strandedCount, region, region.scheduledTicks.diagnosticSnapshot(20));
        }

        region.nestworldSetFreeRunning(false);
        LOGGER.info("Auto-demoted {} from free-running (cost {} ms)",
                region, String.format("%.1f", region.getAvgTickMs()));
    }

    // -----------------------------------------------------------------------
    // Apply queued operations between ticks (region threads are parked)
    // -----------------------------------------------------------------------

    private void applyPending() {
        for (WorldRegion region : pendingSplits) {
            CutChoice guard = pendingSplitChoices.get(region);
            String reason = pendingSplitReasons.getOrDefault(region, "unknown");
            if (guard != null) doSplit(region, reason, guard);
            else doSplit(region, reason);
        }
        pendingSplits.clear();
        pendingSplitReasons.clear();
        pendingSplitChoices.clear();

        // NestWorld: 2026-08-28 O(n²) fix (see RegionTree.getMergeSibling's javadoc for the full
        // incident) -- O(active regions) via direct tree-sibling lookup, NOT O(candidates²) blind
        // all-pairs scanning. No chunkLock is ever touched for a candidate that isn't a validated
        // tree sibling of another candidate; the old code took real locks on both sides of every
        // doomed non-sibling pair before RegionTree.merge() itself finally checked sibling-ness.
        List<WorldRegion> candidates = new ArrayList<>(mergeCandidates);
        SplitMergeEventLog.recordCandidateGeneration(candidates.size());
        Set<WorldRegion> attemptedThisPass = new java.util.HashSet<>();
        for (WorldRegion a : candidates) {
            if (!mergeCandidates.contains(a) || attemptedThisPass.contains(a)) continue;
            WorldRegion sibling = tree.getMergeSibling(a);
            // sibling == null: root, sibling is an internal subtree, or `a` is already stale
            // (merged/split away since queued) -- RegionTree itself reports "not found" as null,
            // so this doubles as the stale-candidate check the ТЗ asked for, at no extra cost.
            if (sibling == null || !mergeCandidates.contains(sibling)) {
                SplitMergeEventLog.recordRejectedBeforeLock();
                continue;
            }
            // SPLIT-GUARD-ENFORCE-001 (only with -Dnestworld.splitGuardEnforce=true): children of a split (avg, p95-tail
            // or fill-cores trigger) are not merged back while together they still cost >= the merge threshold:
            // the merged region would just be the hot parent again (pi-smoke soak: 35 ms parent -> 3.6 + 7.6 ms
            // children -> merged after 27 s -> re-split ~13 min later, three times in 47 min).
            if (SplitGuardTelemetry.BUDGET_ENFORCE
                    && Math.max(a.nestworldSplitParentCostMs, sibling.nestworldSplitParentCostMs) > MERGE_MS_THRESHOLD
                    && a.getAvgTickMs() + sibling.getAvgTickMs() >= MERGE_MS_THRESHOLD) {
                mergeHysteresisBlocks++;
                if (mergeHysteresisBlocks == 1 || mergeHysteresisBlocks % 50 == 0) {
                    LOGGER.info("SPLIT_GUARD_MERGE_HOLD {} + {}: parent was {} ms when split, children together {} ms >= {} ms"
                                    + " -> not merged back ({} holds so far)", a, sibling,
                            String.format("%.1f", Math.max(a.nestworldSplitParentCostMs, sibling.nestworldSplitParentCostMs)),
                            String.format("%.1f", a.getAvgTickMs() + sibling.getAvgTickMs()), MERGE_MS_THRESHOLD, mergeHysteresisBlocks);
                }
                continue;
            }
            attemptedThisPass.add(a);
            attemptedThisPass.add(sibling);
            if (doMerge(a, sibling, String.format("sustained-low-load(<%.0fms, %d checks)",
                    MERGE_MS_THRESHOLD, MERGE_CHECKS_REQUIRED)) != null) {
                mergeCandidates.remove(a);
                mergeCandidates.remove(sibling);
            }
        }
    }

    // -----------------------------------------------------------------------
    // Core operations (also used by the /nestworld admin command)
    // -----------------------------------------------------------------------

    /**
     * Splits a region into two children, migrating threads and entity ownership.
     * Returns the children, or null if the region cannot be split.
     */
    public WorldRegion[] doSplit(WorldRegion region) {
        return doSplit(region, "manual");
    }

    /** See {@link #doSplit(WorldRegion)} -- {@code reason} is purely for {@link
     *  SplitMergeEventLog} visibility (2026-08-28 split/merge thrash investigation), never
     *  affects behavior. */
    public WorldRegion[] doSplit(WorldRegion region, String reason) {
        return doSplit(region, reason, loadAwareCut(region));
    }

    /** CORE-MAILBOX-MERGE-001 TEST-ONLY: split at an explicit cut, so a fixture can place
     *  positions deterministically on both sides of it (explosion batch partition, C8). Same
     *  retirement path as every other split. */
    WorldRegion[] doSplitAtForTest(WorldRegion region, SplitAxis axis, int cut, String reason) {
        return doSplit(region, reason, new CutChoice(axis, cut));
    }

    /** CORE-SPLIT-DENSE-BE-GUARD-001 Stage 0: observes the line about to be applied (measurement only, never vetoes). */
    interface SplitObserver {
        void beforeSplit(WorldRegion region, SplitAxis axis, int cut, String reason);

        void afterSplit(WorldRegion[] children);

        /** Stage 1 shadow: the heuristic wants to split {@code region}; {@code choice} = today's scorer line or null. */
        default void wantsSplit(WorldRegion region, String reason, SplitAxis axis, Integer cut) {
        }

        /** Stage 2 enforce: the line to use, or null to veto. Only called when the guard is in enforce mode. */
        default CutChoice decide(WorldRegion region, String reason, SplitAxis axis, Integer cut) {
            return axis == null || cut == null ? null : new CutChoice(axis, cut);
        }

        default boolean enforcing() {
            return false;
        }
    }

    SplitObserver splitObserver;

    private WorldRegion[] doSplit(WorldRegion region, String reason, CutChoice choice) {
        SplitObserver nestworldObs = splitObserver;
        if (nestworldObs != null) {
            try {
                nestworldObs.beforeSplit(region, choice != null ? choice.axis : region.preferredSplitAxis(),
                        choice != null ? choice.cut : entityMedianCut(region), reason);
            } catch (Throwable t) {
                LOGGER.warn("split-guard telemetry failed (ignored, split unaffected): {}", t.toString());
                nestworldObs = null;
            }
        }
        double avgTickMsAtDecision = region.getAvgTickMs();
        int entityCountAtDecision = region.getOwnedEntityIds().size();
        int parentId = region.getId();
        long opStart = System.nanoTime();
        boolean[] lockTimedOut = {false};
        // Manual /nestworld split bypasses the hotspot veto: fall back to the
        // raw median on the preferred axis so an operator can still force a cut.
        java.util.List<RegionThread> retiredWorkers = new java.util.ArrayList<>(1);
        WorldRegion[] result = nestworldWithRegionLocks(java.util.List.of(region), () -> {
            WorldRegion[] children = (choice != null)
                    ? tree.split(region, choice.axis, choice.cut)
                    : tree.split(region, entityMedianCut(region));
            if (children == null) return null; // at min size or not in tree

            // CORE-MAILBOX-MERGE-001 (fix-spec C2), under this region's write lock:
            //   1. successor topology published (tree.split above)
            //   2. RETIRED published -- whoever observes it can re-resolve to a successor
            //   3. old worker stopped
            //   4. inbound mailbox + outbound pending handed to the orphan queue (DRAINED)
            // Orphans are re-resolved per message by target identity on the main thread
            // (MailboxRetargeting) -- a split has two successors.
            region.nestworldMarkRetired();
            retiredWorkers.addAll(pool.remove(region));
            region.nestworldDrainOnRetire();

            // Classify every entity by its last-published snapshot position (safe from
            // any thread, up to one tick stale -- same contract BoundaryEntityTransfer
            // already relies on) BEFORE either child thread is spawned. Chunk ownership
            // already transferred atomically above (tree.split()); doing entity ownership
            // eagerly here too closes the one-tick window where a child region's chunks
            // and its owned-entity set used to disagree while both region threads tick in
            // genuine parallel (see project memory: region-split-scheduletick-race.md).
            // An entity with no snapshot yet (never ticked by the old region -- rare)
            // falls back to child A, same as today, and self-heals via
            // BoundaryEntityTransfer's regular scan next tick, same as any other
            // not-yet-assigned entity already does elsewhere.
            java.util.Map<java.util.UUID, WorldRegion.EntitySnapshot> snapshot =
                    region.nestworldGetEntitySnapshot();
            for (java.util.UUID uuid : region.getOwnedEntityIds()) {
                WorldRegion.EntitySnapshot snap = snapshot.get(uuid);
                WorldRegion owner = children[0];
                if (snap != null && !snap.removed()) {
                    int ecx = net.minecraft.util.Mth.floor(snap.x()) >> 4;
                    int ecz = net.minecraft.util.Mth.floor(snap.z()) >> 4;
                    if (ecx >= children[1].getMinChunkX() && ecx <= children[1].getMaxChunkX()
                            && ecz >= children[1].getMinChunkZ() && ecz <= children[1].getMaxChunkZ()) {
                        owner = children[1];
                    }
                }
                owner.addEntity(uuid);
            }

            // SPLIT-GUARD-ENFORCE-001 merge hysteresis: remember what the parent cost when it was split
            children[0].nestworldSplitParentCostMs = region.getAvgTickMs();
            children[1].nestworldSplitParentCostMs = region.getAvgTickMs();
            pool.spawn(children[0]);
            pool.spawn(children[1]);

            LOGGER.info("Split {} -> [{}, {}]  (cost was {} ms; {} entities, heat {}; cut {} axis; hottest {})",
                    region, children[0], children[1], String.format("%.1f", region.getAvgTickMs()),
                    region.getOwnedEntityIds().size(), String.format("%.1f", blockTickHeat.totalInRegion(region)),
                    choice != null ? choice.axis : region.preferredSplitAxis(),
                    blockTickHeat.hotspotSummary(region, 3));
            return children;
        }, lockTimedOut);
        // C3 join policy: only after the locks are released (a worker blocked in writeLock()
        // must be able to acquire it, observe RETIRED, and exit).
        MailboxLifecycle.awaitWorkerExit(retiredWorkers);
        SplitMergeEventLog.recordSplit(parentId,
                result != null ? new int[] {result[0].getId(), result[1].getId()} : new int[] {-1, -1},
                reason, avgTickMsAtDecision, entityCountAtDecision, System.nanoTime() - opStart,
                lockTimedOut[0], result != null);
        if (nestworldObs != null) {
            try {
                nestworldObs.afterSplit(result);
            } catch (Throwable t) {
                LOGGER.warn("split-guard telemetry failed (ignored): {}", t.toString());
            }
        }
        return result;
    }

    /**
     * Stage 5 tick-scheduler architecture, Part 4 (docs/LOCAL_TICK_STAGE4.md, "Stage 5
     * tick-scheduler architecture — DECIDED"). Acquires the {@code chunkLock} of every
     * region in {@code primary} PLUS every region directly adjacent to any of them (
     * {@link WorldGrid#getAdjacentRegions}) — whose adjacency bookkeeping the BSP
     * mutation could affect — in ascending region-ID order (same deadlock-avoidance
     * rule the border-band cascade guard in {@code NestworldRegionSystem} uses), with a
     * bounded timeout. On timeout: does NOT run {@code body} — returns {@code null},
     * same as every other "can't split/merge right now" case these methods already
     * return null for; the split/merge heuristic re-evaluates every tick, so this is
     * retried automatically, not lost.
     *
     * <p>Under today's still-barrier-synchronized model this is always uncontended
     * (every region thread is already parked when {@code applyPending()} runs); becomes
     * load-bearing only once regions go free-running (Part 5).
     */
    private <T> T nestworldWithRegionLocks(java.util.Collection<WorldRegion> primary,
            java.util.function.Supplier<T> body) {
        return nestworldWithRegionLocks(primary, body, null);
    }

    /** See the 2-arg overload -- {@code timedOutFlag}, if non-null, is set to {@code true} when
     *  this call returns {@code null} specifically because the lock guard timed out (as opposed
     *  to {@code body} itself returning null for an unrelated reason) -- 2026-08-28 split/merge
     *  event-log instrumentation needs to distinguish the two. */
    private <T> T nestworldWithRegionLocks(java.util.Collection<WorldRegion> primary,
            java.util.function.Supplier<T> body, boolean[] timedOutFlag) {
        WorldGrid grid = tree.getGrid();
        java.util.TreeSet<WorldRegion> toLock = new java.util.TreeSet<>(
                java.util.Comparator.comparingInt(WorldRegion::getId));
        toLock.addAll(primary);
        for (WorldRegion r : primary) toLock.addAll(grid.getAdjacentRegions(r));
        java.util.List<WorldRegion> locked = new java.util.ArrayList<>(toLock.size());
        java.util.List<Long> stamps = new java.util.ArrayList<>(toLock.size());
        long deadline = System.nanoTime() + NestworldTuning.CASCADE_LOCK_TIMEOUT_NANOS;
        boolean diag = NestworldTuning.PLAYER_INTERACTION_REGION_EXECUTION && toLock.stream().anyMatch(r -> r.getId() == 4);
        try {
            for (WorldRegion r : toLock) {
                long remainingNanos = deadline - System.nanoTime();
                long stamp = 0L;
                if (diag) LOGGER.info("NestWorld DIAG-ID: SPLITMGR_LOCK_WAIT_BEGIN region={} thread={}", r.getId(), Thread.currentThread().getName());
                if (remainingNanos > 0) {
                    try {
                        stamp = r.getChunkLock().tryWriteLock(remainingNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (stamp == 0L) {
                    LOGGER.warn("Split/merge lock guard: timed out locking region {} — skipping this pass, "
                            + "will be retried automatically", r.getId());
                    if (diag) LOGGER.info("NestWorld DIAG-ID: SPLITMGR_LOCK_TIMEOUT region={} thread={}", r.getId(), Thread.currentThread().getName());
                    if (timedOutFlag != null) timedOutFlag[0] = true;
                    return null;
                }
                if (diag) LOGGER.info("NestWorld DIAG-ID: SPLITMGR_LOCK_ACQUIRED region={} thread={}", r.getId(), Thread.currentThread().getName());
                locked.add(r);
                stamps.add(stamp);
            }
            return body.get();
        } finally {
            for (int i = locked.size() - 1; i >= 0; i--) {
                locked.get(i).getChunkLock().unlockWrite(stamps.get(i));
                if (diag) LOGGER.info("NestWorld DIAG-ID: SPLITMGR_LOCK_RELEASED region={} thread={}", locked.get(i).getId(), Thread.currentThread().getName());
            }
        }
    }

    /**
     * Chunk coordinate (on the region's preferred split axis) of the median
     * owned entity — the cut that actually halves the region's entity load.
     * Falls back to the spatial midpoint when the region owns no entities.
     */
    private int entityMedianCut(WorldRegion region) {
        java.util.List<Integer> coords = ownedEntityChunkCoords(region, region.preferredSplitAxis());
        if (coords.isEmpty()) return Integer.MIN_VALUE; // spatial midpoint
        return coords.get(coords.size() / 2);
    }

    /** Sorted chunk coordinates (on the split axis) of the region's owned entities. */
    private java.util.List<Integer> ownedEntityChunkCoords(WorldRegion region, SplitAxis axis) {
        net.minecraft.server.level.ServerLevel level = pool.getLevel();
        java.util.ArrayList<Integer> coords = new java.util.ArrayList<>();
        for (java.util.UUID id : region.getOwnedEntityIds()) {
            net.minecraft.world.entity.Entity entity = level.getEntity(id);
            if (entity == null) continue;
            net.minecraft.core.BlockPos pos = entity.blockPosition();
            coords.add((axis == SplitAxis.X ? pos.getX() : pos.getZ()) >> 4);
        }
        java.util.Collections.sort(coords);
        return coords;
    }

    /** Share of region load tolerated inside the cut line's border band. */
    private static final double MAX_CUT_BAND_SHARE = 0.25;
    /** Single source of truth: {@link NestworldTuning#BORDER_BAND_CHUNKS}, shared with
     *  NestworldRegionSystem's routing (previously duplicated with a "must mirror" comment). */
    private static final int BORDER_BAND_CHUNKS = NestworldTuning.BORDER_BAND_CHUNKS;
    /** Sentinel: region has no profileable load, cut at the spatial midpoint. */
    static final int SPATIAL_MIDPOINT = Integer.MIN_VALUE;

    /**
     * Builds the region's weighted load histogram on its preferred split axis
     * and asks {@link #scoreCut} for a line. The histogram combines two load
     * sources so the scorer sees the whole picture, not just mobs:
     * <ul>
     *   <li>each owned entity contributes weight 1 at its chunk column;</li>
     *   <li>block-tick heat (scheduled/fluid/BE ticks — redstone and fluid
     *       machines that carry no entities) contributes
     *       {@link NestworldTuning#CUT_HEAT_WEIGHT} per unit.</li>
     * </ul>
     * Without the heat term a redstone machine is invisible and the scorer
     * leaves its hot column in a border band (serial on main).
     *
     * @return cut chunk coordinate; {@link #SPATIAL_MIDPOINT} when the region
     *         has no profileable load; null when no line gives both children a
     *         fair share without slicing a cluster or a hot block-tick column
     *         through a band — the region stays whole (the per-tick budget
     *         contains it instead).
     */
    private CutChoice loadAwareCut(WorldRegion region) {
        SplitAxis pref = region.preferredSplitAxis();
        SplitAxis perp = pref == SplitAxis.X ? SplitAxis.Z : SplitAxis.X;

        ScoredCut sp = scoreAxis(region, pref);
        // Unprofiled (empty region, or load below GUARD_MIN_LOAD): keep the
        // weighted-median cut on the preferred axis and let the per-tick budget
        // contain whatever little cost there is. Total load is axis-independent,
        // so the perpendicular axis is unprofiled too — no point scoring it.
        if (sp != null && !sp.profiled) return new CutChoice(pref, sp.cut);

        // Both axes are profiled (or vetoed). Score the perpendicular axis too
        // when it has room to cut, then take whichever valid line swallows the
        // least load into its border band. A redstone/fluid machine elongated
        // along the long axis often has no clean line there but a quiet gap
        // across its short axis — single-axis scoring left its edge column in a
        // band (serial on main); cross-axis scoring routes it into an interior.
        ScoredCut se = axisSplittable(region, perp) ? scoreAxis(region, perp) : null;

        CutChoice best = null;
        double bestBand = Double.MAX_VALUE;
        if (sp != null && sp.profiled)            { best = new CutChoice(pref, sp.cut); bestBand = sp.band; }
        if (se != null && se.profiled && se.band < bestBand) {
            best = new CutChoice(perp, se.cut);   bestBand = se.band;
        }
        return best; // null → no axis separates the load; region stays whole
    }

    /** True when {@code axis} spans more than one chunk in this region (room to cut). */
    private static boolean axisSplittable(WorldRegion r, SplitAxis axis) {
        return axis == SplitAxis.X ? r.getMaxChunkX() > r.getMinChunkX()
                                   : r.getMaxChunkZ() > r.getMinChunkZ();
    }

    /** Builds {@code region}'s weighted load histograms on {@code axis} and scores it. */
    private ScoredCut scoreAxis(WorldRegion region, SplitAxis axis) {
        int min = axis == SplitAxis.X ? region.getMinChunkX() : region.getMinChunkZ();
        int max = axis == SplitAxis.X ? region.getMaxChunkX() : region.getMaxChunkZ();

        // Entity load decides WHERE to cut (balance the crowd); block-tick heat
        // decides the band VETO — only block/BE/scheduled ticks in a border band
        // run serially on main, so a hot column in a band is the thing to avoid.
        // Entities in a band still tick on the region thread, so they must NOT
        // contribute to the veto (else a uniform crowd, which has ~equal entities
        // around every line, would never split).
        java.util.TreeMap<Integer, Double> combined = new java.util.TreeMap<>();
        for (int c : ownedEntityChunkCoords(region, axis)) {
            combined.merge(c, 1.0, Double::sum);
        }
        // Full-picture heat (all sources, including cascade-safe/pinned BEs) still informs
        // the position-balancing histogram — it is real load and should influence WHERE to
        // cut. Only the veto-only channel (border-band-relevant sources) feeds scoreCut's
        // stay-whole veto, so a dense cluster of operator-asserted cascade-safe machines no
        // longer blocks a split it doesn't actually need to avoid.
        java.util.TreeMap<Integer, Double> heat = new java.util.TreeMap<>();
        blockTickHeat.addAxisHeat(region, axis, NestworldTuning.CUT_HEAT_WEIGHT, heat);
        for (java.util.Map.Entry<Integer, Double> e : heat.entrySet()) {
            combined.merge(e.getKey(), e.getValue(), Double::sum);
        }
        java.util.TreeMap<Integer, Double> vetoHeat = new java.util.TreeMap<>();
        blockTickHeat.addAxisHeatVetoOnly(region, axis, NestworldTuning.CUT_HEAT_WEIGHT, vetoHeat);
        return scoreCut(min, max, combined, vetoHeat);
    }

    /** Which axis to cut on, and the last chunk coordinate kept by child A. */
    static final class CutChoice {
        final SplitAxis axis;
        final int cut;
        CutChoice(SplitAxis axis, int cut) { this.axis = axis; this.cut = cut; }
    }

    /**
     * The outcome of scoring one axis: the chosen cut coordinate and how much
     * load its 2×band would swallow, so {@link #loadAwareCut} can compare the
     * two axes. {@code profiled} is false for the empty/below-guard cases where
     * {@code band} is not meaningful (and is the same on both axes anyway).
     */
    static final class ScoredCut {
        final int cut;          // chunk coord on the scored axis, or SPATIAL_MIDPOINT
        final double band;      // load inside the cut's 2×band; NaN when unprofiled
        final boolean profiled;
        ScoredCut(int cut, double band, boolean profiled) {
            this.cut = cut; this.band = band; this.profiled = profiled;
        }
    }

    /**
     * Pure cut scorer over a coord→weight load histogram on one axis,
     * bounded to chunk coordinates [{@code min}, {@code max}] (max inclusive).
     * Extracted from {@link #loadAwareCut} so it can be exercised in isolation
     * by {@link #selfTest()} without a live world.
     *
     * <p>A pure median cut lands on the densest cluster (a lag machine IS its
     * region's median) and everything within a region edge's border band ticks
     * serially on main — so a median split drags the very hotspot it targets
     * out of parallel execution. Instead, candidate lines (populated columns
     * and the gaps between them) are scored by how much load their 2×band would
     * swallow; the quietest line that still gives both children at least
     * {@link #MIN_SPLIT_SEPARATION_SHARE} wins, ties broken toward the weighted
     * median. Only block-tick <em>heat</em> counts toward a band's score and the
     * stay-whole veto — entities in a band still tick on the region thread, so a
     * dense entity crowd splits at its median; only a redstone/fluid machine that
     * no line separates (more than {@link #MAX_CUT_BAND_SHARE} of the heat in the
     * best line's band) keeps the region whole.
     */
    static ScoredCut scoreCut(int min, int max,
                              java.util.SortedMap<Integer, Double> combined,
                              java.util.SortedMap<Integer, Double> heat) {
        if (combined.isEmpty()) return new ScoredCut(SPATIAL_MIDPOINT, Double.NaN, false);

        int m = combined.size();
        int[] coord = new int[m];
        double[] w = new double[m];
        double total = 0;
        int i = 0;
        for (java.util.Map.Entry<Integer, Double> e : combined.entrySet()) {
            coord[i] = e.getKey();
            w[i] = e.getValue();
            total += w[i];
            i++;
        }

        // Heat-only columns: the band veto must consider only block-tick load,
        // since that is the only work a border band forces onto the main thread.
        int mh = heat.size();
        int[] hCoord = new int[mh];
        double[] hW = new double[mh];
        double totalHeat = 0;
        int j = 0;
        for (java.util.Map.Entry<Integer, Double> e : heat.entrySet()) {
            hCoord[j] = e.getKey();
            hW[j] = e.getValue();
            totalHeat += hW[j];
            j++;
        }

        int median = clampCut(weightedMedian(coord, w, total), min, max);
        // Too little load to profile: keep the weighted-median cut (a low-cost
        // region is still allowed to split, the budget contains any hotspot).
        if (total < GUARD_MIN_LOAD) return new ScoredCut(median, Double.NaN, false);

        java.util.TreeSet<Integer> candidates = new java.util.TreeSet<>();
        for (int k = 0; k < m; k++) {
            candidates.add(coord[k]);
            if (k + 1 < m) {
                int gap = coord[k + 1] - coord[k];
                if (gap > 1) candidates.add(coord[k] + gap / 2); // gap midpoint
            }
        }

        // Pick the line whose 2×band swallows the least block-tick HEAT (the only
        // serial-on-main load); ties broken toward the weighted median so a pure
        // entity crowd — heat band 0 on every line — splits right at its median.
        Integer best = null;
        double bestHeatBand = Double.MAX_VALUE;
        for (int raw : candidates) {
            int cut = clampCut(raw, min, max);
            double toA = weightAtMost(coord, w, cut);
            if (Math.min(toA, total - toA) < total * MIN_SPLIT_SEPARATION_SHARE) continue;
            double heatBand = weightAtMost(hCoord, hW, cut + BORDER_BAND_CHUNKS)
                            - weightAtMost(hCoord, hW, cut - BORDER_BAND_CHUNKS);
            if (heatBand < bestHeatBand
                    || (heatBand == bestHeatBand && best != null
                        && Math.abs(cut - median) < Math.abs(best - median))) {
                bestHeatBand = heatBand;
                best = cut;
            }
        }
        // Stay whole only when a hot block-tick column is unavoidable in a band
        // (a redstone/fluid machine that no line cleanly separates). A dense
        // entity crowd has totalHeat 0 → bestHeatBand 0 → never vetoed here.
        if (best == null || bestHeatBand > totalHeat * MAX_CUT_BAND_SHARE) return null;
        return new ScoredCut(best, bestHeatBand, true);
    }

    private static int clampCut(int c, int min, int max) {
        return Math.max(min, Math.min(c, max - 1));
    }

    /** Smallest column coordinate whose cumulative weight reaches half the total. */
    private static int weightedMedian(int[] coord, double[] w, double total) {
        double half = total / 2.0, run = 0;
        for (int i = 0; i < coord.length; i++) {
            run += w[i];
            if (run >= half) return coord[i];
        }
        return coord[coord.length - 1];
    }

    /** Sum of weights at columns with coordinate <= c (coord ascending). */
    private static double weightAtMost(int[] coord, double[] w, int c) {
        double sum = 0;
        for (int i = 0; i < coord.length && coord[i] <= c; i++) sum += w[i];
        return sum;
    }

    /**
     * True when some cut line gives each child a meaningful share of the
     * entity load without slicing through a cluster (see loadAwareCut).
     */
    private boolean splitWouldSeparateLoad(WorldRegion region) {
        return loadAwareCut(region) != null;
    }

    // -----------------------------------------------------------------------
    // Deterministic self-test of the pure cut scorer (NESTWORLD_CUT_TEST=1).
    // Runs headless at startup with no world; verifies the scoring logic that
    // is otherwise hard to provoke without live redstone near a player.
    // -----------------------------------------------------------------------

    /** Builds a column→weight histogram from {coord, weight, coord, weight, ...}. */
    private static java.util.TreeMap<Integer, Double> hist(double... cw) {
        java.util.TreeMap<Integer, Double> h = new java.util.TreeMap<>();
        for (int i = 0; i < cw.length; i += 2) h.merge((int) cw[i], cw[i + 1], Double::sum);
        return h;
    }

    public static boolean selfTest() {
        boolean ok = true;

        // Empty region → spatial midpoint sentinel.
        ScoredCut empty = scoreCut(0, 24, hist(), hist());
        ok &= check("empty→midpoint", empty != null && empty.cut == SPATIAL_MIDPOINT && !empty.profiled);

        // Two entity clusters (no heat) with a gap: cut separates them; the
        // heat band is 0 (no block ticks anywhere).
        java.util.TreeMap<Integer, Double> twoClusters = new java.util.TreeMap<>();
        for (int c = 0; c <= 4; c++) twoClusters.merge(c, 20.0, Double::sum);
        for (int c = 20; c <= 24; c++) twoClusters.merge(c, 20.0, Double::sum);
        ScoredCut gapCut = scoreCut(0, 24, twoClusters, hist());
        ok &= check("gap: cut found", gapCut != null && gapCut.profiled);
        // No heat anywhere → cut lands at the weighted median (inner edge of the
        // first cluster) and separates the two clusters fairly; band heat is 0.
        ok &= check("gap: separates clusters", gapCut != null && gapCut.cut >= 4 && gapCut.cut <= 20);
        ok &= check("gap: heat band 0", gapCut != null && gapCut.band == 0.0);

        // THE FIX: a dense uniform entity crowd (no heat) across 0..20 — every
        // line has ~equal entities in its band, which previously tripped the
        // band veto and left the region whole. With heat-only veto it now splits
        // near its median.
        java.util.TreeMap<Integer, Double> crowd = new java.util.TreeMap<>();
        for (int c = 0; c <= 20; c++) crowd.merge(c, 20.0, Double::sum);
        ScoredCut crowdCut = scoreCut(0, 20, crowd, hist());
        ok &= check("entity crowd: splits (heat-only veto)", crowdCut != null && crowdCut.profiled);
        ok &= check("entity crowd: cut near median",
                crowdCut != null && crowdCut.cut >= 7 && crowdCut.cut <= 13);

        // Single dense entity column: no fair cut exists (separation), the region
        // stays whole regardless of heat.
        ok &= check("point-hotspot→veto", scoreCut(0, 20, hist(10, 200.0), hist()) == null);

        // A block-tick machine (heat column 15, weight 100) plus entities in
        // columns 0..9: the cut must route the machine into a child interior,
        // never leaving it inside a band. Cut 12 puts col 15 (>12+2) interior.
        java.util.TreeMap<Integer, Double> mCombined = new java.util.TreeMap<>();
        for (int c = 0; c <= 9; c++) mCombined.merge(c, 5.0, Double::sum);
        mCombined.merge(15, 100.0, Double::sum);
        ScoredCut mCut = scoreCut(0, 30, mCombined, hist(15, 100.0));
        ok &= check("machine: cut found", mCut != null);
        ok &= check("machine: machine column out of band",
                mCut != null && Math.abs(15 - mCut.cut) > BORDER_BAND_CHUNKS);

        // A single inseparable hot heat column (a machine projected onto its long
        // axis): no fair cut, vetoed. Across the short axis the same machine
        // shows a quiet entity gap that splits cleanly (loadAwareCut picks it).
        ok &= check("heat hotspot→veto", scoreCut(0, 30, hist(15, 200.0), hist(15, 200.0)) == null);

        // Cascade-safe heat (E7 border-band fix): a dense heat cluster spread over several
        // adjacent columns (cols 5-9) has no candidate cut whose band avoids most of it — same
        // "no cut line separates load" shape as a real dense industrial cluster. When that heat
        // is counted toward the veto (as any ordinary block-tick source is), the split is
        // correctly refused. When the SAME load is excluded from the veto-only channel (as if
        // every source were operator-marked cascade-safe) while still informing cut position via
        // `combined`, a cut must be found instead — proving BlockTickHeat's vetoCounts/addAxisHeatVetoOnly
        // separation actually changes the outcome, not just the accounting.
        java.util.TreeMap<Integer, Double> denseHeat = new java.util.TreeMap<>();
        for (int c = 5; c <= 9; c++) denseHeat.merge(c, 40.0, Double::sum);
        ScoredCut vetoedByAllHeat = scoreCut(0, 20, denseHeat, denseHeat);
        ok &= check("cascade-safe: dense cluster vetoed when all heat counts", vetoedByAllHeat == null);
        ScoredCut notVetoedWhenSafe = scoreCut(0, 20, denseHeat, hist());
        ok &= check("cascade-safe: cut found when heat excluded from veto",
                notVetoedWhenSafe != null && notVetoedWhenSafe.profiled);

        java.util.TreeMap<Integer, Double> shortAxis = new java.util.TreeMap<>();
        for (int c = 0; c <= 4; c++) shortAxis.merge(c, 50.0, Double::sum);
        for (int c = 20; c <= 24; c++) shortAxis.merge(c, 50.0, Double::sum);
        ScoredCut perp = scoreCut(0, 24, shortAxis, hist());
        ok &= check("cross-axis: short axis valid", perp != null && perp.profiled);

        LOGGER.info("Cut scorer self-test: {}", ok ? "PASS" : "FAIL");
        return ok;
    }

    private static boolean check(String name, boolean cond) {
        if (!cond) LOGGER.error("Cut scorer self-test FAILED: {}", name);
        return cond;
    }

    // Per-region rate limit: a single shared timestamp would let one region's log call
    // suppress every other region's for the next 30s (observed live — a chronically-vetoed
    // region masked a second one that was ALSO stuck, with no way to tell from the log alone).
    private final java.util.Map<WorldRegion, Long> lastGuardLogNanos = new java.util.WeakHashMap<>();
    private final java.util.Map<WorldRegion, Long> lastSuppressedLogNanos = new java.util.WeakHashMap<>();
    private long suppressedAutoSplits;

    public long suppressedAutoSplits() {
        return suppressedAutoSplits;
    }

    /** Stage 1 shadow scoring hook — measurement only; any failure is logged and ignored. */
    /** Returns today's scorer line computed for the shadow (null when none / no observer), so the enforce path can
     *  reuse it in the same evaluation instead of computing loadAwareCut a second time (same tick, same inputs). */
    private CutChoice[] nestworldShadow(WorldRegion region, String reason) {
        SplitObserver obs = splitObserver;
        if (obs == null) return null;
        try {
            CutChoice c = loadAwareCut(region);
            obs.wantsSplit(region, reason, c == null ? null : c.axis, c == null ? null : c.cut);
            return new CutChoice[]{c};
        } catch (Throwable t) {
            LOGGER.warn("split-guard shadow failed (ignored, split unaffected): {}", t.toString());
            return null;
        }
    }

    private void logSuppressedAutoSplit(WorldRegion region, double costMs, double p95Ms) {
        suppressedAutoSplits++;
        long now = System.nanoTime();
        Long last = lastSuppressedLogNanos.get(region);
        if (last != null && now - last < 60_000_000_000L) return;
        lastSuppressedLogNanos.put(region, now);
        LOGGER.info("AUTO_SPLIT_SUPPRESSED {} (autoSplit=false): would have split, avg {} ms p95 {} ms ({} suppressed so far)",
                region, String.format("%.1f", costMs), String.format("%.1f", p95Ms), suppressedAutoSplits);
    }

    private void logSkippedSplit(WorldRegion region) {
        long now = System.nanoTime();
        Long last = lastGuardLogNanos.get(region);
        if (last != null && now - last < 30_000_000_000L) return; // at most every 30 s, per region
        lastGuardLogNanos.put(region, now);
        LOGGER.info("Split of {} skipped: no cut line separates load without slicing a cluster "
                        + "({} entities, heat {}; hottest {})",
                region, region.getOwnedEntityIds().size(),
                String.format("%.1f", blockTickHeat.totalInRegion(region)),
                blockTickHeat.hotspotSummary(region, 3));
    }

    /**
     * Merges two sibling regions into one, migrating threads and entity ownership.
     * Returns the merged region, or null if the two are not tree siblings.
     */
    public WorldRegion doMerge(WorldRegion a, WorldRegion b) {
        return doMerge(a, b, "manual");
    }

    /** See {@link #doMerge(WorldRegion, WorldRegion)} -- {@code reason} is purely for {@link
     *  SplitMergeEventLog} visibility (2026-08-28 split/merge thrash investigation), never
     *  affects behavior. */
    public WorldRegion doMerge(WorldRegion a, WorldRegion b, String reason) {
        double avgTickMsA = a.getAvgTickMs();
        double avgTickMsB = b.getAvgTickMs();
        int aId = a.getId();
        int bId = b.getId();
        int entityCount = a.getOwnedEntityIds().size() + b.getOwnedEntityIds().size();
        long opStart = System.nanoTime();
        boolean[] lockTimedOut = {false};
        java.util.List<RegionThread> retiredWorkers = new java.util.ArrayList<>(2);
        WorldRegion result = nestworldWithRegionLocks(java.util.List.of(a, b), () -> {
            WorldRegion merged = tree.merge(a, b);
            if (merged == null) return null;

            // CORE-MAILBOX-MERGE-001 (fix-spec C2): same order as doSplit, for both retirees.
            a.nestworldMarkRetired();
            b.nestworldMarkRetired();
            retiredWorkers.addAll(pool.remove(a));
            retiredWorkers.addAll(pool.remove(b));
            a.nestworldDrainOnRetire();
            b.nestworldDrainOnRetire();
            pool.spawn(merged);

            for (java.util.UUID uuid : a.getOwnedEntityIds()) merged.addEntity(uuid);
            for (java.util.UUID uuid : b.getOwnedEntityIds()) merged.addEntity(uuid);

            LOGGER.info("Merged [{}, {}] -> {}  (costs were {} ms, {} ms)",
                    a, b, merged, String.format("%.1f", a.getAvgTickMs()), String.format("%.1f", b.getAvgTickMs()));
            return merged;
        }, lockTimedOut);
        MailboxLifecycle.awaitWorkerExit(retiredWorkers);
        SplitMergeEventLog.recordMerge(aId, bId, result != null ? result.getId() : -1, reason,
                avgTickMsA, avgTickMsB, entityCount, System.nanoTime() - opStart, lockTimedOut[0], result != null);
        return result;
    }
}
