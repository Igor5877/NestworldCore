package net.nestworld.compat.ae2.glue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * MEK-GUARD interplay instruments (rig only):
 * <ul>
 * <li>{@code ae2LockWaitLog}: every AE2 lock wait (P(G), ChestGuard local lock) longer than 100 ms is appended to
 *     {@code logs/ae2-lock-waits.log} with the waiter's and the holder's stacks; contended waits whose waiter stack is
 *     inside Mekanism transmitter code (S/L1 possibly held) are counted;</li>
 * <li>{@code stallDump}: a server tick that has not advanced for 5 s ⇒ a full thread dump with lock owners to
 *     {@code logs/ae2-stall-dumps.log} (once per stall).</li>
 * </ul>
 * Behaviour is unchanged: a timed first attempt then the same blocking acquisition.
 */
public final class LockWaits {
    private LockWaits() {}
    public static final boolean ON = net.nestworld.compat.ae2.glue.RigTools.flag("ae2LockWaitLog");
    public static final boolean STALL = net.nestworld.compat.ae2.glue.RigTools.flag("stallDump");
    static final long LONG_NS = TimeUnit.MILLISECONDS.toNanos(100);
    static final LongAdder contendedInMekNonMain = new LongAdder(), contendedInMekWhileWorkerParked = new LongAdder(), contended = new LongAdder(), contendedInMekTx = new LongAdder(), longWaits = new LongAdder(), stalls = new LongAdder();
    static volatile long maxWaitNs;
    static final java.util.Map<String, LongAdder> PARKED_BY = new java.util.concurrent.ConcurrentHashMap<>();
    static final java.util.List<String> PARKED_SAMPLES = new java.util.ArrayList<>();

    /** Non-MAIN blocking acquisition with logging. {@code holder} may be null. */
    /** always on (contention slow path only): a non-MAIN, non-worker thread blocks on an AE2 lock while the worker is
     *  parked in a synchronous MAIN call — one edge of the MAIN-blocked cycle class (§17). */
    public static final LongAdder foreignWaitWhileParked = new LongAdder();

