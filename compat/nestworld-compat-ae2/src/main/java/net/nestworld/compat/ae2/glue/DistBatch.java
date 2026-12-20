package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGridServiceProvider;
import appeng.me.Grid;
import appeng.me.service.TickManagerService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.world.level.Level;

/**
 * AE2-CUBEWARPER-PERF-001 item 1 (APPFLUX-COALESCE, model A only; kill switch
 * {@code -Dnestworld.compatAe2.appFluxCoalesce=false}). AppliedFlux's {@code EnergyDistributeService.onLevelEndTick} ignores
 * its level and runs every active distributor once per loaded level per tick (~90 on Cube Warper); in model A each call was
 * one synchronous MAIN round trip from the worker ({@code AppFluxDistributeMainServiceMixin}).
 *
 * <p>Two halves, together "the same calls in the same order, fewer hand-offs":
 * <ol>
 * <li>MAIN ({@link GridWorker#submitLevelEnd}): owned END phases are not handed to the domain one by one; consecutive ones
 *     (nothing else submitted to the domain in between, and no level with claimed positions ticking in between — the only
 *     place Core submits diverted owned BE ticks) are handed over as ONE job that runs them in the original order. The
 *     domain is a single FIFO thread, so the worker executes exactly the same sequence of phases; only the hand-over is
 *     later (owned jobs never gate MAIN).</li>
 * <li>Worker (this class), inside such a combined job: a distribution call is recorded instead of hopping to MAIN when
 *     nothing of the grid runs after it in its phase; the worker keeps P(G) of every grid with recorded calls. Before any
 *     later phase that does anything besides distribution ({@link #atPhaseStart}: a TickManager queue for the level, a
 *     queued block callback / tick op / tunnel tax / bus-transit record, any other level-end service), and at the end of
 *     the job, the recorded calls run on MAIN in their original order in ONE serviced call, with MAIN acting for every grid
 *     whose P the parked worker holds ({@link MainService#callBatch}).</li>
 * </ol>
 * Equivalence: between the first recorded call and the flush the worker performs no other operation on any grid (every
 * phase in between was checked to consist of nothing but distribution) and holds P of each grid concerned, so no other
 * thread can touch those grids' storage / energy through P(G) either. The sequence of operations on each grid is therefore
 * identical to the per-call path; foreign threads see the grid's state one batch later, which is the same as a worker that
 * ran these phases slightly later (owned phases are not ordered against MAIN's level ticking — T1). The calls themselves
 * run on MAIN exactly as before (neighbour capabilities stay on their MAIN owner).
 */
public final class DistBatch {
    private DistBatch() {}

    public static final boolean ON = GridWorker.ENABLED && GridWorker.OWNERSHIP
            && !"false".equals(System.getProperty("nestworld.compatAe2.appFluxCoalesce"));
    static final String DIST_SERVICE = "com.glodblock.github.appflux.common.me.service.EnergyDistributeService";

    static final LongAdder deferred = new LongAdder(), flushes = new LongAdder(), flushedCalls = new LongAdder(),
            flushAtPhase = new LongAdder(), flushAtJobEnd = new LongAdder(), notTail = new LongAdder(),
            callFailures = new LongAdder(), refusedCalls = new LongAdder(), combinedJobs = new LongAdder(), combinedPhases = new LongAdder(),
            maxBatch = new LongAdder();
    static volatile long maxBatchSeen;
    static final java.util.Map<String, LongAdder> NON_QUIET = new java.util.concurrent.ConcurrentHashMap<>();

    private record Entry(Grid grid, IGridServiceProvider service, Level level) {}

    /** Worker only: the combined job being executed. */
    private static final class Ctx {
        final ArrayList<Entry> pending = new ArrayList<>();
        final ArrayList<Grid> retained = new ArrayList<>();
        Level level;          // level of the END sub-phase being run
        Grid quietGrid;       // the sub-phase's grid when its outer start found it distribution-only
        boolean started;      // the sub-phase's own outer phase has started (a later outer start is nested work)
        boolean start;        // the sub-phase is a level START phase (overlapStart), else a level END phase
    }
    private static final ThreadLocal<Ctx> CTX = new ThreadLocal<>();

