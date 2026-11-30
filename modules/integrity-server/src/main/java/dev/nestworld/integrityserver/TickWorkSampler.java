package dev.nestworld.integrityserver;

import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.StackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class TickWorkSampler implements AutoCloseable {
    private static final String TICK_EVENT = "nestworld.integrity.TickWork";
    private static final Pattern UNSAFE = Pattern.compile("[^a-zA-Z0-9_.$<>:/+ -]");
    private final Map<String, String> moduleOwners;
    private final String boot;
    private Recording recording;
    private volatile boolean active;
    private boolean closed;
    private TickSpan tick;

    TickWorkSampler(String boot, Map<String, String> moduleOwners) {
        this.boot = boot;
        this.moduleOwners = moduleOwners;
    }

    synchronized void initialize() {
        if (closed) return;
        Recording session = null;
        try {
            session = new Recording();
            session.setName("NestWorld observed tick work");
            session.setMaxAge(Duration.ofSeconds(45));
            session.setMaxSize(8L << 20);
            session.enable(TickSpan.class).withoutStackTrace();
            session.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(5));
            session.start();
            recording = session;
            active = true;
        } catch (RuntimeException error) {
            if (session != null) session.close();
        }
    }

    void start(long number) {
        if (!active) return;
        tick = new TickSpan();
        tick.boot = boot;
        tick.number = number;
        tick.begin();
    }

    void finish(long number) {
        if (tick != null && tick.number == number) tick.commit();
        tick = null;
    }

    synchronized Map<Long, Work> snapshot(Set<Long> wanted) {
        if (recording == null || wanted.isEmpty()) return Map.of();
        try {
            var path = Files.createTempFile("nw-tick-work-", ".jfr");
            try {
                try (var copy = recording.copy(true)) {
                    copy.dump(path);
                }
                return read(path, wanted);
            } finally {
                Files.deleteIfExists(path);
            }
        } catch (IOException | RuntimeException failure) {
            return Map.of();
        }
    }

    private Map<Long, Work> read(java.nio.file.Path path, Set<Long> wanted) throws IOException {
        var ticks = new ArrayList<Tick>();
        var samples = new ArrayList<Sample>();
        try (var reader = new RecordingFile(path)) {
            while (reader.hasMoreEvents()) {
                var event = reader.readEvent();
                switch (event.getEventType().getName()) {
                    case TICK_EVENT -> {
                        long number = event.getLong("number");
                        if (boot.equals(event.getString("boot")) && wanted.contains(number)) {
                            ticks.add(new Tick(number, event.getStartTime(), event.getEndTime(), event.getThread().getJavaThreadId()));
                        }
                    }
                    case "jdk.ExecutionSample" -> {
                        var thread = event.<RecordedThread>getValue("sampledThread");
                        var stack = event.getStackTrace();
                        if (thread == null || stack == null) continue;
                        var frames = new ArrayList<String>(3);
                        String owner = null;
                        for (var frame : stack.getFrames()) {
                            if (!frame.isJavaFrame()) continue;
                            var method = frame.getMethod();
                            String type = method.getType().getName();
                            if (type.startsWith("java.") || type.startsWith("jdk.") || type.startsWith("sun.")
                                    || type.startsWith("dev.nestworld.integrityserver.")) continue;
                            if (owner == null) {
                                String module = method.getType().hasField("package.module.name")
                                        ? method.getType().getString("package.module.name") : null;
                                owner = owner(module, type);
                            }
                            frames.add(clean(type + "." + method.getName(), 144));
                            if (frames.size() == 3) break;
                        }
                        if (!frames.isEmpty()) {
                            samples.add(new Sample(event.getStartTime(), thread.getJavaThreadId(),
                                    new Work(owner, clean(event.getString("state"), 16), List.copyOf(frames))));
                        }
                    }
                    default -> { }
                }
            }
        }
        samples.sort(Comparator.comparing(Sample::time));
        var result = new HashMap<Long, Work>();
        for (Tick interval : ticks) {
            for (Sample sample : samples) {
                if (sample.time().isBefore(interval.start())) continue;
                if (!sample.time().isBefore(interval.end())) break;
                if (sample.thread() == interval.thread()) {
                    result.put(interval.number(), sample.work());
                    break;
                }
            }
        }
        return result;
    }

    private String owner(String module, String type) {
        if (type.startsWith("net.minecraft.")) return "minecraft";
        if (type.startsWith("net.nestworld.region.")) return "nestworld";
        if (type.startsWith("net.minecraftforge.")) return "forge";
        return module == null ? "" : clean(moduleOwners.getOrDefault(module, module), 80);
    }

    private static String clean(String value, int max) {
        return value == null ? "" : UNSAFE.matcher(value.substring(0, Math.min(value.length(), max))).replaceAll("_");
    }

    @Override public synchronized void close() {
        closed = true;
        active = false;
        if (recording != null) recording.close();
        recording = null;
    }

    @Name(TICK_EVENT)
    @Enabled(false)
    @StackTrace(false)
    static final class TickSpan extends Event {
        String boot;
        long number;
    }

    private record Tick(long number, Instant start, Instant end, long thread) {}
    private record Sample(Instant time, long thread, Work work) {}
    record Work(String owner, String state, List<String> frames) {}
}
