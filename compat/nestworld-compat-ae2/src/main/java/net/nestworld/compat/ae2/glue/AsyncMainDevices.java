package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGridNode;
import appeng.api.networking.ticking.TickRateModulation;
import appeng.me.Grid;
import appeng.me.service.TickManagerService;
import appeng.me.service.helpers.TickTracker;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.world.level.Level;
import net.minecraftforge.server.ServerLifecycleHooks;
import net.nestworld.compat.ae2.mixin.TickManagerServiceAccessor;
import net.nestworld.compat.ae2.mixin.TickManagerServiceInvoker;

/**
 * AE2-UNPIN-001 async MAIN device service (owner 2026-11-30: option B, "Так"): a MAIN-serviced device tick
 * ({@link MainServiced}) of a grid run by the AE2 worker no longer parks the worker on a synchronous MAIN call.
 * <ul>
 * <li>worker, inside the grid's tickQueue: the device is due → {@link #defer} queues the tick for MAIN and returns SAME
 *     (AE2 re-queues the tracker with its current rate and lastTick = now); the worker continues with the next device;</li>
 * <li>MAIN, at its own service points ({@link #drainOnMain}, start of every level / server tick): for each queued op it
 *     takes P(G) with tryLock only (never waits for the worker), re-validates the tracker (same tracker, same
 *     generation, grid alive), runs AE2's own {@code unsafeTickingRequest} with {@code currentlyTicking} set exactly as
 *     tickQueue does, then applies AE2's modulation rule to that tracker (remove → new rate → SLEEP or re-add);</li>
 * <li>a device already queued and due again before MAIN ran it is not ticked twice (counted {@code dueWhilePending});</li>
 * <li>an op older than {@link #FORCE_TICKS} server ticks takes P(G) blocking (bounded latency; counted).</li>
 * </ul>
 * Visible difference accepted by the owner: such a device tick runs up to ~1 tick later than in stock AE2. Items, crafting
 * logic and the device's own code are AE2's (it runs unchanged, on MAIN, with its pinned neighbours).
 */
public final class AsyncMainDevices {
    private AsyncMainDevices() {}

    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.asyncMainService");
    static final int FORCE_TICKS = Integer.getInteger("nestworld.compatAe2.asyncMainForceTicks", 3);

    private record Op(Grid grid, TickManagerService tm, TickTracker tt, long gen, int diff, int enqTick) {}

    private static final ConcurrentLinkedQueue<Op> QUEUE = new ConcurrentLinkedQueue<>();
    private static final Set<TickTracker> PENDING = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    /** MAIN: the grid whose deferred device tick MAIN is running right now (MAIN holds its P). */
    private static Grid running;

    static final LongAdder deferred = new LongAdder(), ran = new LongAdder(), dueWhilePending = new LongAdder(),
            contended = new LongAdder(), forced = new LongAdder(), stale = new LongAdder(), failures = new LongAdder(),
            latencyTicks = new LongAdder(), mainNs = new LongAdder(), asyncTopology = new LongAdder();
    private static int maxLatency;

    /** MAIN: inside any deferred device tick (MAIN holds that grid's P). */
    static boolean inRun() {
        return running != null && Ae2Compat.onMainThread();
    }

    /** MAIN: is MAIN running a deferred device tick of {@code g} (MAIN holds P(G))? */
    public static boolean runningFor(Grid g) {
        return g != null && running == g && Ae2Compat.onMainThread();
    }

    /** Worker, in tickQueue: queue the due device tick for MAIN. Always returns the modulation for AE2's loop (SAME). */
    public static TickRateModulation defer(Grid grid, TickManagerService tm, TickTracker tt, int diff) {
        if (!PENDING.add(tt)) {
            dueWhilePending.increment();
            return TickRateModulation.SAME;
        }
        var srv = ServerLifecycleHooks.getCurrentServer();
        QUEUE.add(new Op(grid, tm, tt, ((NwTickTracker) tt).nw$gen(), diff, srv == null ? 0 : srv.getTickCount()));
        deferred.increment();
        return TickRateModulation.SAME;
    }

