package net.nestworld.compat.ae2.glue;

import appeng.me.Grid;
import appeng.me.service.P2PService;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * AE2-UNPIN-001 CHEM-P2P-LANE (flag {@code chemP2PLane}, default OFF).
 *
 * <p>A pipe pushing into an Applied-Mekanistics chemical P2P input forwards synchronously: it reads the grid's
 * {@link P2PService} frequency maps, pushes into the output tunnels' neighbours (block entities of the pipe's own thread)
 * and charges the tunnel tax with {@code extractAEPower}. Until now the whole op took P(G) of a worker-owned grid, so MAIN
 * waited behind entire worker phases (≈12.8 s / 180 s on the rig). What the op shares with the worker is only:
 * <ul>
 * <li>the P2PService maps — now guarded by a per-service lane lock taken by every P2PService mutator
 *     (addNode / removeNode / updateFreq, which run under P(G) on whatever thread changes topology) and by the chemical
 *     input ops (any thread);</li>
 * <li>the grid energy service — the tax of an op that does not hold P(G) of a worker-owned grid is accumulated and
 *     extracted by the grid owner at the start of its next phase (same amount, same multiplier; AE2 ignores the result of
 *     queueTunnelDrain, so the transfer itself is unchanged — only the moment of the debit moves, ≤ 1 phase).</li>
 * </ul>
 * Lock order: P(G) → lane (mutators); a chemical op takes the lane only.
 */
public final class P2PLane {
    private P2PLane() {}

    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.chemP2PLane");

    public interface Holder { ReentrantLock nw$lane(); }

    static final LongAdder laneEntered = new LongAdder(), energyDeferred = new LongAdder(), energyDrains = new LongAdder();
    private static final Map<Grid, DoubleAdder> PENDING_AE = new ConcurrentHashMap<>();

    public static ReentrantLock newLock() { return new ChestGuard.LocalLock(); }

    /** Any thread, chemical input op: the lane of the part's grid P2PService (null = no grid; caller proceeds as AE2). */
    public static ReentrantLock enter(appeng.api.networking.IGridNode node) {
        if (node == null || !(node.getGrid() instanceof Grid g)) return null;
        ReentrantLock l = ((Holder) P2PService.get(g)).nw$lane();
        l.lock();
        laneEntered.increment();
        return l;
    }

    /** Tunnel tax: true = deferred to the grid owner (caller skips its own extract). */
    public static boolean deferTax(appeng.api.networking.IGrid grid, double aeWithoutMultiplier) {
        if (!ON || !(grid instanceof Grid g) || !GridWorker.isOwned(g) || GridPhaseGate.holds(g)) return false;
        PENDING_AE.computeIfAbsent(g, k -> new DoubleAdder()).add(aeWithoutMultiplier);
        energyDeferred.increment();
        return true;
    }

    /** APPFLUX-COALESCE quiet check: would {@link #drain} apply a tax for this grid now? */
    static boolean hasFor(Grid g) {
        if (PENDING_AE.isEmpty()) return false;
        DoubleAdder a = PENDING_AE.get(g);
        return a != null && a.sum() > 0;
    }

    /** P(G) holder at the outer phase start (any grid): apply the deferred tunnel tax. */
    public static void drain(Grid g) {
        if (PENDING_AE.isEmpty()) return;
        DoubleAdder a = PENDING_AE.get(g);
        if (a == null) return;
        double v = a.sumThenReset();
        if (v <= 0) return;
        g.getEnergyService().extractAEPower(v, appeng.api.config.Actionable.MODULATE, appeng.api.config.PowerMultiplier.CONFIG);
        energyDrains.increment();
    }

    static String status() {
        double pending = 0;
        for (DoubleAdder d : PENDING_AE.values()) pending += d.sum();
        return "chemP2PLane{on=" + ON + " laneEntered=" + laneEntered.sum() + " taxDeferred=" + energyDeferred.sum()
                + " taxDrains=" + energyDrains.sum() + " pendingAE=" + String.format("%.1f", pending) + "}";
    }
}
