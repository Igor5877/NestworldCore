package net.nestworld.region;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;

/**
 * CORE-LOG-HOTPATH-001 (docs/contracts/STRESS-001-hot-path-logging.md conventions): moves periodic diagnostic log
 * WRITES off the tick threads. A log4j console/file append is synchronous and can block on the disk for seconds
 * (measured: a region thread inside {@code RegionChunkView.reportIfDue -> TerminalConsoleAppender -> FileOutputStream
 * .write} held its region lock while MAIN waited up to 1.45 s).
 *
 * <pre>
 * DiagReporter
 * Responsibility:
 *   One daemon thread "NestWorld-DiagReporter" that (a) writes diagnostic lines handed over by tick threads and
 *   (b) runs time-based diagnostic reports.
 * Does:
 *   - {@link #log}: the caller computes the (cheap) arguments; the formatting and the appender write happen on the
 *     reporter thread. Never blocks the caller: a full hand-off queue drops the line and counts it ({@link #dropped}).
 *   - {@link #every}: a periodic report task on the reporter thread.
 * Does NOT:
 *   - carry error/fault reporting (those stay synchronous at their call sites); guarantee ordering against lines the
 *     calling thread logs directly.
 * Threading:
 *   log/every -> any thread; tasks and writes -> the reporter thread (started lazily on first use).
 * Failure:
 *   a task or write that throws is caught and counted ({@link #failures}); the thread keeps running.
 * Lifecycle:
 *   process-wide daemon thread; never blocks JVM exit.
 * Flags:
 *   -Dnestworld.diagLogAsync=false writes on the calling thread again (rollback / negative control).
 * </pre>
 */
public final class DiagReporter {
    public static final boolean ASYNC = !"false".equalsIgnoreCase(System.getProperty("nestworld.diagLogAsync", "true"));
    static final int MAX_QUEUED = 10_000;
    static final LongAdder written = new LongAdder(), dropped = new LongAdder(), failures = new LongAdder();
    private static final AtomicInteger queued = new AtomicInteger();
    private static volatile ScheduledExecutorService exec;

    private DiagReporter() {}

    private static ScheduledExecutorService exec() {
        ScheduledExecutorService e = exec;
        if (e != null) return e;
        synchronized (DiagReporter.class) {
            if (exec == null) {
                exec = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "NestWorld-DiagReporter");
                    t.setDaemon(true);
                    t.setPriority(Thread.NORM_PRIORITY - 1);
                    return t;
                });
            }
            return exec;
        }
    }

    /** Hand a diagnostic line to the reporter thread (or write it here with {@code -Dnestworld.diagLogAsync=false}).
     *  Arguments must be immutable values (numbers, strings) — they are formatted later on another thread. */
    public static void log(Logger logger, Level level, String format, Object... args) {
        if (!ASYNC) {
            logger.log(level, format, args);
            written.increment();
            return;
        }
        if (queued.incrementAndGet() > MAX_QUEUED) {
            queued.decrementAndGet();
            dropped.increment();
            return;
        }
        try {
            exec().execute(() -> {
                queued.decrementAndGet();
                try {
                    logger.log(level, format, args);
                    written.increment();
                } catch (Throwable t) {
                    failures.increment();
                }
            });
        } catch (Throwable rejected) {
            queued.decrementAndGet();
            dropped.increment();
        }
    }

    /** Same, by logger name (call sites in patched vanilla classes). */
    public static void log(String loggerName, Level level, String format, Object... args) {
        log(org.apache.logging.log4j.LogManager.getLogger(loggerName), level, format, args);
    }

    /** Run {@code task} every {@code periodSec} seconds on the reporter thread ({@code periodSec <= 0}: never). */
    public static void every(long periodSec, Runnable task) {
        if (periodSec <= 0) return;
        exec().scheduleAtFixedRate(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                failures.increment();
            }
        }, periodSec, periodSec, TimeUnit.SECONDS);
    }

    public static String status() {
        return "diagReporter async=" + ASYNC + " written=" + written.sum() + " dropped=" + dropped.sum() + " queued=" + queued.get()
                + " failures=" + failures.sum();
    }
}
