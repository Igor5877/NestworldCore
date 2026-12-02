package net.nestworld.compat.mekanism.foreign;

import java.util.ArrayDeque;
import java.util.ArrayList;

/** MEK-FOREIGN-THREAD-001 0.3.2: all per-thread state of the guard in ONE thread-local object (one lookup per entry). */
final class TState {
    private static final ThreadLocal<TState> TL = ThreadLocal.withInitial(TState::new);

    static TState get() {
        return TL.get();
    }

    final int[] outer = new int[2];          // [entry path, entry depth]
    final long[] hold = new long[2];         // global mode: [acquired nanos, path]
    Object curOp;                            // container currently inside a detector/ledger section
    int suppress;                            // ledger suppression depth (TEST-ONLY lose-one)
    final ArrayDeque<FineLocks.Leaf> l1Held = new ArrayDeque<>();
    ArrayDeque<Runnable> afterL1 = new ArrayDeque<>();
    int leafDepth;
    ArrayList<Runnable> afterLeaf = new ArrayList<>();
    int refreshCtr;
}
