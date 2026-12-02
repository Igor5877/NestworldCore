package net.nestworld.region;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;

/**
 * CORE-LOG-HOTPATH-001 deterministic tests (plain Java + log4j-api; run standalone:
 * {@code java -cp <core classes>:<log4j-api> net.nestworld.region.LogHotpathTests}).
 * <ol>
 *   <li>ChunkViewDiag counters: 8 threads × 250 000 increments over 5 counters while another thread drains
 *       continuously — the sum of all drained windows equals the number of increments (no lost / double counts);</li>
 *   <li>report level: all-same-region window = DEBUG; any cross-region read or STALE fallback = INFO; WARN only above
 *       10 % STALE share of cross-region reads;</li>
 *   <li>DiagReporter.log never blocks the caller and accounts every line: written + dropped == calls.</li>
 * </ol>
 */
public final class LogHotpathTests {
    private LogHotpathTests() {}

    static String counters() throws Exception {
        int threads = 8, per = 250_000;
        AtomicLong[] c = {ChunkViewDiag.sameRegion, ChunkViewDiag.ghostZone, ChunkViewDiag.deepLockAcquired,
                ChunkViewDiag.deepLockTimedOut, ChunkViewDiag.deepLockInterrupted};
        ChunkViewDiag.drain();
        CountDownLatch start = new CountDownLatch(1), done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            final int tt = t;
            new Thread(() -> {
                try { start.await(); } catch (InterruptedException ignored) { }
                for (int i = 0; i < per; i++) c[(i + tt) % c.length].incrementAndGet();
                done.countDown();
            }).start();
        }
        long sum = 0, windows = 0;
        start.countDown();
        while (done.getCount() > 0) {
            ChunkViewDiag.Window w = ChunkViewDiag.drain();
            sum += w.total();
            windows++;
        }
        sum += ChunkViewDiag.drain().total();
        long expected = (long) threads * per;
        if (sum != expected) throw new AssertionError("drained " + sum + " != incremented " + expected);
        return "incremented=" + expected + " drained=" + sum + " over " + windows + " windows";
    }

    static String levels() {
        ChunkViewDiag.Window same = new ChunkViewDiag.Window(1000, 0, 0, 0, 0);
        ChunkViewDiag.Window cross = new ChunkViewDiag.Window(1000, 3, 0, 0, 0);
        ChunkViewDiag.Window staleLow = new ChunkViewDiag.Window(0, 95, 0, 5, 0);     // 5 % STALE
        ChunkViewDiag.Window staleHigh = new ChunkViewDiag.Window(0, 80, 0, 20, 0);   // 20 % STALE
        if (same.level() != Level.DEBUG || same.warn()) throw new AssertionError("same-region window must be DEBUG, no WARN");
        if (cross.level() != Level.INFO || cross.warn()) throw new AssertionError("cross window must be INFO, no WARN");
        if (staleLow.level() != Level.INFO || staleLow.warn()) throw new AssertionError("5% STALE: INFO, no WARN");
        if (!staleHigh.warn()) throw new AssertionError("20% STALE must WARN");
        return "same-region=DEBUG, cross=INFO, STALE 5%=INFO, STALE 20%=WARN";
    }

    static String reporter() throws Exception {
        var logger = LogManager.getLogger("NestWorld/LogHotpathTest");
        long w0 = DiagReporter.written.sum(), d0 = DiagReporter.dropped.sum();
        int threads = 4, per = 5_000;
        CountDownLatch done = new CountDownLatch(threads);
        long t0 = System.nanoTime();
        for (int t = 0; t < threads; t++) {
            new Thread(() -> {
                for (int i = 0; i < per; i++) DiagReporter.log(logger, Level.TRACE, "line {}", i);
                done.countDown();
            }).start();
        }
        done.await();
        long callerMs = (System.nanoTime() - t0) / 1_000_000;
        long deadline = System.currentTimeMillis() + 10_000;
        while (DiagReporter.written.sum() - w0 + DiagReporter.dropped.sum() - d0 < (long) threads * per
                && System.currentTimeMillis() < deadline) Thread.sleep(5);
        long written = DiagReporter.written.sum() - w0, dropped = DiagReporter.dropped.sum() - d0;
        if (written + dropped != (long) threads * per) throw new AssertionError("written " + written + " + dropped " + dropped);
        return "calls=" + threads * per + " written=" + written + " dropped=" + dropped + " callerMs=" + callerMs;
    }

    public static void main(String[] args) throws Exception {
        boolean ok = true;
        for (String n : new String[] {"counters", "levels", "reporter"}) {
            try {
                String r = n.equals("counters") ? counters() : n.equals("levels") ? levels() : reporter();
                System.out.println("PASS " + n + " — " + r);
            } catch (Throwable t) {
                ok = false;
                System.out.println("FAIL " + n + " — " + t);
            }
        }
        System.out.println(ok ? "LOG HOTPATH TESTS: PASS" : "LOG HOTPATH TESTS: FAIL");
        System.exit(ok ? 0 : 1);
    }
}
