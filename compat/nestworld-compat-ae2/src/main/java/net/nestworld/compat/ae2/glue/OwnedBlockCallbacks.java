package net.nestworld.compat.ae2.glue;

import appeng.me.Grid;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * AE2-UNPIN-001 BLOCK-CB-SYNC (flag {@code blockCallbackSync}, default OFF; census always on in model A).
 *
 * <p>Stock AE2 runs a cable bus neighbour callback synchronously inside the world change that caused it, so a part flag
 * it sets/clears (storage bus re-scan, formation plane {@code blocked}, bus redstone state, ...) is visible to the very
 * next AE2 operation. HostDomainCallbackDelivery defers BLOCK callbacks of a host that is not in the caller's domain;
 * for a host claimed by a worker-owned grid that means "later, on the worker" — an ordering difference.
 *
 * <p>With the flag, such a callback runs inline on the calling thread under that grid's P(G) — the exclusion every
 * other accessor of the grid's state already uses (ingress, MAIN-serviced devices). Same code, same thread kind as
 * pinned AE2 (MAIN), at the same point of the world change. P(G) is taken with tryLock, or (MAIN holding no other P and
 * no local inventory lock) waiting while servicing the worker's MAIN calls — never a lock-order cycle. A host whose
 * parts belong to more than one grid, or a caller that cannot wait, keeps the deferral (counted).
 */
public final class OwnedBlockCallbacks {
    private OwnedBlockCallbacks() {}

    public static final boolean SYNC = Boolean.getBoolean("nestworld.compatAe2.blockCallbackSync");
    static final LongAdder ownedEmitted = new LongAdder(), syncInline = new LongAdder(), syncWaited = new LongAdder(),
            fallbackDeferred = new LongAdder(), multiGrid = new LongAdder(), deferredOwned = new LongAdder(),
            latencyTicksSum = new LongAdder(), delivered = new LongAdder();
    static final long[] LAT = new long[8];   // delivery latency of deferred owned callbacks in server ticks: 0..6, >=7
    private static final Map<String, LongAdder> LABELS = new ConcurrentHashMap<>();

    /** The single grid of a claimed cable-bus / block host, or null (not claimed / not owned / several grids). */
    static Grid ownedGrid(ServerLevel level, BlockPos pos, BlockEntity host) {
        if (!GridWorker.ENABLED || !GridWorker.ownsPosition(level, pos)) return null;
        Grid g = null;
        if (host instanceof appeng.api.parts.IPartHost ph) {
            for (Direction d : DIRS) {
                var part = ph.getPart(d);
                if (part == null || part.getGridNode() == null) continue;
                if (!(part.getGridNode().getGrid() instanceof Grid pg)) continue;
                if (g == null) g = pg;
                else if (g != pg) { multiGrid.increment(); return null; }
            }
        } else if (host instanceof appeng.api.networking.IInWorldGridNodeHost nh) {
            var n = nh.getGridNode(null);
            if (n != null && n.getGrid() instanceof Grid pg) g = pg;
        }
        return g != null && GridWorker.isOwned(g) ? g : null;
    }

    private static final Direction[] DIRS = { null, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST };

    /** BLOCK callback about to be deferred: true = delivered inline under P(G) (caller returns). */
    static boolean tryInline(ServerLevel level, BlockPos pos, BlockEntity host, String label, Runnable call) {
        Grid g = ownedGrid(level, pos, host);
        if (g == null) return false;
        ownedEmitted.increment();
        LABELS.computeIfAbsent(label, k -> new LongAdder()).increment();
        if (!SYNC) return false;
        ReentrantLock p = ((NwGrid) g).nw$p();
        boolean took;
        if (p.isHeldByCurrentThread()) took = false;
        else if (p.tryLock()) took = true;
        else if (Ae2Compat.onMainThread() && !PLocks.holdsAny() && !ChestGuard.holdsAnyLocal()
                && !(MainService.inService())) {
            MainService.lockOnMain(g, p);
            syncWaited.increment();
            took = true;
        } else {
            fallbackDeferred.increment();
            String why = !Ae2Compat.onMainThread() ? "notMain:" + threadKind() : PLocks.holdsAny() ? "holdsP" : MainService.inService() ? "inService" : "holdsLocalLock";
            WHY.computeIfAbsent(why, k -> new LongAdder()).increment();
            return false;
        }
        if (took) PLocks.acquired();
        try {
            call.run();
            syncInline.increment();
        } finally {
            if (took) { PLocks.released(); p.unlock(); }
        }
        return true;
    }

