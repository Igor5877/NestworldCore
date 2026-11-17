package net.nestworld.compat.ae2.glue;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** NETWORKSTORAGE-CME-001 diagnostic counters: off-server-thread NetworkStorage entries by op, thread kind and caller. */
public final class NetworkStorageThreadCensus {
    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.networkStorageThreadCensus");
    static final LongAdder main = new LongAdder(), off = new LongAdder();
    static final Map<String, LongAdder> BY = new ConcurrentHashMap<>();

    private NetworkStorageThreadCensus() { }

    public static void enter(String op) {
        if (Ae2Compat.onMainThread()) { main.increment(); return; }
        off.increment();
        String caller = StackWalker.getInstance().walk(s -> s.skip(2)
                .map(f -> f.getClassName().replaceAll(".*\\.", "") + "#" + f.getMethodName() + ":" + f.getLineNumber())
                .filter(n -> !n.startsWith("NetworkStorageThreadCensus") && !n.contains("mixinextras") && !n.contains("$$Lambda"))
                .limit(14).collect(java.util.stream.Collectors.joining(" < ")));
        String t = Thread.currentThread().getName();
        String kind = t.contains("Region") ? "REGION" : t.contains("Worker") ? "worker" : t;
        BY.computeIfAbsent(op + " " + kind + " heldP=" + PLocks.holdsAny() + " " + caller, k -> new LongAdder()).increment();
    }

    public static String summary() {
        StringBuilder b = new StringBuilder("networkStorageThreadCensus " + (ON ? "ON" : "OFF (flag)") + " main=" + main.sum() + " off(must be 0 for AE2 single-owner)=" + off.sum());
        BY.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue().sum(), x.getValue().sum())).limit(15)
                .forEach(e -> b.append("\n  ").append(e.getValue().sum()).append(' ').append(e.getKey()));
        return b.toString();
    }
}