    /** MAIN, outside any kernel section and holding no P: run every queued device tick whose grid is free. */
    public static void drainOnMain() {
        if (QUEUE.isEmpty() || !Ae2Compat.onMainThread() || Ae2Compat.KERNEL.inSection() || PLocks.holdsAny()) return;
        var srv = ServerLifecycleHooks.getCurrentServer();
        int now = srv == null ? 0 : srv.getTickCount();
        int n = QUEUE.size();
        RuntimeException firstFailure = null;
        for (int i = 0; i < n; i++) {
            Op op = QUEUE.poll();
            if (op == null) break;
            ReentrantLock p = ((NwGrid) op.grid).nw$p();
            boolean force = now - op.enqTick >= FORCE_TICKS;
            if (force) {
                forced.increment();
                MainService.lockOnMain(op.grid, p);
            } else if (!p.tryLock()) {
                contended.increment();
                QUEUE.add(op);              // grid busy (worker phase): MAIN never waits — next service point
                continue;
            }
            PLocks.acquired();
            long t0 = System.nanoTime();
            try {
                run(op);
            } catch (RuntimeException e) {
                failures.increment();
                if (firstFailure == null) firstFailure = e;
            } finally {
                PENDING.remove(op.tt);
                PLocks.released();
                p.unlock();
                mainNs.add(System.nanoTime() - t0);
                int lat = now - op.enqTick;
                latencyTicks.add(lat);
                if (lat > maxLatency) maxLatency = lat;
            }
        }
        if (firstFailure != null) throw firstFailure;   // AE2 semantics: a crashing device tick propagates (tick skip)
    }

    private static void run(Op op) {
        TickTracker tt = op.tt;
        IGridNode node = tt.getNode();
        var acc = (TickManagerServiceAccessor) op.tm;
        boolean alive = op.grid.getPivot() != null && node.getGrid() == op.grid;
        if (!alive || acc.nw$awake().get(node) != tt || ((NwTickTracker) tt).nw$gen() != op.gen) {
            stale.increment();          // removed / re-registered / slept meanwhile: AE2 would not tick this tracker now
            return;
        }
        NwGrid n = (NwGrid) op.grid;
        n.nw$phaseDepth(n.nw$phaseDepth() + 1);
        running = op.grid;
        TickRateModulation mod;
        IGridNode prev = acc.nw$currentlyTicking();
        try {
            acc.nw$setCurrentlyTicking(node);
            try {
                mod = ((TickManagerServiceInvoker) op.tm).nw$unsafeTickingRequest(tt, op.diff);
            } finally {
                acc.nw$setCurrentlyTicking(prev);
            }
            apply(op.tm, acc, tt, node, mod);
            ran.increment();
        } finally {
            running = null;
            n.nw$phaseDepth(n.nw$phaseDepth() - 1);
        }
    }

    /** AE2 15.4 tickQueue modulation rule, applied to the tracker that the loop already re-queued with SAME. */
    private static void apply(TickManagerService tm, TickManagerServiceAccessor acc, TickTracker tt, IGridNode node, TickRateModulation mod) {
        if (acc.nw$awake().get(node) != tt) return;            // the device slept / was removed inside its own tick
        Level level = node.getLevel();
        PriorityQueue<TickTracker> queue = level == null ? null : acc.nw$upcomingTicks().get(level);
        boolean queued = queue != null && queue.remove(tt);
        int rate = switch (mod) {
            case URGENT -> tt.getRequest().minTickRate();
            case FASTER -> tt.getCurrentRate() - 2;
            case IDLE, SLEEP -> tt.getRequest().maxTickRate();
            case SLOWER -> tt.getCurrentRate() + 1;
            case SAME -> tt.getCurrentRate();
        };
        tt.setCurrentRate(rate);
        if (mod == TickRateModulation.SLEEP) {
            tm.sleepDevice(node);
        } else if (queued && acc.nw$awake().containsKey(node)) {
            queue.add(tt);
        }
    }

    static String status() {
        long r = ran.sum();
        return "asyncMainService{on=" + ON + " deferred=" + deferred.sum() + " ran=" + r + " queued=" + QUEUE.size()
                + " pending=" + PENDING.size() + " dueWhilePending=" + dueWhilePending.sum() + " contended=" + contended.sum()
                + " forced=" + forced.sum() + " stale=" + stale.sum() + " failures=" + failures.sum()
                + " meanLatencyTicks=" + (r == 0 ? 0 : String.format("%.2f", latencyTicks.sum() / (double) r)) + " maxLatencyTicks=" + maxLatency
                + " mainMs=" + mainNs.sum() / 1_000_000 + " topologyInRun=" + asyncTopology.sum() + "}";
    }
}
