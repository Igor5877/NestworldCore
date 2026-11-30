package net.nestworld.compat.ae2.glue;

import java.util.concurrent.atomic.LongAdder;

/** AE2-UNPIN-001 census: see IfaceFlowCensusMixin. */
public final class IfaceFlowCensus {
    private IfaceFlowCensus() {}

    static final LongAdder calls = new LongAdder(), accepted = new LongAdder(), items = new LongAdder();

    public static void insert(int moved) {
        calls.increment();
        if (moved > 0) { accepted.increment(); items.add(moved); }
    }

    static String status() {
        var s = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        return "ifaceFlow{realInsertCalls=" + calls.sum() + " accepted=" + accepted.sum() + " items=" + items.sum()
                + " serverTick=" + (s == null ? -1 : s.getTickCount()) + "}";
    }
}