    /** Worker: run the END sub-phases of one combined job in order; recorded calls are flushed before returning. */
    static void runCombined(List<Level> levels, List<Boolean> starts, List<Runnable> bodies) {
        Ctx c = new Ctx();
        CTX.set(c);
        combinedJobs.increment();
        combinedPhases.add(bodies.size());
        Throwable first = null;
        try {
            for (int i = 0; i < bodies.size(); i++) {
                c.level = levels.get(i);
                c.start = starts.get(i);
                c.quietGrid = null;
                c.started = false;
                try {
                    bodies.get(i).run();
                } catch (Throwable t) {
                    // a failing sub-phase is what a failing single job was: logged by Core once (rethrown below); the
                    // following phases still run, as the following jobs did
                    if (first == null) first = t; else first.addSuppressed(t);
                }
            }
        } finally {
            c.level = null;
            c.quietGrid = null;
            try {
                if (!c.pending.isEmpty()) { flushAtJobEnd.increment(); flush(c, null); }
            } finally {
                releaseRetained(c);
                CTX.remove();
            }
        }
        if (first instanceof RuntimeException re) throw re;
        if (first instanceof Error er) throw er;
        if (first != null) throw new IllegalStateException(first);
    }

    /**
     * Worker, AppFlux distribution wrapper: record instead of calling MAIN now? True ⇒ recorded (the caller returns).
     * Only inside a combined job, inside the END sub-phase's own phase on this thread, and only if nothing of the phase
     * runs after the distribution (what ran before it in the phase — drains, device ticks — precedes it either way). From
     * here to the flush the worker does nothing else: every later sub-phase either is distribution-only with nothing queued
     * (its drains are skipped) or flushes first ({@link #atPhaseStart}).
     */
    public static boolean tryDefer(IGridServiceProvider service, Level level) {
        if (!ON) return false;
        Ctx c = CTX.get();
        if (c == null || c.start || level == null || level != c.level) return false;
        Grid g = MainService.CURRENT.get();
        if (g == null || !c.started || !GridPhaseGate.holds(g) || GridPhaseGate.phaseOwner(g) != Thread.currentThread()
                || Ae2Compat.KERNEL.inSection()) return false;
        if (!isTail(g, service, level)) { notTail.increment(); return false; }
        if (!c.retained.contains(g)) {
            ReentrantLock p = ((NwGrid) g).nw$p();
            p.lock();                       // reentrant: the phase holds it; this hold outlives the phase until the flush
            PLocks.acquired();
            c.retained.add(g);
        }
        c.pending.add(new Entry(g, service, level));
        deferred.increment();
        return true;
    }

    /** Every level-end service after {@code service} in the grid's order is a TickManager without a queue for the level. */
    private static boolean isTail(Grid g, IGridServiceProvider service, Level level) {
        Object[] svcs = ((NwGrid) g).nw$levelEndServices();
        boolean after = false;
        for (Object s : svcs) {
            if (after) {
                if (!(s instanceof TickManagerService tm) || ((NwTickManager) tm).nw$hasLevelQueue(level)) return false;
            } else if (s == service) {
                after = true;
            }
        }
        return after;
    }

    /**
     * Any thread, GridPhaseGate.phase outer start (P(g) held, BEFORE the phase-start drains). Outside a combined job: false
     * (the phase runs as always). Inside one: if this END phase consists of distribution only — nothing queued for the grid,
     * no TickManager queue for the level, no other level-end service — return true: the caller then skips the (empty)
     * drains (anything a foreign thread enqueues from now on is delivered at the grid's next phase, as if it arrived after
     * this phase started) and the distribution may be recorded. Otherwise flush the recorded calls first (they precede
     * everything this phase does) and return false.
     */
    public static boolean atPhaseStart(Grid g) {
        Ctx c = CTX.get();
        if (c == null) return false;
        String why = c.started ? "nested phase" : quiet(g, c.level, c.start);
        c.started = true;
        if (why == null) {
            c.quietGrid = g;
            return true;
        }
        if (c.pending.isEmpty()) return false;
        NON_QUIET.computeIfAbsent(why, k -> new LongAdder()).increment();
        flushAtPhase.increment();
        flush(c, g);
        releaseRetained(c);
        return false;
    }