    private static final Map<String, LongAdder> WHY = new ConcurrentHashMap<>();
    static final LongAdder onTime = new LongAdder(), late = new LongAdder(), emittedDuringPhase = new LongAdder();

    static String threadKind() {
        String n = Thread.currentThread().getName();
        return GridWorker.isWorkerThread() ? "worker" : n.contains("Region") ? "region" : n;
    }

    /** Emission of a deferred owned callback: the grid's phase state at that moment. */
    static long[] emitState(Grid g) {
        long[] ph = GridWorker.phaseState(g);
        if (ph[1] > 0) emittedDuringPhase.increment();
        return ph;
    }

    /** Delivery: late = a phase of the grid STARTED after the emission and before this delivery (stock AE2 would have
     *  applied the callback before that phase's device ticks). */
    static void deliveredOrder(Grid g, long[] atEmit) {
        long[] now = GridWorker.phaseState(g);
        if (now[0] > atEmit[0]) late.increment(); else onTime.increment();
    }

    // ---------------------------------------------------------------- BLOCK-CB-QUEUE (flag blockCallbackQueue)

    /** Deliver a deferred BLOCK callback of an owned grid's host at the START of that grid's next phase (under P(G), before
     *  any device tick of the phase) instead of as an independent domain job that runs after the phase began. */
    public static final boolean QUEUE = Boolean.getBoolean("nestworld.compatAe2.blockCallbackQueue");
    private record Pending(BlockEntity host, BlockPos pos, ServerLevel level, Runnable call, long[] atEmit, int emitTick, String label, String producer) {}
    private static final Map<Grid, java.util.concurrent.ConcurrentLinkedQueue<Pending>> PENDING =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    static final LongAdder staleRemoved = new LongAdder(), staleLifecycle = new LongAdder();
    /** queue delivery latency in server ticks (emit tick → drain tick): 0..14, >=15 */
    static final long[] QLAT = new long[16];
    static volatile int qMaxLat;
    static final LongAdder queued = new LongAdder(), drainedPhase = new LongAdder(), drainedMain = new LongAdder(),
            queuedStale = new LongAdder();

    static void enqueue(Grid g, ServerLevel level, BlockPos pos, BlockEntity host, Runnable call, long[] atEmit, String label) {
        PENDING.computeIfAbsent(g, k -> new java.util.concurrent.ConcurrentLinkedQueue<>()).add(new Pending(host, pos, level, call, atEmit, nowTick(), label, Thread.currentThread().getName()));
        queued.increment();
    }

    /** Holder of P(G) at the start of a phase (or MAIN for a grid that is no longer owned): run queued callbacks in FIFO. */
    public static void drain(Grid g, boolean phaseStart) {
        if (PENDING.isEmpty()) return;
        var q = PENDING.get(g);
        if (q == null || q.isEmpty() || !GridPhaseGate.holds(g)) return;
        for (Pending e; (e = q.poll()) != null; ) {
            // lifecycle only — never read the world here (an off-thread getBlockEntity can block on a chunk load while MAIN
            // waits for this domain: pH2-A 2026-12-01 hang). A replaced / unloaded host is marked removed by its own lifecycle.
            int lat = Math.max(0, nowTick() - e.emitTick);
            if (e.host.isRemoved()) { queuedStale.increment(); staleRemoved.increment(); journal("STALE", e, lat); continue; }
            if (e.host instanceof NwAeBlockEntity life && life.nw$removed()) { queuedStale.increment(); staleLifecycle.increment(); journal("STALE", e, lat); continue; }
            journal(phaseStart ? "DRAINED_PHASE_START" : "DRAINED_MAIN", e, lat);
            synchronized (QLAT) { QLAT[Math.min(lat, QLAT.length - 1)]++; }
            if (lat > qMaxLat) qMaxLat = lat;
            long[] now = GridWorker.phaseState(g);
            // delivered before any device tick of the phase that has just started (phaseStart) = stock order
            if (now[0] > e.atEmit[0] + (phaseStart ? 1 : 0)) late.increment(); else onTime.increment();
            (phaseStart ? drainedPhase : drainedMain).increment();
            HostDomainCallbackDelivery.runMarkedPublic(e.call);
        }
    }

