package dev.nestworld.integrityserver;

import java.io.IOException;
import java.io.Writer;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

public final class Recorder implements AutoCloseable {
    public enum Side { CLIENT, SERVER }
    public enum Kind { TICK, FRAME, CLOCK_SERVER }
    public enum Trigger { SLOW_TICK, SLOW_FRAME, MOD_LOAD_FAILURE, CRASH, UNEXPECTED_EXIT, OPERATOR, PLAYER_REPORT }

    public record Anchor(UUID probe, UUID serverBoot, long clientSendTick, long clientReceiveTick, long serverTick,
                         long clientSend, long serverReceive, long serverSend, long clientReceive) {}

    private static final int CAPACITY = 4096;
    private static final int FILE_LIMIT = 8;
    private static final long COOLDOWN = TimeUnit.MINUTES.toNanos(1);
    private static final long SLOW = TimeUnit.MILLISECONDS.toNanos(200);
    private static final long FRAME_GAP_RETENTION = TimeUnit.MINUTES.toNanos(10);
    private static final int FRAME_GAP_LIMIT = 12;
    private static final Logger LOG = Logger.getLogger(Recorder.class.getName());
    private final UUID bootId = UUID.randomUUID();
    private final long origin = System.nanoTime();
    private final Side side;
    private final Path directory;
    private final ArrayDeque<Entry> entries = new ArrayDeque<>(CAPACITY);
    private final ArrayDeque<Entry> frameGaps = new ArrayDeque<>(FRAME_GAP_LIMIT);
    private final ArrayDeque<Anchor> anchors = new ArrayDeque<>(64);
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "NestWorld diagnostic timeline");
        thread.setDaemon(true);
        return thread;
    });
    private volatile TickWorkSampler workSampler;
    private long sequence, lastSaved = Long.MIN_VALUE;
    private int slowTicks;
    private int queued;
    private boolean closed;

    public Recorder(Path root, Side side) {
        this.side = side;
        directory = root.resolve("nestworld-diagnostics").resolve(side.name().toLowerCase(java.util.Locale.ROOT));
    }


    public long time() { return System.nanoTime() - origin; }
    public UUID bootId() { return bootId; }

    public synchronized void enableWorkSampling(Map<String, String> moduleOwners) {
        if (workSampler == null && !closed) {
            var sampler = new TickWorkSampler(bootId.toString(), Map.copyOf(moduleOwners));
            workSampler = sampler;
            writer.execute(sampler::initialize);
        }
    }

    public synchronized void beginTickWork(long tick) {
        if (workSampler != null) workSampler.start(tick);
    }

    public synchronized void timed(Kind kind, long tick, long start, long end) {
        long duration = end - start;
        if (closed || start < 0 || duration < 0) return;
        if (kind == Kind.TICK && workSampler != null) workSampler.finish(tick);
        add(kind, tick, start, duration, null);
        if (kind == Kind.TICK) {
            slowTicks = duration >= SLOW ? Math.min(3, slowTicks + 1) : 0;
            if (slowTicks == 3) snapshot(Trigger.SLOW_TICK, false);
        } else if (kind == Kind.FRAME && duration >= SLOW) {
            if (frameGaps.size() == FRAME_GAP_LIMIT) frameGaps.removeFirst();
            frameGaps.addLast(entries.getLast());
            snapshot(Trigger.SLOW_FRAME, false);
        }
    }

    public synchronized void serverMark(long tick, long received, UUID probe) {
        if (!closed) add(Kind.CLOCK_SERVER, tick, received, 0, probe);
    }

    public synchronized void anchor(Anchor anchor) {
        if (closed) return;
        if (anchors.size() == 64) anchors.removeFirst();
        anchors.addLast(anchor);
    }

    private void add(Kind kind, long tick, long start, long duration, UUID probe) {
        if (entries.size() == CAPACITY) entries.removeFirst();
        entries.addLast(new Entry(++sequence, kind, tick, start, duration, probe));
    }

    public synchronized boolean snapshot(Trigger trigger, boolean immediate) {
        long now = time();
        boolean fatal = trigger == Trigger.CRASH || trigger == Trigger.MOD_LOAD_FAILURE || trigger == Trigger.UNEXPECTED_EXIT;
        if (closed || queued >= (fatal ? 2 : 1)
                || !immediate && lastSaved != Long.MIN_VALUE && now - lastSaved < COOLDOWN) return false;
        queued++;
        lastSaved = now;
        Save save = new Save(trigger, Instant.now(), sequence - entries.size(), List.copyOf(entries), List.copyOf(anchors));
        writer.execute(() -> {
            try {
                write(save);
            } catch (IOException | RuntimeException error) {
                LOG.log(java.util.logging.Level.WARNING, "Could not save local NestWorld timeline", error);
            } finally {
                synchronized (this) { queued--; }
            }
        });
        return true;
    }

    private void write(Save save) throws IOException {
        Files.createDirectories(directory);
        if (Files.getFileStore(directory).getUsableSpace() < 4L * 1024 * 1024) return;
        Path target = directory.resolve("timeline-" + save.time.toEpochMilli() + "-" + UUID.randomUUID() + ".jsonl");
        Path stage = Files.createTempFile(directory, ".timeline-", ".tmp");
        try {
            try (var output = Files.newBufferedWriter(stage)) {
                writeJsonl(output, save);
            }
            Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE);
            try (var files = Files.list(directory)) {
                for (Path old : files.filter(path -> path.getFileName().toString().matches("timeline-[0-9]+-[0-9a-f-]+\\.jsonl"))
                        .sorted(Comparator.reverseOrder()).skip(FILE_LIMIT).toList()) Files.deleteIfExists(old);
            }
        } finally {
            Files.deleteIfExists(stage);
        }
    }

    public synchronized ReportWindow reportWindow() {
        var eventCopy = List.copyOf(entries);
        int skip = Math.max(0, eventCopy.size() - 720);
        var recent = eventCopy.subList(skip, eventCopy.size());
        long cutoff = time() - FRAME_GAP_RETENTION;
        long firstSequence = recent.isEmpty() ? Long.MAX_VALUE : recent.get(0).sequence;
        var reportEntries = new ArrayList<Entry>(recent.size() + frameGaps.size());
        for (Entry gap : frameGaps) {
            if (gap.sequence < firstSequence && gap.start + gap.duration >= cutoff) reportEntries.add(gap);
        }
        reportEntries.addAll(recent);
        var anchorCopy = List.copyOf(anchors);
        return new ReportWindow(new Save(Trigger.PLAYER_REPORT, Instant.now(), sequence - reportEntries.size(),
                reportEntries, anchorCopy.subList(Math.max(0, anchorCopy.size() - 8), anchorCopy.size())));
    }

    public final class ReportWindow {
        private final Save save;

        private ReportWindow(Save save) { this.save = save; }

        public byte[] jsonl() throws IOException {
            var output = new StringWriter();
            writeJsonl(output, save);
            return output.toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    private void writeJsonl(Writer output, Save save) throws IOException {
        output.write("{\"schema\":1,\"side\":\"" + side + "\",\"bootId\":\"" + bootId + "\",\"trigger\":\""
                + save.trigger + "\",\"capturedAt\":\"" + save.time + "\",\"overwrittenEvents\":" + save.overwritten + "}\n");
        TickWorkSampler sampler = workSampler;
        Set<Long> chosen = save.entries.stream().filter(event -> event.kind == Kind.TICK)
                .sorted(Comparator.comparingLong(Entry::duration).reversed()).limit(48)
                .map(Entry::tick).collect(Collectors.toSet());
        var workRows = sampler == null ? Map.<Long, TickWorkSampler.Work>of() : sampler.snapshot(chosen);
        for (Entry event : save.entries) {
            output.write("{\"sequence\":" + event.sequence + ",\"kind\":\"" + event.kind + "\",\"tick\":"
                    + event.tick + ",\"startNs\":" + event.start + ",\"durationNs\":" + event.duration
                    + (event.probe == null ? "" : ",\"probeId\":\"" + event.probe + "\""));
            var work = event.kind == Kind.TICK ? workRows.get(event.tick) : null;
            if (work != null) {
                output.write(",\"work\":{\"module\":\"" + work.owner() + "\",\"state\":\"" + work.state()
                        + "\",\"frames\":[\"" + String.join("\",\"", work.frames()) + "\"]}");
            }
            output.write("}\n");
        }
        for (Anchor a : save.anchors) {
            output.write("{\"kind\":\"CLOCK_CLIENT\",\"probeId\":\"" + a.probe() + "\",\"serverBootId\":\"" + a.serverBoot()
                    + "\",\"clientTick\":" + a.clientReceiveTick() + ",\"clientSendTick\":" + a.clientSendTick() + ",\"serverTick\":" + a.serverTick()
                    + ",\"clientSendNs\":" + a.clientSend() + ",\"clientReceiveNs\":" + a.clientReceive()
                    + ",\"serverReceiveNs\":" + a.serverReceive() + ",\"serverSendNs\":" + a.serverSend()
                    + ",\"offsetMinNs\":" + (a.serverSend() - a.clientReceive())
                    + ",\"offsetMaxNs\":" + (a.serverReceive() - a.clientSend()) + "}\n");
        }
    }

    public void flushOnExit() {
        close();
        try {
            writer.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (workSampler != null) workSampler.close();
        writer.shutdown();
    }

    private record Entry(long sequence, Kind kind, long tick, long start, long duration, UUID probe) {}
    private record Save(Trigger trigger, Instant time, long overwritten, List<Entry> entries, List<Anchor> anchors) {}
}