    public static void lock(ReentrantLock l, java.util.function.Supplier<Thread> holder, String site) {
        if (!ON) {
            if (!l.tryLock()) {
                if (MainService.workerParked && !GridWorker.isWorkerThread() && !Ae2Compat.onMainThread()) foreignWaitWhileParked.increment();
                l.lock();
            }
            return;
        }
        if (l.tryLock()) return;
        if (MainService.workerParked && !GridWorker.isWorkerThread() && !Ae2Compat.onMainThread()) foreignWaitWhileParked.increment();
        contend();
        long t0 = System.nanoTime();
        try {
            if (l.tryLock(100, TimeUnit.MILLISECONDS)) { done(t0); return; }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        longWait(site, holder == null ? null : holder.get());
        l.lock();
        done(t0);
    }

    public static void contend() {
        if (!ON) return;
        contended.increment();
        boolean mek = StackWalker.getInstance().walk(s -> s.anyMatch(f -> f.getClassName().startsWith("mekanism.common.content.network")
                || f.getClassName().contains("ForeignGuard") || f.getClassName().startsWith("mekanism.common.content.transporter")));
        if (mek) { contendedInMekTx.increment(); if (!Ae2Compat.onMainThread()) contendedInMekNonMain.increment(); }
        if (mek && MainService.workerParked) {
            contendedInMekWhileWorkerParked.increment();
            String w = StackWalker.getInstance().walk(st -> st.skip(1).limit(26)
                    .map(f -> f.getClassName().replaceAll(".*\\.", "") + "." + f.getMethodName() + ":" + f.getLineNumber())
                    .filter(n -> !n.contains("mixinextras") && !n.contains("$$Lambda")).collect(java.util.stream.Collectors.joining(" < ")));
            String key = Thread.currentThread().getName().replaceAll("[0-9]+", "#") + " | " + w.replaceAll(":[0-9]+", "");
            PARKED_BY.computeIfAbsent(key.length() > 400 ? key.substring(0, 400) : key, k -> new LongAdder()).increment();
            synchronized (PARKED_SAMPLES) { if (PARKED_SAMPLES.size() < 4) PARKED_SAMPLES.add(Thread.currentThread().getName() + " " + w + " | parkedCall=" + MainService.parkedKey); }
        }
    }

    public static void done(long t0) {
        long d = System.nanoTime() - t0;
        if (d > maxWaitNs) maxWaitNs = d;
    }

    /** a wait crossed 100 ms (call once per wait) */
    public static void longWait(String site, Thread holder) {
        if (!ON) return;
        longWaits.increment();
        StringBuilder sb = new StringBuilder("=== ").append(java.time.LocalTime.now()).append(" AE2 lock wait > 100 ms at ").append(site)
                .append(" waiter=").append(Thread.currentThread().getName()).append('\n');
        for (StackTraceElement e : Thread.currentThread().getStackTrace()) sb.append("    ").append(e).append('\n');
        sb.append("  holder=").append(holder == null ? "?" : holder.getName()).append('\n');
        if (holder != null) { int n = 0; for (StackTraceElement e : holder.getStackTrace()) { if (n++ > 64) break; sb.append("    ").append(e).append('\n'); } }
        append("logs/ae2-lock-waits.log", sb.toString());
    }

    static synchronized void append(String file, String text) {
        try { Files.writeString(Path.of(file), text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
        catch (Exception ignored) {}
    }

    public static void startStallWatch(net.minecraft.server.MinecraftServer server) {
        if (!STALL) return;
        Thread t = new Thread(() -> {
            int last = -1; long since = System.nanoTime(); boolean dumped = false;
            while (server.isRunning()) {
                try { Thread.sleep(500); } catch (InterruptedException e) { return; }
                int now = server.getTickCount();
                if (now != last) { last = now; since = System.nanoTime(); dumped = false; continue; }
                if (!dumped && System.nanoTime() - since > TimeUnit.SECONDS.toNanos(5)) {
                    dumped = true; stalls.increment();
                    StringBuilder sb = new StringBuilder("=== ").append(java.time.LocalTime.now()).append(" tick ").append(now).append(" stalled > 5 s\n");
                    for (var ti : java.lang.management.ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
                        sb.append('"').append(ti.getThreadName()).append("\" ").append(ti.getThreadState());
                        if (ti.getLockName() != null) sb.append(" on ").append(ti.getLockName()).append(" owned by ").append(ti.getLockOwnerName());
                        sb.append('\n');
                        StackTraceElement[] st = ti.getStackTrace();
                        for (int i = 0; i < Math.min(48, st.length); i++) sb.append("    ").append(st[i]).append('\n');
                    }
                    append("logs/ae2-stall-dumps.log", sb.toString());
                }
            }
        }, "nw-ae2-stall-watch");
        t.setDaemon(true);
        t.start();
    }

    static String parkedSamples() {
        StringBuilder sb = new StringBuilder("{");
        PARKED_BY.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue().sum(), x.getValue().sum())).limit(6)
                .forEach(e -> sb.append(e.getValue().sum()).append(" × ").append(e.getKey()).append(" ;; "));
        synchronized (PARKED_SAMPLES) { sb.append("} samples=").append(PARKED_SAMPLES); }
        return sb.toString();
    }

    public static String status() {
        return "ae2LockWaits{on=" + ON + " contended=" + contended.sum() + " contendedInMekTransmitterCode=" + contendedInMekTx.sum()
                + " contendedInMekNonMain=" + contendedInMekNonMain.sum() + " contendedInMekWhileWorkerParked=" + contendedInMekWhileWorkerParked.sum() + " longWaits(>100ms)=" + longWaits.sum() + " maxWaitMs=" + maxWaitNs / 1_000_000 + " stallDumps(must be 0)=" + stalls.sum() + " parkedContentionSamples=" + parkedSamples() + "}";
    }
}
