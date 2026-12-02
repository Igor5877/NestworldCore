package net.nestworld.compat.ae2.glue;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * PINNED-REGION-WRITE ledger (flag {@code sophLedger}, rig only): per Sophisticated InventoryHandler, items claimed by the
 * outermost caller-visible mutators (insertItem / extractItem MODULATE, setStackInSlot / setSlotStack measured) vs the
 * stored item count. Invariant: stored(now) − stored(first touch) − claimed = 0. Handlers touched by both MAIN and a region
 * thread are reported separately (the PINNED-REGION-WRITE pairs). Internal Sophisticated upgrade operations that bypass
 * these mutators would show up as a difference too (listed per handler class).
 */
public final class SophLedger {
    private SophLedger() {}
    public static final boolean ON = net.nestworld.compat.ae2.glue.RigTools.flag("sophLedger");
    public static final boolean TEST_LOSE_ONE = net.nestworld.compat.ae2.glue.RigTools.flag("testSophLoseOne");
    public static final AtomicBoolean TEST_DONE = new AtomicBoolean();

    public static final class Rec {
        volatile long baseline = Long.MIN_VALUE;
        public final AtomicLong claimed = new AtomicLong();
        volatile boolean main, region;
        final String cls; final Object handler;
        Rec(Object h) { cls = h.getClass().getName(); handler = new java.lang.ref.WeakReference<>(h); }
    }
    private static final Map<Object, Rec> RECS = new com.google.common.collect.MapMaker().weakKeys().makeMap();
    private static final ThreadLocal<IdentityHashMap<Object, int[]>> DEPTH = ThreadLocal.withInitial(IdentityHashMap::new);
    static final LongAdder ops = new LongAdder(), testLost = new LongAdder();

    public interface Counted { long nw$storedCount(); }
    public static void testLost() { testLost.increment(); }

    /** outermost-per-thread entry; returns the record (and fixes the baseline) or null when nested / off. */
    public static Rec enter(Object handler) {
        if (!ON) return null;
        var m = DEPTH.get();
        int[] d = m.computeIfAbsent(handler, k -> new int[1]);
        if (d[0]++ > 0) return null;
        Rec r = RECS.computeIfAbsent(handler, Rec::new);
        if (r.baseline == Long.MIN_VALUE) synchronized (r) { if (r.baseline == Long.MIN_VALUE) r.baseline = ((Counted) handler).nw$storedCount(); }
        if (Ae2Compat.onMainThread()) r.main = true; else if (Thread.currentThread().getName().contains("Region")) r.region = true;
        ops.increment();
        return r;
    }

    public static void exit(Object handler) {
        if (!ON) return;
        var m = DEPTH.get();
        int[] d = m.get(handler);
        if (d != null && --d[0] == 0) m.remove(handler);
    }

    public static String status() {
        long n = 0, both = 0, bad = 0, badBoth = 0, sumInv = 0, sumInvBoth = 0;
        List<String> samples = new ArrayList<>();
        for (var e : RECS.entrySet()) {
            Rec r = e.getValue();
            if (r.baseline == Long.MIN_VALUE) continue;
            n++;
            long inv = ((Counted) e.getKey()).nw$storedCount() - r.baseline - r.claimed.get();
            boolean b = r.main && r.region;
            if (b) both++;
            if (inv != 0) {
                bad++; sumInv += inv;
                if (b) { badBoth++; sumInvBoth += inv; }
                if (samples.size() < 8) samples.add(r.cls.replaceAll(".*\\.", "") + " inv=" + inv + " mainAndRegion=" + b);
            }
        }
        return "sophLedger{on=" + ON + " handlers=" + n + " ops=" + ops.sum() + " mainAndRegionHandlers=" + both
                + " invariantNonZeroHandlers=" + bad + " sum=" + sumInv + " ofWhichMainAndRegion=" + badBoth + " sum=" + sumInvBoth
                + " testLost=" + testLost.sum() + " samples=" + samples + "}";
    }
}
