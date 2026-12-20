package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGridNode;
import appeng.me.Grid;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.LongAdder;

/**
 * AE2-UNPIN-001 interfaceLocalLocks: wake/sleep/alert of a device of a worker-owned grid requested by a thread that does
 * not hold the grid's P(G) (e.g. MAIN pipe inserting into an interface under the interface's own lock) is queued and
 * applied by the grid owner at the start of its next phase (holding P(G)). The device ticks at most ~1 tick later.
 */
public final class DeferredTickOps {
    private DeferredTickOps() {}

    public static final int WAKE = 0, SLEEP = 1, ALERT = 2;
    private record Op(Grid grid, int kind, IGridNode node) {}
    private static final ConcurrentLinkedQueue<Op> QUEUE = new ConcurrentLinkedQueue<>();
    static final LongAdder deferred = new LongAdder(), applied = new LongAdder(), dropped = new LongAdder();

    /** true ⇒ the call was queued (caller returns true without touching the tick manager). */
    public static boolean deferIfForeign(Grid grid, int kind, IGridNode node) {
        if (!ChestGuard.LOCAL_IFACE || grid == null || node == null) return false;
        if (GridPhaseGate.holds(grid)) return false;                         // grid owner / P(G) holder: direct
        if (!GridWorker.ENABLED || !GridWorker.isOwned(grid)) return false;   // model B: unchanged path (caller holds P via guard)
        deferred.increment();
        if (kind != ALERT) {
            // coalesce wake/sleep per node: only the LAST intent matters (both are idempotent state setters); the node is
            // queued once until drained
            Integer prev = LAST_INTENT.put(node, kind);
            if (prev != null) { coalesced.increment(); return true; }
        }
        QUEUE.add(new Op(grid, kind, node));
        return true;
    }

    /** node → last wake/sleep intent not yet applied (present ⇔ an Op for the node is queued). */
    private static final java.util.concurrent.ConcurrentHashMap<IGridNode, Integer> LAST_INTENT = new java.util.concurrent.ConcurrentHashMap<>();
    static final LongAdder coalesced = new LongAdder();

    /** APPFLUX-COALESCE quiet check: is an op for {@code grid} queued (would {@link #drain} apply anything)? */
    static boolean hasFor(Grid grid) {
        if (QUEUE.isEmpty()) return false;
        for (Op op : QUEUE) if (op.grid == grid) return true;
        return false;
    }

    /** Grid owner holding P(G) of {@code grid}: apply its queued ops in FIFO order. */
    public static void drain(Grid grid) {
        if (QUEUE.isEmpty()) return;
        int n = QUEUE.size();
        for (int i = 0; i < n; i++) {
            Op op = QUEUE.poll();
            if (op == null) break;
            if (op.grid != grid) { QUEUE.add(op); continue; }
            if (op.node.getGrid() != grid) { if (op.kind != ALERT) LAST_INTENT.remove(op.node); dropped.increment(); continue; }
            var tm = grid.getTickManager();
            int kind = op.kind;
            if (kind != ALERT) {
                Integer last = LAST_INTENT.remove(op.node);
                if (last != null) kind = last;
            }
            switch (kind) {
                case WAKE -> tm.wakeDevice(op.node);
                case SLEEP -> tm.sleepDevice(op.node);
                default -> tm.alertDevice(op.node);
            }
            applied.increment();
        }
    }

    static String status() {
        return "deferredTickOps{deferred=" + deferred.sum() + " coalesced=" + coalesced.sum() + " applied=" + applied.sum() + " dropped=" + dropped.sum() + " queued=" + QUEUE.size() + "}";
    }
}
