package net.nestworld.compat.ae2.glue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** MEK-GUARD interplay census (flag {@code mekInterplayCensus}, rig only): see MekInterplayCensusMixin. */
public final class MekInterplay {
    private MekInterplay() {}
    public static final boolean ON = net.nestworld.compat.ae2.glue.RigTools.flag("mekInterplayCensus");
    static final LongAdder entries = new LongAdder(), underAe2Lock = new LongAdder();
    static final Map<String, LongAdder> BY = new ConcurrentHashMap<>();
    static final List<String> SAMPLES = new ArrayList<>();

    public static void entry(String what) {
        if (!ON) return;
        entries.increment();
        boolean p = PLocks.holdsAny(), serv = Ae2Compat.onMainThread() && MainService.inService();
        boolean local = !p && !serv && ChestGuard.holdsAnyLocal();
        if (!p && !serv && !local) return;
        underAe2Lock.increment();
        String t = Thread.currentThread().getName();
        String key = what + " thread=" + (t.equals("Server thread") ? "MAIN" : t) + " P=" + p + " serviced=" + serv + " local=" + local;
        BY.computeIfAbsent(key, k -> new LongAdder()).increment();
        synchronized (SAMPLES) {
            if (SAMPLES.size() < 6) {
                StringBuilder sb = new StringBuilder(key).append(" at ");
                StackTraceElement[] st = new Throwable().getStackTrace();
                for (int i = 1; i < Math.min(30, st.length); i++) sb.append(st[i].getClassName().replaceAll(".*\\.", "")).append('.').append(st[i].getMethodName()).append(':').append(st[i].getLineNumber()).append(" < ");
                SAMPLES.add(sb.toString());
            }
        }
    }

    public static String status() {
        String s; synchronized (SAMPLES) { s = SAMPLES.toString(); }
        return "mekInterplay{on=" + ON + " txEntries=" + entries.sum() + " ENTRIES_UNDER_AE2_LOCK(cycle precondition)=" + underAe2Lock.sum()
                + " by=" + BY + " samples=" + s + "} " + LockWaits.status();
    }
}
