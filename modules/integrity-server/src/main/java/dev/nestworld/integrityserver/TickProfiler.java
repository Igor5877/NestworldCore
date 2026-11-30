package dev.nestworld.integrityserver;

import org.slf4j.LoggerFactory;
import jdk.jfr.Recording;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class TickProfiler implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("NestWorld Integrity");
    private static final long MAX_BYTES = 32L << 20;
    private static final int MAX_PROFILES = 8;
    private final Path root;
    private final CoreTelemetry core;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, command -> {
        var thread = new Thread(command, "NestWorld tick profiling");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean capturing;
    private Recording recording;

    TickProfiler(Path diagnosticsRoot, CoreTelemetry core) {
        root = diagnosticsRoot.resolve("tick-profiles");
        this.core = core;
        worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    boolean capturing() { return capturing; }

    boolean start(int seconds, Consumer<String> notify) {
        if (!busy.compareAndSet(false, true)) return false;
        worker.execute(() -> {
            try {
                Files.createDirectories(root);
                if (Files.getFileStore(root).getUsableSpace() < MAX_BYTES * 2) {
                    throw new IOException("Insufficient space for tick profile");
                }
                recording = new Recording();
                recording.setName("NestWorld tick profile");
                recording.setMaxSize(MAX_BYTES);
                recording.enable(ProfileTick.class).withoutStackTrace();
                recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(5));
                var initial = core == null ? Map.<CoreTelemetry.ModKey, CoreTelemetry.ModCost>of() : core.modCounters();
                recording.start();
                capturing = true;
                worker.schedule(() -> finish(notify, initial), seconds, TimeUnit.SECONDS);
            } catch (IOException | RuntimeException failure) {
                release();
                LOG.warn("Could not start tick profile", failure);
                notify.accept("Профіль тіків не запустився. Деталі в журналі сервера.");
            }
        });
        return true;
    }

    private void finish(Consumer<String> notify, Map<CoreTelemetry.ModKey, CoreTelemetry.ModCost> initial) {
        capturing = false;
        String id = "profile-" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID();
        Path stage = null;
        try {
            recording.stop();
            var current = core == null ? Map.<CoreTelemetry.ModKey, CoreTelemetry.ModCost>of() : core.modCounters();
            stage = Files.createTempDirectory(root, ".profile-");
            Path jfr = stage.resolve("ticks.jfr");
            recording.dump(jfr);
            if (Files.size(jfr) > MAX_BYTES) throw new IOException("Tick profile exceeds output limit");
            boolean html = true;
            try {
                TickProfileReport.write(jfr, stage.resolve("index.html"), modNames(), modDeltas(initial, current));
            } catch (IOException | RuntimeException failure) {
                html = false;
                Files.deleteIfExists(stage.resolve("index.html"));
                LOG.warn("Could not render tick profile; retaining raw JFR", failure);
            }
            trim();
            Path saved = root.resolve(id);
            Files.move(stage, saved, StandardCopyOption.ATOMIC_MOVE);
            LOG.info("Tick profile saved at {}", saved);
            notify.accept("Профіль збережено в nestworld-integrity/tick-profiles/" + id + "/"
                    + (html ? "index.html" : "ticks.jfr (HTML не сформовано)"));
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Could not save tick profile", failure);
            notify.accept("Не вдалося зберегти профіль тіків. Деталі в журналі сервера.");
        } finally {
            if (stage != null) {
                try {
                    remove(stage);
                } catch (IOException failure) {
                    LOG.warn("Could not remove temporary tick profile", failure);
                }
            }
            release();
        }
    }

    private static Map<String, String> modNames() {
        var modules = new HashMap<String, String>();
        ModList.get().getMods().forEach(mod -> modules.merge(mod.getOwningFile().getFile().getSecureJar().name(),
                mod.getModId(), (existing, id) -> existing + " / " + id));
        return modules;
    }

    private static List<TickProfileReport.ModDelta> modDeltas(Map<CoreTelemetry.ModKey, CoreTelemetry.ModCost> initial,
                                                              Map<CoreTelemetry.ModKey, CoreTelemetry.ModCost> current) {
        return current.entrySet().stream().map(entry -> {
            var key = entry.getKey();
            var before = initial.getOrDefault(key, new CoreTelemetry.ModCost(0, 0));
            return new TickProfileReport.ModDelta(key.mod(), key.kind(),
                    entry.getValue().ms() - before.ms(), entry.getValue().count() - before.count());
        }).filter(delta -> delta.count() > 0 && Double.isFinite(delta.ms()) && delta.ms() >= 0)
                .sorted(Comparator.comparingDouble(TickProfileReport.ModDelta::ms).reversed())
                .limit(30).toList();
    }

    private void trim() throws IOException {
        try (var entries = Files.list(root)) {
            var old = entries.filter(path -> path.getFileName().toString().startsWith("profile-"))
                    .filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(Path::getFileName).reversed())
                    .skip(MAX_PROFILES - 1).toList();
            for (Path path : old) remove(path);
        }
    }

    private static void remove(Path path) throws IOException {
        Files.deleteIfExists(path.resolve("index.html"));
        Files.deleteIfExists(path.resolve("ticks.jfr"));
        Files.deleteIfExists(path);
    }

    private void release() {
        capturing = false;
        try {
            if (recording != null) recording.close();
        } finally {
            recording = null;
            busy.set(false);
        }
    }

    @Override public void close() {
        worker.execute(this::release);
        worker.shutdown();
    }
}
