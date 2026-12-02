package net.nestworld.compat.ae2.glue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * PINNED-REGION-WRITE census (flag {@code pinnedEntryCensus}, rig only, meant for pinned B): entries into an AE2
 * NetworkStorage (insert / extract) and their true interleaving.
 * <ul>
 * <li>{@code duringMainPhase}: a non-MAIN thread enters NetworkStorage while MAIN is inside an AE2 grid phase
 *     (GridPhaseGate.phase) — the grid's single-thread assumption is broken for the duration of that call;</li>
 * <li>{@code OVERLAPS}: two threads inside insert/extract of the SAME NetworkStorage at the same instant.</li>
 * </ul>
 * Callers are attributed to the first non-AE2 / non-addon frame.
 */
public final class PinnedEntryCensus {
    private PinnedEntryCensus() {}
    public static final boolean ON = net.nestworld.compat.ae2.glue.RigTools.flag("pinnedEntryCensus");

    static volatile int mainPhaseDepth;            // MAIN only writes
    public static void mainPhase(boolean enter) { if (ON && Ae2Compat.onMainThread()) mainPhaseDepth += enter ? 1 : -1; }

    static final class Rec { final AtomicReference<Thread> inside = new AtomicReference<>(); int depth; }
    private static final Map<Object, Rec> RECS = new com.google.common.collect.MapMaker().weakKeys().makeMap();
    static final LongAdder entriesMain = new LongAdder(), entriesRegion = new LongAdder(), entriesOther = new LongAdder(),
            duringMainPhase = new LongAdder(), overlaps = new LongAdder();
    static final Map<String, LongAdder> DURING_BY_CALLER = new ConcurrentHashMap<>(), OVERLAP_BY = new ConcurrentHashMap<>();
    static final List<String> OVERLAP_SAMPLES = new ArrayList<>();
    private static final Object NOOP = new Object();

    public static Object enter(Object storage) {
        if (!ON) return null;
        Thread cur = Thread.currentThread();
        boolean main = Ae2Compat.onMainThread();
        String tn = cur.getName();
        if (main) entriesMain.increment(); else if (tn.contains("Region")) entriesRegion.increment(); else entriesOther.increment();
        if (!main && mainPhaseDepth > 0) {
            duringMainPhase.increment();
            DURING_BY_CALLER.computeIfAbsent(kind(tn) + " " + caller(), k -> new LongAdder()).increment();
        }
        Rec r = RECS.computeIfAbsent(storage, k -> new Rec());
        Thread in = r.inside.get();
        if (in == cur) { r.depth++; return r; }
        if (in == null && r.inside.compareAndSet(null, cur)) { r.depth = 1; return r; }
        overlaps.increment();
        Thread other = r.inside.get();
        String key = kind(tn) + " vs " + (other == null ? "-" : kind(other.getName())) + " " + caller();
        OVERLAP_BY.computeIfAbsent(key, k -> new LongAdder()).increment();
        synchronized (OVERLAP_SAMPLES) {
            if (OVERLAP_SAMPLES.size() < 6 && other != null) {
                StringBuilder sb = new StringBuilder(key).append(" | other at ");
                StackTraceElement[] st = other.getStackTrace();
                for (int i = 0; i < Math.min(18, st.length); i++) sb.append(st[i].getClassName().replaceAll(".*\\.", "")).append('.').append(st[i].getMethodName()).append(':').append(st[i].getLineNumber()).append(" < ");
                OVERLAP_SAMPLES.add(sb.toString());
            }
        }
        return NOOP;
    }

    public static void exit(Object token) {
        if (!(token instanceof Rec r)) return;
        if (r.inside.get() == Thread.currentThread() && --r.depth == 0) r.inside.set(null);
    }

    private static String kind(String tn) { return tn.equals("Server thread") ? "MAIN" : tn.contains("Region") ? "REGION" : tn.contains("Domain-ae2") ? "WORKER" : tn; }

    private static String caller() {
        return StackWalker.getInstance().walk(s -> s.skip(2)
                .map(f -> f.getClassName() + "#" + f.getMethodName() + ":" + f.getLineNumber())
                .filter(n -> !n.startsWith("appeng.") && !n.startsWith("net.nestworld.") && !n.contains("mixinextras") && !n.contains("$$Lambda")
                        && !n.startsWith("java.") && !n.startsWith("com.glodblock") && !n.startsWith("net.pedroksl"))
                .limit(3).map(n -> n.replaceAll("^.*\\.([^.]+#)", "$1"))
                .collect(java.util.stream.Collectors.joining(" < ")));
    }

    public static String status() {
        StringBuilder sb = new StringBuilder("pinnedEntry{on=" + ON + " entries{main=" + entriesMain.sum() + " region=" + entriesRegion.sum()
                + " other=" + entriesOther.sum() + "} duringMainPhase=" + duringMainPhase.sum() + " OVERLAPS=" + overlaps.sum() + " duringByCaller={");
        DURING_BY_CALLER.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum())).limit(12)
                .forEach(e -> sb.append(e.getKey()).append('=').append(e.getValue().sum()).append("; "));
        sb.append("} overlapBy={");
        OVERLAP_BY.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum())).limit(12)
                .forEach(e -> sb.append(e.getKey()).append('=').append(e.getValue().sum()).append("; "));
        sb.append("} overlapSamples=");
        synchronized (OVERLAP_SAMPLES) { sb.append(OVERLAP_SAMPLES); }
        return sb.append('}').toString();
    }
}
