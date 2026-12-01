package net.nestworld.region;

import org.slf4j.Logger;

/**
 * Guaranteed forced exit if the JVM is somehow still alive N seconds after a shutdown attempt
 * (crash-driven OR graceful {@code /stop}) — a safety net, not the primary shutdown path.
 *
 * <p><b>Why this exists</b>: {@code stopServer()} (world save, region-thread shutdown) is
 * expected to finish in well under this window even on a heavy modpack. Live-reproduced
 * 2026-09-23/24 on the skyblock-team-island-of-airisminhistory deployment: BOTH the
 * crash-driven path AND a plain graceful {@code /stop} hung indefinitely afterward with "Server
 * thread" fully finished but the JVM process still alive — root-caused via {@code jstack} to a
 * leaked NON-DAEMON thread pool from a third-party (or, in that specific case, first-party
 * {@code nestworld-mods-server}) mod's {@code Executors.newSingleThreadScheduledExecutor()} call
 * with no custom {@code ThreadFactory} (Java's default factory does not mark threads daemon).
 * Neither {@link Runtime#halt} being reachable nor the shutdown sequence completing matters if
 * something else already holds the JVM open — this watchdog exists precisely for "something we
 * don't control and can't enumerate" cases like that, not as a substitute for fixing the leak at
 * its source.
 *
 * <p>Only ONE call site previously armed this (the crash-catch block) — a graceful {@code /stop}
 * had zero protection and hung just as often in practice. This class is shared by both call
 * sites so a future third path (e.g. mod-loading failure) can arm the same guarantee with one
 * line instead of duplicating the sleep-then-halt logic a third time.
 */
public final class NestworldShutdownWatchdog {
    private NestworldShutdownWatchdog() {}

    private static final long DEFAULT_DELAY_MS =
            Long.getLong("nestworld.shutdownWatchdogMs", 90_000L);

    /**
     * Starts a daemon thread that force-halts the JVM after {@code delayMs} unless the JVM has
     * already exited naturally by then. Runs on a daemon thread so it can never itself be what
     * keeps the JVM alive; a normal/successful exit races it harmlessly (the process is gone
     * before the sleep elapses, so the thread simply never wakes to do anything).
     *
     * @param reason short label identifying WHICH shutdown path armed this (appears in the log
     *               line if it actually fires), e.g. {@code "crash-driven shutdown"} or
     *               {@code "graceful /stop"}.
     */
    public static void arm(String reason, Logger logger) {
        arm(reason, logger, DEFAULT_DELAY_MS);
    }

    /** STOP-SAVE-001 item 2: halt only when the save is not making progress (see {@link #armProgressAware}). */
    public static final boolean PROGRESS_AWARE =
            !"false".equalsIgnoreCase(System.getProperty("nestworld.shutdownWatchdogProgressAware", "true"));
    /** Hard upper bound from arming, below the owner's systemd stop timeout (240 s). */
    static final long HARD_LIMIT_MS = Long.getLong("nestworld.shutdownWatchdogHardMs", 200_000L);
    /** A chunk written within this window counts as "the save is still making progress". */
    static final long PROGRESS_WINDOW_MS = Long.getLong("nestworld.shutdownWatchdogProgressWindowMs", 15_000L);

    /**
     * STOP-SAVE-001 item 2: armed when the graceful stop begins (before the pre-stop save and the stopping handlers).
     * After the usual {@link #DEFAULT_DELAY_MS} it halts — unless chunks were written within the last
     * {@link #PROGRESS_WINDOW_MS} (a save is in progress), in which case it keeps waiting while progress continues, up
     * to {@link #HARD_LIMIT_MS} after arming. A stuck save or handler (no chunk writes) and leaked non-daemon threads
     * after a completed stop are halted at the usual delay, as before. With
     * {@code -Dnestworld.shutdownWatchdogProgressAware=false} it is the old fixed-delay timer.
     */
    public static void armProgressAware(String reason, Logger logger) {
        if (!PROGRESS_AWARE) {
            arm(reason, logger, DEFAULT_DELAY_MS);
            return;
        }
        final long armed = System.nanoTime();
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(DEFAULT_DELAY_MS);
                long extendedSince = 0;
                while (true) {
                    long now = System.nanoTime();
                    long sinceArmMs = (now - armed) / 1_000_000L;
                    long lastWrite = StopSave.lastChunkWriteNanos();
                    boolean progressing = lastWrite != 0 && (now - lastWrite) / 1_000_000L < PROGRESS_WINDOW_MS;
                    if (!progressing || sinceArmMs >= HARD_LIMIT_MS) {
                        logger.error("NestWorld: JVM still alive {}ms after a {} attempt (save progressing={}, chunks written={},"
                                + " hard limit {}ms) -- forcing exit", sinceArmMs, reason, progressing,
                                StopSave.chunksWritten(), HARD_LIMIT_MS);
                        Runtime.getRuntime().halt(1);
                    }
                    if (extendedSince == 0) {
                        extendedSince = now;
                        logger.warn("NestWorld: shutdown watchdog reached {}ms during a {} but the save is still writing chunks"
                                + " ({} so far) -- extending while it progresses (hard limit {}ms)", sinceArmMs, reason,
                                StopSave.chunksWritten(), HARD_LIMIT_MS);
                    }
                    Thread.sleep(1000L);
                }
            } catch (InterruptedException ignored) {
                // never interrupted in practice; returning leaves the JVM to exit normally
            }
        }, "NestWorld-Shutdown-Forced-Exit-Watchdog[" + reason + "]");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    public static void arm(String reason, Logger logger, long delayMs) {
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ignored) {
                return;
            }
            logger.error("NestWorld: JVM still alive {}ms after a {} attempt -- forcing exit "
                    + "(see orphaned-region-threads-crash-shutdown-gap; run jstack on a future "
                    + "hang to find the actual leaked non-daemon thread before it recurs)",
                    delayMs, reason);
            Runtime.getRuntime().halt(1);
        }, "NestWorld-Shutdown-Forced-Exit-Watchdog[" + reason + "]");
        watchdog.setDaemon(true);
        watchdog.start();
    }
}
