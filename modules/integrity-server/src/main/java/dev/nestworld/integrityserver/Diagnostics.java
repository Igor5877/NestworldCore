package dev.nestworld.integrityserver;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import org.slf4j.LoggerFactory;
import net.nestworld.module.PlayerReport;
import net.nestworld.module.PlayerReportReply;
import net.nestworld.module.ReportClock;
import jdk.jfr.Recording;
import net.minecraft.SharedConstants;
import net.minecraftforge.versions.forge.ForgeVersion;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;

final class Diagnostics implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("NestWorld Integrity");
    private static final int TICK_LIMIT = 1200;
    private static final long JFR_LIMIT = 32L << 20;
    private static final long MAX_DUMP_BYTES = 64L << 20;
    private static final int MAX_SNAPSHOTS = 8;
    private static final int MAX_REPORTS = 24;
    private static final long REPORT_INTERVAL_NS = Duration.ofSeconds(5).toNanos();
    private static final long SLOW_TICK_NS = Duration.ofMillis(200).toNanos();
    private static final long AUTO_INTERVAL_NS = Duration.ofMinutes(2).toNanos();
    private static final Gson JSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    /** The report token lets the owner check status and add files from the game; only this report, 3 file kinds. */
    private static final Duration GRANT_LIFETIME = Duration.ofDays(30);

    private final Path root;
    private final String bootId = UUID.randomUUID().toString();
    private final long startTime = System.nanoTime();
    private final long[] ticks = new long[TICK_LIMIT];
    private final DiagnosticEvents events = new DiagnosticEvents();
    private final CoreTelemetry core;
    private final TickProfiler profiler;
    private final Recorder reportTimeline;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "NestWorld server diagnostics");
        thread.setDaemon(true);
        return thread;
    });
    // The server thread owns tick counters and the worker owns the JFR session.
    private long tickStart, sampleCount, slowCount, lastAutomatic;
    private int nextTick, count, slowStreak;
    private Recording recording;
    private long lastReport, timelineStart;
    private ProfileTick profileTick;
    private volatile String jfrState = "запускається";
    private volatile boolean active;

    /** Item journal of this module, set once the itemJournal subscription is live; null without it. */
    volatile ReportWriter journal;

    private Set<String> exportJournal(UUID player, Path directory) {
        ReportWriter writer = journal;
        if (writer == null) return Set.of();
        try {
            return writer.export(player, directory);
        } catch (IOException | RuntimeException error) {
            LOG.warn("Item journal export failed; the report is saved without it", error);
            return Set.of();
        }
    }

    Diagnostics(Path root, CoreTelemetry core) {
        this.root = root;
        this.core = core;
        this.profiler = new TickProfiler(root, core);
        this.reportTimeline = new Recorder(root, Recorder.Side.SERVER);
        if (Boolean.parseBoolean(System.getProperty("nestworld.diagnostics.tickWork", "true"))) {
            reportTimeline.enableWorkSampling(WorkOwners.modules());
        }
        DiagnosticEvents.activate(events);
        lastAutomatic = startTime;
        io.execute(() -> {
            try {
                var session = new Recording();
                try {
                    session.setName("NestWorld Integrity server");
                    session.setMaxAge(Duration.ofMinutes(3));
                    session.setMaxSize(JFR_LIMIT);
                    session.enable("jdk.GarbageCollection");
                    session.enable("jdk.GCHeapSummary");
                    session.enable("jdk.CPULoad").withPeriod(Duration.ofSeconds(1));
                    session.start();
                    recording = session;
                    jfrState = "працює";
                } catch (RuntimeException error) {
                    session.close();
                    throw error;
                }
            } catch (RuntimeException error) {
                jfrState = "недоступний";
                LOG.warn("Integrity server JFR is unavailable; tick summaries remain enabled", error);
            } finally {
                active = true;
                LOG.info("Integrity diagnostics ready (JFR: {}, snapshot directory: {})", jfrState, root);
            }
        });
    }

    void tickStarted(long now) {
        tickStart = now;
        timelineStart = reportTimeline.time();
        reportTimeline.beginTickWork(sampleCount + 1);
        if (profiler.capturing()) {
            profileTick = new ProfileTick();
            profileTick.tick = sampleCount + 1;
            profileTick.begin();
        }
    }

    void tickEnded(long now) {
        if (tickStart == 0) return;
        if (profileTick != null) {
            profileTick.commit();
            profileTick = null;
        }
        long elapsed = now - tickStart;
        tickStart = 0;
        ticks[nextTick] = elapsed;
        nextTick = (nextTick + 1) % TICK_LIMIT;
        count = Math.min(TICK_LIMIT, count + 1);
        sampleCount++;
        reportTimeline.timed(Recorder.Kind.TICK, sampleCount, timelineStart, reportTimeline.time());
        if (sampleCount % 20 == 0 || elapsed >= SLOW_TICK_NS) DiagnosticEvents.serverTick(sampleCount, elapsed);
        if (core != null && sampleCount % 100 == 0) core.sample(sampleCount);
        if (elapsed < SLOW_TICK_NS) {
            slowStreak = 0;
            return;
        }
        slowCount++;
        if (++slowStreak >= 3 && now - lastAutomatic >= AUTO_INTERVAL_NS
                && dump("slow_ticks", message -> LOG.info("{}", message))) {
            lastAutomatic = now;
        }
    }

    String status() {
        long[] sorted = Arrays.copyOf(ticks, count);
        Arrays.sort(sorted);
        return String.format(Locale.ROOT, "Integrity | JFR %s | тіків %d | p95 %.1f мс | повільних %d%s",
                jfrState, sampleCount, percentile(sorted, .95), slowCount, pending.get() ? " | знімок готується" : "");
    }

    boolean profile(int seconds, Consumer<String> notify) {
        return active && profiler.start(seconds, notify);
    }

    boolean dump(String trigger, Consumer<String> notify) {
        if (!active || !pending.compareAndSet(false, true)) return false;
        TickSnapshot tickSnapshot = snapshot();
        String id = "snapshot-" + tickSnapshot.timestamp().toEpochMilli() + "-" + UUID.randomUUID();
        io.execute(() -> {
            try {
                boolean jfr = write(root, id, trigger, tickSnapshot, null, null);
                notify.accept("Знімок сервера збережено: " + id + (jfr ? "" : " (лише метрики тіків)"));
            } catch (IOException | RuntimeException error) {
                LOG.warn("Could not save Integrity server snapshot", error);
                notify.accept("Не вдалося зберегти знімок. Деталі у журналі сервера.");
            } finally {
                pending.set(false);
            }
        });
        return true;
    }

    ReportClock clock(UUID probe) {
        long received = reportTimeline.time();
        long tick = sampleCount + (tickStart == 0 ? 0 : 1);
        reportTimeline.serverMark(tick, received, probe);
        return new ReportClock(reportTimeline.bootId(), tick, received, reportTimeline.time());
    }

    private record Outcome(boolean accepted, String number, String message, String grant) {}

    /** Server thread: snapshots now, writes on the I/O worker, answers through {@code reply} from there. */
    boolean submit(PlayerReport report, PlayerReportReply reply) {
        if (!active || !pending.compareAndSet(false, true)) return false;
        TickSnapshot tickSnapshot = snapshot();
        Recorder.ReportWindow serverTimeline = reportTimeline.reportWindow();
        io.execute(() -> {
            try {
                Outcome outcome = saveReport(report, tickSnapshot, new ReportFiles(serverTimeline, report.clientTimeline(),
                        report.clientFreezes(), report.clientAcceptsGrant() ? createAccess() : null));
                if (outcome.grant() != null) reply.grant(outcome.grant());
                reply.receipt(outcome.accepted(), outcome.number(), outcome.message());
            } catch (IOException | RuntimeException error) {
                LOG.warn("Could not save player report {}", report.reportId(), error);
                reply.receipt(false, "", "Сервер не зберіг звіт. Спробуй ще раз.");
            } finally {
                pending.set(false);
            }
        });
        return true;
    }

    private Outcome saveReport(PlayerReport report, TickSnapshot ticks, ReportFiles files) throws IOException {
        UUID player = report.player();
        Path reports = root.resolve("reports");
        String id = player + "-" + report.reportId();
        Path saved = reports.resolve(id);
        String number = "NW-" + report.reportId();
        boolean jfr;
        if (Files.isRegularFile(saved.resolve("report.json"))) {
            jfr = Files.isRegularFile(saved.resolve("server.jfr"));
        } else {
            if (lastReport != 0 && System.nanoTime() - lastReport < REPORT_INTERVAL_NS)
                return new Outcome(false, "", "Зачекай кілька секунд і спробуй ще раз.", null);
            Files.createDirectories(reports);
            try (var folders = Files.list(reports)) {
                if (folders.limit(MAX_REPORTS).count() >= MAX_REPORTS)
                    return new Outcome(false, "", "Сховище звітів заповнене. Звернись до адміністратора.", null);
            }
            var text = Map.of("number", number, "playerUuid", player.toString(), "clientReportId", report.reportId().toString(),
                    "category", report.category(), "title", report.title(), "steps", report.steps(),
                    "expected", report.expected(), "actual", report.actual());
            jfr = write(reports, id, "player_report", ticks, text, files);
            lastReport = System.nanoTime();
        }
        String grant = null;
        if (report.clientAcceptsGrant()) {
            Path token = saved.resolve(".upload-token");
            if (Files.isRegularFile(token) && Files.size(token) == 64
                    && Files.getLastModifiedTime(token).toInstant().plus(GRANT_LIFETIME).isAfter(Instant.now())) {
                grant = Files.readString(token);
            }
        }
        return new Outcome(true, number,
                jfr ? "Сервер додав свій знімок JFR." : "Сервер зберіг статистику тіків. JFR недоступний.", grant);
    }

    private TickSnapshot snapshot() {
        return new TickSnapshot(Instant.now(), System.nanoTime() - startTime, Arrays.copyOf(ticks, count),
                sampleCount, slowCount, events.boundary());
    }

    private boolean write(Path directory, String id, String trigger, TickSnapshot ticks, Map<String, String> report, ReportFiles files)
            throws IOException {
        Files.createDirectories(directory);
        if (Files.getFileStore(directory).getUsableSpace() < MAX_DUMP_BYTES * 2)
            throw new IOException("Insufficient space for server diagnostics");
        Path stage = Files.createTempDirectory(directory, ".snapshot-");
        Path jfrFile = stage.resolve("server.jfr");
        String jfr = "unavailable";
        try {
            if (recording != null) {
                try (var copy = recording.copy(true)) {
                    copy.dump(jfrFile);
                    if (Files.size(jfrFile) > MAX_DUMP_BYTES) throw new IOException("JFR exceeds snapshot size limit");
                    jfr = "server.jfr";
                } catch (IOException | RuntimeException error) {
                    Files.deleteIfExists(jfrFile);
                    LOG.warn("Could not capture JFR; writing tick summary", error);
                }
            }
            long[] sample = ticks.sample();
            Arrays.sort(sample);
            var tickSummary = Map.of("samples", sample.length,
                    "p50Ms", percentile(sample, .50), "p95Ms", percentile(sample, .95),
                    "p99Ms", percentile(sample, .99), "maxMs", percentile(sample, 1),
                    "totalTicks", ticks.total(), "ticksOver200Ms", ticks.slow());
            DiagnosticEvents.Window window = events.window(ticks.eventBoundary());
            try (BufferedWriter output = Files.newBufferedWriter(stage.resolve("events.jsonl"))) {
                for (var event : window.events()) {
                    output.write(JSON.toJson(event));
                    output.newLine();
                }
            }
            var timeline = Map.of("file", "events.jsonl", "received", window.events().size(), "missing", window.missing(),
                    "beforeWindow", window.beforeWindow(), "sourceTrust", "GUEST_DECLARED", "clockUncertainty", "unknown");
            var metadata = new HashMap<String, Object>(Map.of("bootId", bootId, "trigger", trigger, "capturedAt", ticks.timestamp().toString(),
                    "elapsedNs", ticks.elapsed(), "minecraft", SharedConstants.getCurrentVersion().getName(),
                    "forge", ForgeVersion.getVersion(), "ticks", tickSummary, "jfr", jfr, "timeline", timeline));
            if (files != null) writeReportFiles(stage, files, metadata);
            if (report != null) addJournal(stage, UUID.fromString(report.get("playerUuid")), metadata);
            Files.writeString(stage.resolve("summary.json"), JSON.toJson(metadata));
            if (report == null) trim();
            else Files.writeString(stage.resolve("report.json"), JSON.toJson(report));
            Files.move(stage, directory.resolve(id), StandardCopyOption.ATOMIC_MOVE);
            LOG.info("Integrity snapshot saved: {}/{}", directory, id);
            return !"unavailable".equals(jfr);
        } finally {
            Files.deleteIfExists(stage.resolve("summary.json"));
            Files.deleteIfExists(stage.resolve("report.json"));
            Files.deleteIfExists(stage.resolve("events.jsonl"));
            Files.deleteIfExists(stage.resolve("client-ticks.jsonl"));
            Files.deleteIfExists(stage.resolve("server-ticks.jsonl"));
            Files.deleteIfExists(stage.resolve(".upload-token"));
            Files.deleteIfExists(stage.resolve("item-journal.jsonl"));
            Files.deleteIfExists(stage.resolve("client-freezes.json"));
            Files.deleteIfExists(stage.resolve("server-log.jsonl"));
            deleteSections(stage);
            Files.deleteIfExists(jfrFile);
            Files.deleteIfExists(stage);
        }
    }

    private void writeReportFiles(Path stage, ReportFiles files, Map<String, Object> metadata) throws IOException {
        byte[] server = files.server().jsonl();
        if (server.length <= Gzip.MAX_TIMELINE) {
            Files.write(stage.resolve("server-ticks.jsonl"), server);
            metadata.put("serverTicks", "server-ticks.jsonl");
        }
        if (files.client() != null) {
            try {
                byte[] bytes = Gzip.decompress(files.client(), Gzip.MAX_TIMELINE);
                String body = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                int end = body.indexOf('\n');
                if (end < 0 || end > 1024) throw new IOException("Missing client timeline header");
                var header = JsonParser.parseString(body.substring(0, end)).getAsJsonObject();
                if (header.get("schema").getAsInt() != 1 || !"CLIENT".equals(header.get("side").getAsString()))
                    throw new IOException("Invalid client timeline header");
                Files.write(stage.resolve("client-ticks.jsonl"), bytes);
                metadata.put("clientTicks", "client-ticks.jsonl");
            } catch (IOException | RuntimeException failure) {
                Files.deleteIfExists(stage.resolve("client-ticks.jsonl"));
                LOG.debug("Ignoring invalid client diagnostic timeline");
            }
        }
        if (files.freezes() != null) {
            try {
                byte[] bytes = Gzip.decompress(files.freezes(), Gzip.MAX_FREEZES);
                String body = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                var root = JsonParser.parseString(body).getAsJsonObject();
                if (root.get("schema").getAsInt() != 1 || !root.get("freezes").isJsonArray())
                    throw new IOException("Invalid client freeze record");
                Files.write(stage.resolve("client-freezes.json"), bytes);
                metadata.put("clientFreezes", "client-freezes.json");
            } catch (IOException | RuntimeException failure) {
                Files.deleteIfExists(stage.resolve("client-freezes.json"));
                LOG.debug("Ignoring invalid client freeze record");
            }
        }
        if (files.access() != null) {
            Files.writeString(stage.resolve(".upload-token"), files.access().token());
            metadata.put("attachmentGrant", Map.of("hash", files.access().hash(), "until", files.access().expiry()));
        }
    }

    /** Adds Core's item journal and server log excerpt when the integrity-journal module is running. */
    private void addJournal(Path stage, UUID player, Map<String, Object> metadata) {
        Set<String> added = exportJournal(player, stage);
        if (added.contains("item-journal.jsonl")) metadata.put("itemJournal", "item-journal.jsonl");
        if (added.contains("server-log.jsonl")) metadata.put("serverLog", "server-log.jsonl");
        Set<String> sections = exportSections(player, stage);
        if (!sections.isEmpty()) metadata.put("reportSections", List.copyOf(sections));
    }

    /**
     * Core's read-only report sections (report-<id>.json, e.g. report-ae2.netdiag.json). Runs on the I/O worker and
     * waits at most 400 ms for the server thread (IntegrityReports.SECTIONS_WAIT_MS); a late result is left out.
     * On a Core without ReportSections the report is saved as before.
     */
    private static Set<String> exportSections(UUID player, Path stage) {
        try {
            return net.nestworld.diagnostics.journal.IntegrityReports.exportSections(player, stage);
        } catch (RuntimeException | LinkageError olderCore) {
            LOG.debug("Report sections unavailable on this Core", olderCore);
            return Set.of();
        }
    }

    /** Removes report-*.json left in a stage directory that was not moved (failure path). */
    private static void deleteSections(Path stage) throws IOException {
        if (!Files.isDirectory(stage, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.list(stage)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (name.startsWith("report-") && name.endsWith(".json")) Files.deleteIfExists(file);
            }
        }
    }

    /** Operator export of one player's journal without a report; written under journal-exports/. */
    boolean exportJournal(UUID player, String label, Consumer<String> notify) {
        if (!active || journal == null || !pending.compareAndSet(false, true)) return false;
        io.execute(() -> {
            try {
                Path exports = root.resolve("journal-exports");
                Files.createDirectories(exports);
                Path target = exports.resolve(label + "-" + Instant.now().toEpochMilli());
                Files.createDirectory(target);
                Set<String> files = exportJournal(player, target);
                if (files.isEmpty()) {
                    Files.deleteIfExists(target);
                    notify.accept("Журнал порожній або модуль integrity-journal не працює.");
                } else {
                    notify.accept("Журнал збережено: " + target + " " + files);
                }
                try (var old = Files.list(exports)) {
                    var sorted = old.filter(path -> Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                            .sorted(java.util.Comparator.comparing(Path::toString)).toList();
                    for (Path stale : sorted.subList(0, Math.max(0, sorted.size() - 16))) {
                        try (var inside = Files.list(stale)) {
                            for (Path file : inside.toList()) Files.deleteIfExists(file);
                        }
                        Files.deleteIfExists(stale);
                    }
                }
            } catch (IOException | RuntimeException error) {
                LOG.warn("Could not export the item journal", error);
                notify.accept("Не вдалося зберегти журнал. Деталі в лозі сервера.");
            } finally {
                pending.set(false);
            }
        });
        return true;
    }

    private static Access createAccess() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
            return new Access(token, hash, Instant.now().plus(GRANT_LIFETIME).getEpochSecond());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Access(String token, String hash, long expiry) {}
    private record ReportFiles(Recorder.ReportWindow server, byte[] client, byte[] freezes, Access access) {}

    private void trim() throws IOException {
        try (var files = Files.list(root)) {
            var old = files.filter(path -> path.getFileName().toString().startsWith("snapshot-"))
                    .filter(path -> Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(Path::getFileName).reversed())
                    .skip(MAX_SNAPSHOTS - 1L).toList();
            for (Path path : old) {
                Files.deleteIfExists(path.resolve("summary.json"));
                Files.deleteIfExists(path.resolve("server.jfr"));
                Files.deleteIfExists(path.resolve("events.jsonl"));
                Files.delete(path);
            }
        }
    }

    private static double percentile(long[] values, double part) {
        return values.length == 0 ? 0 : values[(int) Math.ceil(values.length * part) - 1] / 1_000_000.0;
    }

    private record TickSnapshot(Instant timestamp, long elapsed, long[] sample, long total, long slow, long eventBoundary) {}

    @Override public void close() {
        active = false;
        profiler.close();
        reportTimeline.close();
        DiagnosticEvents.activate(null);
        io.execute(() -> {
            if (recording != null) recording.close();
        });
        io.shutdown();
    }
}