    /** AE2-NETDIAG-001 BLOCK_CALLBACK events for queue outcomes (delay = emit→drain in server ticks). */
    private static void journal(String result, Pending e, int lat) {
        DiagJournal.blockCallback("BLOCK", result, e.label, e.host, null, e.producer, null, lat);
    }

    /** MAIN, before a phase of a grid that is NOT owned any more: take P(G) and drain (never left behind). */
    static void drainIfNotOwned(Grid g) {
        if (PENDING.isEmpty()) return;
        var q = PENDING.get(g);
        if (q == null || q.isEmpty() || GridWorker.isOwned(g)) return;
        var p = ((NwGrid) g).nw$p();
        MainService.lockOnMain(g, p);
        PLocks.acquired();
        try { drain(g, false); } finally { PLocks.released(); p.unlock(); }
    }

    static String latStr() { long[] l; synchronized (QLAT) { l = QLAT.clone(); } return java.util.Arrays.toString(l); }

    static int pendingFor(Grid g) {
        var q = PENDING.get(g);
        return q == null ? 0 : q.size();
    }

    static int pendingTotal() {
        int n = 0;
        synchronized (PENDING) { for (var q : PENDING.values()) n += q.size(); }
        return n;
    }

    /** Deferred delivery bookkeeping for owned hosts (census): server tick at emit → latency at run. */
    static int nowTick() {
        var s = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        return s == null ? 0 : s.getTickCount();
    }

    static void deliveredDeferred(int emitTick) {
        int lat = Math.max(0, nowTick() - emitTick);
        synchronized (LAT) { LAT[Math.min(lat, 7)]++; }
        latencyTicksSum.add(lat);
        delivered.increment();
    }

    static String status() {
        long[] l; synchronized (LAT) { l = LAT.clone(); }
        return "ownedBlockCallbacks{sync=" + SYNC + " ownedEmitted=" + ownedEmitted.sum() + " syncInline=" + syncInline.sum()
                + " syncWaited=" + syncWaited.sum() + " fallbackDeferred=" + fallbackDeferred.sum() + " multiGrid=" + multiGrid.sum()
                + " deferredDelivered=" + delivered.sum() + " latencyTicks[0..6,7+]=" + java.util.Arrays.toString(l)
                + " order{onTime=" + onTime.sum() + " late(phase started in between)=" + late.sum() + " emittedDuringPhase=" + emittedDuringPhase.sum()
                + "} queue{on=" + QUEUE + " queued=" + queued.sum() + " drainedPhaseStart=" + drainedPhase.sum() + " drainedMain=" + drainedMain.sum()
                + " stale=" + queuedStale.sum() + "{hostRemoved=" + staleRemoved.sum() + " aeLifecycleRemoved=" + staleLifecycle.sum() + "}"
                + " pending=" + pendingTotal() + " invariant(queued-drainedPhaseStart-drainedMain-stale-pending)="
                + (queued.sum() - drainedPhase.sum() - drainedMain.sum() - queuedStale.sum() - pendingTotal())
                + " latencyTicks[0..14,15+]=" + latStr() + " maxLat=" + qMaxLat + "} fallbackWhy=" + new java.util.TreeMap<>(WHY) + " labels=" + new java.util.TreeMap<>(LABELS) + "}";
    }
}
