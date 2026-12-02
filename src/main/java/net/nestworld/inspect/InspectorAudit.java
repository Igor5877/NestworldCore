package net.nestworld.inspect;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Audit log of every settings change made through the inspector (owner decision 2026-11-30 #7: who, what, when,
 * old → new). One line per attempt, accepted or refused, appended to {@code logs/nestworld-inspector-audit.log}
 * (relative to the server directory) by a single daemon thread — never on a tick thread.
 *
 * <pre>
 * 2026-12-02T18:01:02.345+02:00 player=Igor uuid=… op=4 action=pinSession.add target=botania old=- new=session result=ok
 * </pre>
 * Values are sanitised (no spaces/newlines; at most 120 chars each). The line is also written to the server log at
 * INFO under logger {@code NestWorld/InspectorAudit}. Failure to write the file is logged once per minute and counted;
 * the action itself is not undone (the change already happened on MAIN).
 */
public final class InspectorAudit {
    private InspectorAudit() {}

    private static final Logger LOGGER = LogManager.getLogger("NestWorld/InspectorAudit");
    static volatile Path file = Path.of("logs", "nestworld-inspector-audit.log");
    static final AtomicLong written = new AtomicLong(), failures = new AtomicLong(), dropped = new AtomicLong();
    private static volatile long lastFailureLogMs;
    private static final ExecutorService EXEC = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(1024), r -> {
                Thread t = new Thread(r, "NestWorld-InspectorAudit");
                t.setDaemon(true);
                return t;
            }, (r, ex) -> dropped.incrementAndGet());

    /** Formats now (caller's thread: cheap string work) and appends off-thread. */
    public static void record(String player, String uuid, int opLevel, String action, String target, String oldValue,
            String newValue, String result) {
        String line = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) + " player=" + clean(player)
                + " uuid=" + clean(uuid) + " op=" + opLevel + " action=" + clean(action) + " target=" + clean(target)
                + " old=" + clean(oldValue) + " new=" + clean(newValue) + " result=" + clean(result);
        EXEC.execute(() -> append(line));
    }

    private static void append(String line) {
        LOGGER.info(line);
        try {
            Path f = file;
            Path dir = f.getParent();
            if (dir != null) Files.createDirectories(dir);
            Files.writeString(f, line + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
            written.incrementAndGet();
        } catch (IOException | RuntimeException e) {
            failures.incrementAndGet();
            long now = System.currentTimeMillis();
            if (now - lastFailureLogMs > 60_000) {
                lastFailureLogMs = now;
                LOGGER.warn("inspector audit: cannot write {}: {}", file, e.toString());
            }
        }
    }

    static String clean(String s) {
        if (s == null || s.isEmpty()) return "-";
        StringBuilder sb = new StringBuilder(Math.min(s.length(), 120));
        for (int i = 0; i < s.length() && sb.length() < 120; i++) {
            char c = s.charAt(i);
            sb.append(Character.isWhitespace(c) || c < 0x20 || c == '=' ? '_' : c);
        }
        return sb.toString();
    }

    /** Test hook: wait until queued lines are written (≤ timeoutMs). */
    static boolean flush(long timeoutMs) {
        try {
            return EXEC.submit(() -> { }).get(timeoutMs, TimeUnit.MILLISECONDS) == null;
        } catch (Exception e) {
            return false;
        }
    }
}