    /** Is the current worker sub-phase of {@code g} the distribution-only one found at its start? */
    public static boolean quietPhase(Grid g) {
        Ctx c = CTX.get();
        return c != null && c.quietGrid == g && g != null;
    }

    /** null ⇔ the END phase of {@code g} for {@code level} consists of distribution only (P(g) held by the caller). */
    private static String quiet(Grid g, Level level, boolean start) {
        if (level == null) return "not a level sub-phase";
        if (OwnedBlockCallbacks.pendingFor(g) > 0) return "block callbacks queued";
        if (DeferredTickOps.hasFor(g)) return "tick ops queued";
        if (P2PLane.hasFor(g)) return "tunnel tax queued";
        if (start) {     // a level START phase: queued work above, else only level-start services (none in AE2 15.4)
            return ((NwGrid) g).nw$levelStartServices().length == 0 ? null : "level-start service";
        }
        if (BusTransit.hasOwnedWork(g)) return "bus transit records";
        for (Object s : ((NwGrid) g).nw$levelEndServices()) {
            if (s instanceof TickManagerService tm) {
                if (((NwTickManager) tm).nw$hasLevelQueue(level)) return "devices tick in this level";
            } else if (!DIST_SERVICE.equals(s.getClass().getName())) {
                return "other level-end service " + s.getClass().getSimpleName();
            }
        }
        return null;
    }

    /** Worker: run the recorded calls on MAIN, in order, in one serviced call; MAIN acts for every grid the worker holds. */
    private static void flush(Ctx c, Grid current) {
        ArrayList<Entry> list = new ArrayList<>(c.pending);
        c.pending.clear();
        ArrayList<Grid> held = new ArrayList<>(c.retained);
        if (current != null && !held.contains(current)) held.add(current);
        flushes.increment();
        flushedCalls.add(list.size());
        if (list.size() > maxBatchSeen) maxBatchSeen = list.size();
        List<Runnable> ops = new ArrayList<>(list.size());
        for (Entry e : list) {
            ops.add(() -> {
                try {
                    e.service.onLevelEndTick(e.level);     // MAIN: the AppFlux wrapper runs the original body directly
                } catch (MainService.Refused r) {
                    MainServicedCounters.refused();
                } catch (Throwable t) {
                    callFailures.increment();
                    if (callFailures.sum() <= 20) Ae2Compat.LOG.error("[nestworld-compat-ae2] appflux distribute (batched) failed", t);
                }
            });
        }
        try {
            MainService.callBatch("appflux distribute", held, ops);
        } catch (MainService.Refused r) {
            refusedCalls.add(list.size());
            for (int i = 0; i < list.size(); i++) MainServicedCounters.refused();
        }
    }

    /** Release the extra holds taken by {@link #tryDefer} (a running phase keeps its own hold). */
    private static void releaseRetained(Ctx c) {
        for (Grid g : c.retained) {
            PLocks.released();
            ((NwGrid) g).nw$p().unlock();
        }
        c.retained.clear();
    }

    static String status() {
        long f = flushes.sum();
        StringBuilder sb = new StringBuilder("appFluxCoalesce{on=" + ON + " combinedJobs=" + combinedJobs.sum() + " combinedPhases="
                + combinedPhases.sum() + " held=" + GridWorker.heldPhases.sum() + " deferred=" + deferred.sum() + " flushes=" + f
                + " (atPhase=" + flushAtPhase.sum() + " atJobEnd=" + flushAtJobEnd.sum() + ") calls/flush="
                + (f == 0 ? "-" : String.format("%.1f", flushedCalls.sum() / (double) f)) + " maxBatch=" + maxBatchSeen
                + " notTail=" + notTail.sum() + " callFailures(must be 0)=" + callFailures.sum() + " refused(must be 0)=" + refusedCalls.sum() + "}");
        NON_QUIET.forEach((k, v) -> sb.append("\n    flush before: ").append(v.sum()).append("× ").append(k));
        return sb.toString();
    }
}
