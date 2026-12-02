package net.nestworld.compat.ae2.glue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * AE2-UNPIN-001 IFACE-LEDGER (flag {@code ifaceLedger}, census, A and B): conservation of every AE2 {@code GenericStackInv}
 * (interface storage/config, pattern-provider returns, …). Per inventory, units only (all keys summed):
 * <ul>
 * <li>claimed = Σ results of the OUTERMOST mutating API calls on that inventory (insert/extract MODULATE, setStack,
 *     clear, readFromTag) — what callers were told moved;</li>
 * <li>observed = Σ actual amount changes measured around every write (setStack, clear, readFromTag) under the
 *     inventory's guard lock;</li>
 * <li>stored = Σ amounts in the array now (0 at construction).</li>
 * </ul>
 * Exact at quiescence: claimed == stored (no caller was told a different amount than what happened: lost updates,
 * duplicated writes) and observed == stored (no write bypassed the funnel). Logged at server stop; snapshot in the census.
 */
public final class IfaceLedger {
    private IfaceLedger() {}

    public static final boolean ON = net.nestworld.compat.ae2.glue.RigTools.flag("ifaceLedger");
    public static final boolean TEST_LOSE_ONE = net.nestworld.compat.ae2.glue.RigTools.flag("testIfaceLoseOne");
    public static final java.util.concurrent.atomic.AtomicBoolean TEST_DONE = new java.util.concurrent.atomic.AtomicBoolean();

    public interface Acc {
        AtomicLong nw$claimed();
        AtomicLong nw$observed();
        long nw$stored();
        String nw$describe();
    }

    private static final Map<Object, Boolean> ALL = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<IdentityHashMap<Object, int[]>> DEPTH = ThreadLocal.withInitial(IdentityHashMap::new);
    /** units moved by claimed MODULATE API calls, by caller thread kind (volume per path) */
    static final LongAdder inMain = new LongAdder(), outMain = new LongAdder(), inWorker = new LongAdder(), outWorker = new LongAdder(),
            inRegion = new LongAdder(), outRegion = new LongAdder(), inOther = new LongAdder(), outOther = new LongAdder();

    static final LongAdder craftPushes = new LongAdder(), craftPushUnits = new LongAdder();

    public static void craftPush(long units) { craftPushes.increment(); craftPushUnits.add(units); }

    public static void register(Object inv) { ALL.put(inv, Boolean.TRUE); }

    /** Start a fresh outermost-context on this thread (serviced call); returns the previous one for {@link #resume}. */
    public static Object suspend() {
        var prev = DEPTH.get();
        DEPTH.set(new IdentityHashMap<>());
        return prev;
    }

    @SuppressWarnings("unchecked")
    public static void resume(Object prev) {
        DEPTH.set((IdentityHashMap<Object, int[]>) prev);
    }

    /** per outermost API call: claimed result vs measured stored change (same inventory, same lock) — first mismatches with stacks */
    static final LongAdder callMismatches = new LongAdder(), nestedWrites = new LongAdder();
    static final List<String> CALL_SAMPLES = Collections.synchronizedList(new ArrayList<>());

    public static void callMismatch(Object inv, String op, long claimed, long measured) {
        callMismatches.increment();
        if (CALL_SAMPLES.size() < 6) CALL_SAMPLES.add(op + " claimed=" + claimed + " measured=" + measured + " on " + ((Acc) inv).nw$describe()
                + " thread=" + Thread.currentThread().getName() + " at " + java.util.Arrays.stream(Thread.currentThread().getStackTrace()).skip(3).limit(22)
                .map(f -> f.getClassName().replaceAll(".*\\.", "") + "." + f.getMethodName() + ":" + f.getLineNumber()).collect(java.util.stream.Collectors.joining(" < ")));
    }

    public static void nestedWrite(Object inv, long d) {
        nestedWrites.increment();
        if (CALL_SAMPLES.size() < 6) callMismatch(inv, "nestedWrite", 0, d);
    }

    /** depth bookkeeping per (thread, inventory): returns true when this call is the outermost on that inventory. */
    public static boolean enter(Object inv) {
        int[] d = DEPTH.get().computeIfAbsent(inv, k -> new int[1]);
        return d[0]++ == 0;
    }

    public static void exit(Object inv) {
        var m = DEPTH.get();
        int[] d = m.get(inv);
        if (d != null && --d[0] == 0) m.remove(inv);
    }

    public static void moved(long units) {
        if (units == 0) return;
        boolean in = units > 0;
        long a = Math.abs(units);
        if (Ae2Compat.onMainThread()) (in ? inMain : outMain).add(a);
        else if (GridWorker.isWorkerThread()) (in ? inWorker : outWorker).add(a);
        else if (Thread.currentThread().getName().contains("Region")) (in ? inRegion : outRegion).add(a);
        else (in ? inOther : outOther).add(a);
    }

    /** status / stop line: sums over all live inventories; per-inventory mismatches listed (exact only at quiescence). */
    public static String status() {
        List<Object> invs;
        synchronized (ALL) { invs = new ArrayList<>(ALL.keySet()); }
        long claimed = 0, observed = 0, stored = 0, bad = 0;
        List<String> samples = new ArrayList<>();
        for (Object o : invs) {
            Acc a = (Acc) o;
            long c = a.nw$claimed().get(), ob = a.nw$observed().get(), s = a.nw$stored();
            claimed += c; observed += ob; stored += s;
            if (c != s || ob != s) {
                bad++;
                if (samples.size() < 8) samples.add(a.nw$describe() + " claimed=" + c + " observed=" + ob + " stored=" + s);
            }
        }
        return "ifaceLedger{on=" + ON + " inventories=" + invs.size() + " claimed=" + claimed + " observed=" + observed + " stored=" + stored
                + " invariant(claimed-stored)=" + (claimed - stored) + " funnel(observed-stored)=" + (observed - stored)
                + " mismatchedInventories=" + bad + " volume{main in/out=" + inMain.sum() + "/" + outMain.sum() + " worker=" + inWorker.sum()
                + "/" + outWorker.sum() + " region=" + inRegion.sum() + "/" + outRegion.sum() + " other=" + inOther.sum() + "/" + outOther.sum()
                + "} callMismatches=" + callMismatches.sum() + " nestedWrites=" + nestedWrites.sum() + " callSamples=" + CALL_SAMPLES + " craftPush{calls=" + craftPushes.sum() + " units=" + craftPushUnits.sum() + "} samples=" + samples + "}";
    }
}
