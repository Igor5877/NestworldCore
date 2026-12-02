package net.nestworld.region;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * SERIAL-KPI-001 (docs/SERIAL-KPI-001.md, docs/NESTWORLD-VISION.md "Головне мірило"): read-only measurement of how
 * many milliseconds of each server tick are serial (Server thread CPU) versus parallel (CPU of the Core's region
 * threads and execution-domain workers in the same window). Nothing here changes behaviour; the only cost is a few
 * ThreadMXBean CPU-time reads per tick (self-reported as {@code selfCostUs}).
 *
 * <p>Per server tick n (ServerTickEvent START(n) .. END(n) .. START(n+1)):
 * <ul>
 *   <li>tickMs = wall START(n)..END(n) (the same span vanilla's tickTimes covers);</li>
 *   <li>serialMs = Server-thread CPU time START(n)..END(n) (getCurrentThreadCpuTime delta). APPROXIMATION: CPU time
 *       includes the few microseconds per iteration the Server thread spends in the region-round wait loop
 *       (pollTask + parkNanos(50us)); pollTask work done inside that loop is real serial work and is counted;</li>
 *   <li>waitMs = tickMs - serialMs (time the Server thread was parked/blocked: region rounds, domain barriers,
 *       futures, locks, IO, page faults, or descheduled by the OS);</li>
 *   <li>interTickMs = Server-thread CPU END(n)..START(n+1) (tasks run while waiting for the next tick; reported,
 *       not part of serialMs);</li>
 *   <li>parallelMs = sum of CPU deltas START(n)..START(n+1) of PARALLEL groups (region threads, execution-domain
 *       workers). Other Core/vanilla pools (worldgen Worker-Main-*, NestWorld-ChunkPrefetch-*, IO-Worker-*) are
 *       reported separately and NOT counted as parallel tick work (they are not driven by the tick).</li>
 * </ul>
 * serialFraction = serial / (serial + parallel); Amdahl ceiling = 1 / serialFraction.
 */
public final class SerialKpi {
    private static final Logger LOGGER = LogManager.getLogger("NestWorld/SerialKpi");

    public static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("nestworld.serialKpi", "true"));

    // Thread groups. PARALLEL = counted in parallelMs.
    static final int G_REGION = 0, G_DOMAIN = 1, G_WORLDGEN = 2, G_PREFETCH = 3, G_IO = 4, G_COUNT = 5;
    static final String[] GROUP_NAMES = {"region", "domain", "worldgen", "prefetch", "io"};
    static final boolean[] PARALLEL = {true, true, false, false, false};
    /** A thread counts as "busy" in a tick window when it used at least this much CPU. */
    static final long BUSY_THRESHOLD_NANOS = 200_000L;
    private static final int THREAD_REFRESH_TICKS = 20;
    private static final int LOG_INTERVAL_TICKS = 200;

    /** Classify a thread into a group, or -1 when it is not tracked. */
    static int classify(Thread t) {
        if (t instanceof RegionThread) return G_REGION;
        String n = t.getName();
        if (n.startsWith("NestWorld-Region-")) return G_REGION;
        if (n.startsWith("NestWorld-Domain-")) return G_DOMAIN;
        if (n.startsWith("Worker-Main-")) return G_WORLDGEN;
        if (n.startsWith("NestWorld-ChunkPrefetch-")) return G_PREFETCH;
        if (n.startsWith("IO-Worker-")) return G_IO;
        return -1;
    }

    // ------------------------------------------------------------------ pure arithmetic (self-tested)

    /**
     * Per-thread CPU deltas into per-group sums. {@code prev[i] < 0} = first sample of that thread (no delta);
     * {@code cur[i] < 0} = thread died or CPU time unavailable (no delta). Returns per-group busy-thread counts in
     * {@code outBusy}.
     */
    static void accumulateDeltas(long[] prev, long[] cur, int[] group, int n, long[] outGroupNs, int[] outBusy) {
        Arrays.fill(outGroupNs, 0L);
        Arrays.fill(outBusy, 0);
        for (int i = 0; i < n; i++) {
            if (prev[i] < 0 || cur[i] < 0) continue;
            long d = cur[i] - prev[i];
            if (d <= 0) continue;
            outGroupNs[group[i]] += d;
            if (d >= BUSY_THRESHOLD_NANOS) outBusy[group[i]]++;
        }
    }

    static double serialFraction(double serialMs, double parallelMs) {
        double total = serialMs + parallelMs;
        return total > 0 ? serialMs / total : 0.0;
    }

    /**
     * Cores worth having at this load: one for the serial part plus enough to finish the parallel work in no more
     * time than the serial part takes, capped by the number of threads that actually had work.
     */
    static int coresUseful(double serialMs, double parallelMs, double busyThreads) {
        int busy = (int) Math.ceil(busyThreads);
        if (parallelMs <= 0 || busy <= 0) return 1;
        int need = (int) Math.ceil(parallelMs / Math.max(serialMs, 0.1));
        return 1 + Math.max(1, Math.min(busy, need));
    }

    /**
     * Break-even core count of a hypothetical CPU whose cores run at {@code r} times this one's single-core speed
     * (r < 1 = slower cores). Model: tick = serial/r + parallel/(r*c). This machine: serial + parallel/cNow.
     * Returns the smallest c at which the other CPU is at least as fast, {@link Double#POSITIVE_INFINITY} when no
     * core count is enough (its serial part alone is slower), or 1 when even one core is enough.
     */
    static double breakEvenCores(double serialMs, double parallelMs, double cNow, double r) {
        double here = serialMs + (cNow > 0 ? parallelMs / cNow : parallelMs);
        double budget = r * here - serialMs;   // time per tick (scaled by r) left for parallel work
        if (parallelMs <= 0) return serialMs <= r * here ? 1 : Double.POSITIVE_INFINITY;
        if (budget <= 0) return Double.POSITIVE_INFINITY;
        return Math.max(1, Math.ceil(parallelMs / budget));
    }

    // ------------------------------------------------------------------ rolling history

    /** One closed tick. */
    record Sample(long tsMs, double tickMs, double serialMs, double interTickMs, double[] groupMs, int[] busy) {
        double parallelMs() {
            double s = 0;
            for (int g = 0; g < G_COUNT; g++) if (PARALLEL[g]) s += groupMs[g];
            return s;
        }
        int parallelBusy() {
            int s = 0;
            for (int g = 0; g < G_COUNT; g++) if (PARALLEL[g]) s += busy[g];
            return s;
        }
        double waitMs() { return Math.max(0.0, tickMs - serialMs); }
    }

    /** Window statistics. */
    record Window(int n, double tickAvg, double serialAvg, double serialP95, double waitAvg, double interAvg,
            double parallelAvg, double[] groupAvg, double busyAvg, double serialFraction) {
        double amdahl() { return serialFraction > 0 ? 1.0 / serialFraction : Double.POSITIVE_INFINITY; }
    }

    /** Ring buffer of samples; 12 000 = 10 minutes at 20 TPS (the 10 min window is truncated at lower TPS only if
     *  more than 12 000 ticks happened, i.e. never). */
    static final class History {
        private final Sample[] ring;
        private int write, size;

        History(int cap) { ring = new Sample[cap]; }

        synchronized void add(Sample s) {
            ring[write] = s;
            write = (write + 1) % ring.length;
            if (size < ring.length) size++;
        }

        /** Same as {@link #compute} but walks back from the newest sample only as far as the window reaches (the
         *  inspector's once-per-second read holds the lock for ~20 samples, not 12 000). */
        synchronized Window computeRecent(long nowMs, long windowMs) {
            long cutoff = nowMs - windowMs;
            List<Sample> in = new ArrayList<>();
            for (int k = 1; k <= size; k++) {
                Sample s = ring[(write - k + ring.length) % ring.length];
                if (s == null || s.tsMs < cutoff) break;
                in.add(s);
            }
            return summarize(in);
        }

        synchronized Window compute(long nowMs, long windowMs) {
            long cutoff = nowMs - windowMs;
            List<Sample> in = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                Sample s = ring[i];
                if (s != null && s.tsMs >= cutoff) in.add(s);
            }
            return summarize(in);
        }
    }

    static Window summarize(List<Sample> in) {
        int n = in.size();
        if (n == 0) return null;
        double tick = 0, serial = 0, wait = 0, inter = 0, par = 0, busy = 0;
        double[] g = new double[G_COUNT];
        double[] serials = new double[n];
        for (int i = 0; i < n; i++) {
            Sample s = in.get(i);
            tick += s.tickMs;
            serial += s.serialMs;
            wait += s.waitMs();
            inter += s.interTickMs;
            par += s.parallelMs();
            busy += s.parallelBusy();
            for (int k = 0; k < G_COUNT; k++) g[k] += s.groupMs[k];
            serials[i] = s.serialMs;
        }
        Arrays.sort(serials);
        double p95 = serials[Math.min(n - 1, (int) (n * 0.95))];
        for (int k = 0; k < G_COUNT; k++) g[k] /= n;
        return new Window(n, tick / n, serial / n, p95, wait / n, inter / n, par / n, g, busy / n,
                serialFraction(serial / n, par / n));
    }

    // ------------------------------------------------------------------ live sampler (Server thread only)

    private static final History HISTORY = new History(12_000);
    private static ThreadMXBean bean;
    private static com.sun.management.ThreadMXBean sunBean;
    private static volatile String status = "not started";
    private static boolean initDone, usable;

    private static long[] ids = new long[0];
    private static int[] groups = new int[0];
    private static String[] names = new String[0];
    private static long[] lastCpu = new long[0];
    private static int trackedCount;

    private static long tickStartWall, tickStartCpu, tickEndCpu = -1, lastTickWallNs = -1, lastTickSerialNs;
    private static long ticksSinceRefresh = Long.MAX_VALUE / 2, ticksSinceLog;
    private static long selfCostNanosAccum, selfCostTicks, winCostNanos, winCostTicks;
    private static volatile double lastWindowCostUs = -1, lastWindowCpuCostUs = -1;
    private static long winCpuCostNanos, winCpuCostTicks;
    private static final long[] scratchGroup = new long[G_COUNT];
    private static final int[] scratchBusy = new int[G_COUNT];

    private static boolean init() {
        if (initDone) return usable;
        initDone = true;
        try {
            bean = ManagementFactory.getThreadMXBean();
            if (!bean.isThreadCpuTimeSupported() || !bean.isCurrentThreadCpuTimeSupported()) {
                status = "disabled: thread CPU time not supported by this JVM";
                return usable = false;
            }
            if (!bean.isThreadCpuTimeEnabled()) bean.setThreadCpuTimeEnabled(true);
            if (bean instanceof com.sun.management.ThreadMXBean s) sunBean = s;
            status = "active (" + (sunBean != null ? "bulk" : "per-thread") + " CPU-time reads)";
            return usable = true;
        } catch (Throwable t) {
            status = "disabled: " + t;
            LOGGER.warn("[SERIAL-KPI] thread CPU time unavailable, KPI disabled: {}", t.toString());
            return usable = false;
        }
    }

    /**
     * INSPECTOR-001: {tickMs, serialMs, waitMs, parallelMs, serialFraction, n} averaged over the samples of the last
     * {@code windowMs}, or null when the KPI is off or has no sample in that window. Any thread.
     */
    public static double[] recentWindow(long windowMs) {
        if (!ENABLED || !usable) return null;
        Window w = HISTORY.computeRecent(System.currentTimeMillis(), windowMs);
        if (w == null) return null;
        return new double[] {w.tickAvg, w.serialAvg, w.waitAvg, w.parallelAvg, w.serialFraction, w.n};
    }

    public static String status() {
        return ENABLED ? status : "disabled (-Dnestworld.serialKpi=false)";
    }

    /** Re-enumerate the tracked threads, carrying over the last CPU reading of threads that are still there. */
    private static void refreshThreads() {
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) root = root.getParent();
        Thread[] all = new Thread[Math.max(64, root.activeCount() * 2)];
        int count = root.enumerate(all, true);
        long[] nIds = new long[count];
        int[] nGroups = new int[count];
        String[] nNames = new String[count];
        long[] nLast = new long[count];
        int k = 0;
        for (int i = 0; i < count; i++) {
            int g = classify(all[i]);
            if (g < 0) continue;
            long id = all[i].getId();
            nIds[k] = id;
            nGroups[k] = g;
            nNames[k] = all[i].getName();
            nLast[k] = -1;
            for (int j = 0; j < trackedCount; j++) {
                if (ids[j] == id) { nLast[k] = lastCpu[j]; break; }
            }
            k++;
        }
        ids = Arrays.copyOf(nIds, k);
        groups = Arrays.copyOf(nGroups, k);
        names = Arrays.copyOf(nNames, k);
        lastCpu = Arrays.copyOf(nLast, k);
        trackedCount = k;
        // A newly seen thread starts with "no previous reading" so it gets a baseline this tick, no delta.
        for (int i = 0; i < k; i++) {
            if (lastCpu[i] < 0) {
                long c = bean.getThreadCpuTime(ids[i]);
                lastCpu[i] = c;   // -1 stays -1 (dead), handled by accumulateDeltas
            }
        }
    }

    private static long[] readCpu() {
        if (sunBean != null) {
            try {
                return sunBean.getThreadCpuTime(ids);
            } catch (Throwable t) {
                sunBean = null;
            }
        }
        long[] out = new long[trackedCount];
        for (int i = 0; i < trackedCount; i++) out[i] = bean.getThreadCpuTime(ids[i]);
        return out;
    }

    /** ServerTickEvent START, Server thread. Closes the previous tick's sample (parallel window START..START). */
    public static void onTickStart() {
        if (!ENABLED || !init()) return;   // one-off init (MXBean lookup) is not counted as per-tick cost
        long c0 = System.nanoTime();
        try {
            long cpuNow = bean.getCurrentThreadCpuTime();
            if (lastTickWallNs >= 0) {
                long[] cur = readCpu();
                accumulateDeltas(lastCpu, cur, groups, trackedCount, scratchGroup, scratchBusy);
                lastCpu = cur;
                double[] gMs = new double[G_COUNT];
                for (int g = 0; g < G_COUNT; g++) gMs[g] = scratchGroup[g] / 1e6;
                double interMs = tickEndCpu >= 0 ? Math.max(0, cpuNow - tickEndCpu) / 1e6 : 0;
                HISTORY.add(new Sample(System.currentTimeMillis(), lastTickWallNs / 1e6, lastTickSerialNs / 1e6,
                        interMs, gMs, scratchBusy.clone()));
                if (++ticksSinceLog >= LOG_INTERVAL_TICKS) {
                    ticksSinceLog = 0;
                    logLine();
                }
            }
            if (++ticksSinceRefresh >= THREAD_REFRESH_TICKS) {
                ticksSinceRefresh = 0;
                refreshThreads();
                if (lastTickWallNs < 0) lastCpu = readCpu();
            }
            tickStartCpu = bean.getCurrentThreadCpuTime();
            tickStartWall = System.nanoTime();
            // Server-thread CPU spent in this sampling (wall cost above also counts preemption on a busy host).
            winCpuCostNanos += Math.max(0, tickStartCpu - cpuNow);
            winCpuCostTicks++;
        } catch (Throwable t) {
            status = "disabled after error: " + t;
            usable = false;
            LOGGER.warn("[SERIAL-KPI] sampling failed, KPI disabled: {}", t.toString());
        }
        long cost = System.nanoTime() - c0;
        selfCostNanosAccum += cost;
        winCostNanos += cost;
    }

    /** ServerTickEvent END, Server thread. */
    public static void onTickEnd() {
        if (!ENABLED || !usable || tickStartWall == 0) return;
        long c0 = System.nanoTime();
        try {
            long wall = c0 - tickStartWall;
            long cpu = bean.getCurrentThreadCpuTime();
            lastTickWallNs = wall;
            lastTickSerialNs = Math.min(wall, Math.max(0, cpu - tickStartCpu));
            tickEndCpu = cpu;
        } catch (Throwable t) {
            usable = false;
        }
        long cost = System.nanoTime() - c0;
        selfCostNanosAccum += cost;
        selfCostTicks++;
        winCostNanos += cost;
        winCostTicks++;
    }

    private static double selfCostUsPerTick() {
        return selfCostTicks > 0 ? selfCostNanosAccum / 1e3 / selfCostTicks : 0;
    }

    private static void logLine() {
        if (winCostTicks > 0) lastWindowCostUs = winCostNanos / 1e3 / winCostTicks;
        if (winCpuCostTicks > 0) lastWindowCpuCostUs = winCpuCostNanos / 1e3 / winCpuCostTicks;
        winCpuCostNanos = 0;
        winCpuCostTicks = 0;
        winCostNanos = 0;
        winCostTicks = 0;
        Window w = HISTORY.compute(System.currentTimeMillis(), 10_000);
        if (w == null) return;
        Window m = HISTORY.compute(System.currentTimeMillis(), 60_000);
        DiagReporter.log(LOGGER, org.apache.logging.log4j.Level.INFO, "Serial KPI: serialMs={} waitMs={} parallelMs={} serialFraction={} (10s, n={}) tickMs={} p95serialMs={}"
                        + " interTickMs={} region={} domain={} busyThreads={} amdahl={} | 1m serialMs={} p95={} parallelMs={}"
                        + " | selfCostUs={} (last 200 ticks; since boot {}) selfCpuUs={}",
                f2(w.serialAvg), f2(w.waitAvg), f2(w.parallelAvg), String.format("%.3f", w.serialFraction), w.n,
                f2(w.tickAvg), f2(w.serialP95), f2(w.interAvg), f2(w.groupAvg[G_REGION]), f2(w.groupAvg[G_DOMAIN]),
                String.format("%.1f", w.busyAvg), amdahlStr(w), m == null ? "-" : f2(m.serialAvg),
                m == null ? "-" : f2(m.serialP95), m == null ? "-" : f2(m.parallelAvg),
                String.format("%.1f", lastWindowCostUs), String.format("%.1f", selfCostUsPerTick()),
                String.format("%.1f", lastWindowCpuCostUs));
    }

    private static String f2(double v) { return String.format("%.2f", v); }

    private static String amdahlStr(Window w) {
        double a = w.amdahl();
        return Double.isInfinite(a) ? "inf" : String.format("%.1fx", a);
    }

    // ------------------------------------------------------------------ presentation

    /** /nestworld serialkpi */
    public static List<String> report() {
        List<String> out = new ArrayList<>();
        out.add("NW Serial KPI (SERIAL-KPI-001) status=" + status() + " selfCostUs/tick="
                + String.format("%.1f", lastWindowCostUs) + " (last 200 ticks; since boot "
                + String.format("%.1f", selfCostUsPerTick()) + ") selfCpuUs/tick="
                + String.format("%.1f", lastWindowCpuCostUs) + " (Server-thread CPU of the sampling)");
        if (!ENABLED || !usable) return out;
        out.add("serial = Server-thread CPU in the tick; wait = tick wall - serial; parallel = CPU of region +"
                + " domain threads in the same window (docs/SERIAL-KPI-001.md)");
        long now = System.currentTimeMillis();
        Window[] ws = {HISTORY.compute(now, 10_000), HISTORY.compute(now, 60_000), HISTORY.compute(now, 600_000)};
        String[] labels = {"10s", "1m", "10m"};
        for (int i = 0; i < ws.length; i++) {
            Window w = ws[i];
            if (w == null) { out.add("  " + labels[i] + ": no samples yet"); continue; }
            out.add(String.format("  %-3s n=%-5d tickMs=%.2f serialMs avg=%.2f p95=%.2f waitMs=%.2f interTickMs=%.2f"
                            + " parallelMs=%.2f busyThreads=%.1f serialFraction=%.3f amdahl=%s",
                    labels[i], w.n, w.tickAvg, w.serialAvg, w.serialP95, w.waitAvg, w.interAvg, w.parallelAvg,
                    w.busyAvg, w.serialFraction, amdahlStr(w)));
        }
        Window m = ws[1] != null ? ws[1] : ws[0];
        if (m == null) return out;
        int[] threadsPerGroup = new int[G_COUNT];
        for (int i = 0; i < trackedCount; i++) threadsPerGroup[groups[i]]++;
        StringBuilder sb = new StringBuilder("  thread groups (avg CPU ms/tick, threads):");
        for (int g = 0; g < G_COUNT; g++) {
            sb.append(' ').append(GROUP_NAMES[g]).append(PARALLEL[g] ? "" : "*").append('=')
                    .append(String.format("%.2f", m.groupAvg[g])).append('(').append(threadsPerGroup[g]).append(')');
        }
        sb.append("  [* = not counted as parallel tick work]");
        out.add(sb.toString());
        out.addAll(verdict(m));
        return out;
    }

    /** Plain-language verdict + core-speed lines, shared by /nestworld serialkpi and the cpuplanner Workload section. */
    static List<String> verdict(Window m) {
        List<String> out = new ArrayList<>();
        int avail = Runtime.getRuntime().availableProcessors();
        double s = m.serialAvg, p = m.parallelAvg;
        if (s < 0.05 && p < 0.05) {
            out.add("  verdict: idle — no measurable tick work");
            return out;
        }
        int useful = coresUseful(s, p, m.busyAvg);
        if (useful <= avail) {
            out.add(String.format("  verdict: at this load %d fast cores are enough (host has %d); the tick is bounded by"
                    + " the serial %.2f ms — only a faster core (or moving work off the Server thread) would shorten it",
                    useful, avail, s));
        } else {
            out.add(String.format("  verdict: more cores would help: parallel work %.2f ms across %.1f busy threads;"
                    + " up to %d cores useful, host has %d", p, m.busyAvg, useful, avail));
        }
        double scale = s / 50.0;
        CpuBenchmark bench = CpuBenchmark.run();
        String score = bench != null && bench.ran
                ? String.format(" (singleCoreScore=%,d -> needs >= %,d)", bench.singleCoreScore,
                        (long) Math.ceil(bench.singleCoreScore * scale))
                : " (benchmark disabled)";
        out.add(String.format("  to fit a 50 ms tick the serial part needs a core >= %.2fx this one%s%s", scale, score,
                scale <= 1.0 ? " — this core is fast enough" : " — no core count can compensate"));
        double cNow = Math.max(1, Math.min(avail - 1, Math.ceil(m.busyAvg)));
        StringBuilder be = new StringBuilder("  many-core break-even (cores of r x this speed needed to match this host):");
        for (double r : new double[] {0.8, 0.6}) {
            double c = breakEvenCores(s, p, cNow, r);
            be.append(String.format(" r=%.1f -> %s", r, Double.isInfinite(c) ? "never (serial part alone too slow)"
                    : String.format("%d cores", (long) c)));
        }
        out.add(be.toString());
        return out;
    }

    /** Appended to /nestworld cpuplanner (existing lines unchanged). */
    public static List<String> workloadSection() {
        List<String> out = new ArrayList<>();
        out.add("Workload (SERIAL-KPI-001, 1m window):");
        if (!ENABLED || !usable) {
            out.add("  serial KPI " + status());
            return out;
        }
        long now = System.currentTimeMillis();
        Window m = HISTORY.compute(now, 60_000);
        if (m == null) m = HISTORY.compute(now, 10_000);
        if (m == null) { out.add("  no samples yet"); return out; }
        out.add(String.format("  serialMs=%.2f (p95 %.2f) waitMs=%.2f parallelMs=%.2f busyThreads=%.1f serialFraction=%.3f amdahl=%s",
                m.serialAvg, m.serialP95, m.waitAvg, m.parallelAvg, m.busyAvg, m.serialFraction, amdahlStr(m)));
        out.addAll(verdict(m));
        return out;
    }

    // ------------------------------------------------------------------ self-test

    /** Startup self-test (same flag as NestworldPins.selfTest: -Dnestworld.autoPinTest / NESTWORLD_AUTOPIN_TEST, or
     *  -Dnestworld.serialKpiTest). Synthetic per-thread CPU readings; checks the arithmetic only. */
    public static boolean selfTest() {
        boolean ok = true;
        StringBuilder fail = new StringBuilder();
        // 1. Per-thread deltas: 2 region, 1 domain, 1 worldgen, 1 dead, 1 new, 1 idle.
        long[] prev = {1_000_000, 5_000_000, 0, 7_000_000, 9_000_000, -1, 3_000_000};
        long[] cur = {31_000_000, 15_000_000, 10_000_000, 9_000_000, -1, 4_000_000, 3_100_000};
        int[] grp = {G_REGION, G_REGION, G_DOMAIN, G_WORLDGEN, G_REGION, G_DOMAIN, G_DOMAIN};
        long[] gNs = new long[G_COUNT];
        int[] busy = new int[G_COUNT];
        accumulateDeltas(prev, cur, grp, prev.length, gNs, busy);
        if (gNs[G_REGION] != 40_000_000 || gNs[G_DOMAIN] != 10_100_000 || gNs[G_WORLDGEN] != 2_000_000
                || busy[G_REGION] != 2 || busy[G_DOMAIN] != 1 || busy[G_WORLDGEN] != 1) {
            ok = false;
            fail.append(" deltas=").append(Arrays.toString(gNs)).append(Arrays.toString(busy));
        }
        // 2. Window: 100 ticks, tick 50 ms, serial 10..19 ms (p95 = 19), parallel region 30 + domain 10.1, worldgen 2.
        List<Sample> in = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            in.add(new Sample(1000 + i, 50.0, 10.0 + (i % 10), 1.0, new double[] {30.0, 10.1, 2.0, 0, 0},
                    new int[] {2, 1, 1, 0, 0}));
        }
        Window w = summarize(in);
        double expSerial = 14.5, expPar = 40.1;
        if (w == null || w.n != 100 || Math.abs(w.serialAvg - expSerial) > 1e-9 || Math.abs(w.serialP95 - 19.0) > 1e-9
                || Math.abs(w.parallelAvg - expPar) > 1e-9 || Math.abs(w.waitAvg - 35.5) > 1e-9
                || Math.abs(w.busyAvg - 3.0) > 1e-9
                || Math.abs(w.serialFraction - expSerial / (expSerial + expPar)) > 1e-9
                || Math.abs(w.amdahl() - (expSerial + expPar) / expSerial) > 1e-9) {
            ok = false;
            fail.append(" window=").append(w);
        }
        // 3. Derived numbers.
        if (serialFraction(0, 0) != 0.0 || coresUseful(10, 40, 3) != 4 || coresUseful(10, 5, 3) != 2
                || coresUseful(10, 0, 0) != 1 || coresUseful(10, 400, 3) != 4) {
            ok = false;
            fail.append(" coresUseful");
        }
        // here = 10 + 40/4 = 20 ms; r=0.8: budget = 16-10 = 6 -> ceil(40/6) = 7 cores; r=0.4: 8-10 < 0 -> never.
        if (breakEvenCores(10, 40, 4, 0.8) != 7.0 || !Double.isInfinite(breakEvenCores(10, 40, 4, 0.4))
                || breakEvenCores(10, 0, 4, 1.0) != 1.0) {
            ok = false;
            fail.append(" breakEven=").append(breakEvenCores(10, 40, 4, 0.8));
        }
        // 4. History windows by wall clock.
        History h = new History(8);
        for (int i = 0; i < 10; i++) {
            h.add(new Sample(i * 1000L, 50, i, 0, new double[G_COUNT], new int[G_COUNT]));
        }
        Window hw = h.compute(9_000, 2_500);   // samples at 7,8,9 s (ring kept the last 8)
        if (hw == null || hw.n != 3 || Math.abs(hw.serialAvg - 8.0) > 1e-9) {
            ok = false;
            fail.append(" history=").append(hw);
        }
        if (classify(new Thread("NestWorld-Domain-x")) != G_DOMAIN || classify(new Thread("Server thread")) != -1) {
            ok = false;
            fail.append(" classify");
        }
        LOGGER.info("[SERIAL-KPI SELF-TEST] {}{}", ok ? "PASS" : "FAIL", ok ? "" : fail.toString());
        return ok;
    }
}
