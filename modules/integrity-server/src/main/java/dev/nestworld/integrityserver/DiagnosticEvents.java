package dev.nestworld.integrityserver;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.regex.Pattern;

/** Small, local event API for server adapters. No I/O, no callbacks and no player text. */
public final class DiagnosticEvents {
    private static final int CAPACITY = 2048;
    private static final int SNAPSHOT_LIMIT = 256;
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_.:-]{1,80}");
    private static volatile DiagnosticEvents current;

    private final long origin = System.nanoTime();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicReferenceArray<Event> ring = new AtomicReferenceArray<>(CAPACITY);

    static void activate(DiagnosticEvents events) { current = events; }

    public static void regionTick(String regionId, long tick, long durationNs, int entities, int chunks) {
        emit("RegionTickEnd", regionId, null, tick, durationNs, entities, chunks);
    }

    public static void ownership(String regionId, String operation, long tick, boolean accepted) {
        emit("OwnershipDecision", regionId, operation, tick, 0, accepted ? 1 : 0, 0);
    }

    public static void mailbox(String targetRegion, String operation, long tick, long latencyNs, int queueDepth) {
        emit("MailboxObservation", targetRegion, operation, tick, latencyNs, queueDepth, 0);
    }

    public static void transactionCommit(String sourceId, String transactionId, long tick) {
        emit("InventoryTxnCommit", sourceId, transactionId, tick, 0, 0, 0);
    }

    static void serverTick(long tick, long durationNs) {
        emit("ServerTick", "minecraft", null, tick, durationNs, 0, 0);
    }

    static void regionAverage(String region, long tick, long averageNs, int entities) {
        emit("RegionAverage", region, null, tick, averageNs, entities, 0);
    }

    private static void emit(String type, String source, String subject, long tick,
                             long durationNs, int first, int second) {
        DiagnosticEvents events = current;
        if (events == null || source == null || !ID.matcher(source).matches()
                || subject != null && !ID.matcher(subject).matches() || tick < 0 || durationNs < 0) return;
        long seq = events.sequence.incrementAndGet();
        Event event = new Event(seq, System.nanoTime() - events.origin, type, source, subject, tick,
                durationNs, first, second);
        int index = (int) ((seq - 1) % CAPACITY);
        for (;;) {
            Event previous = events.ring.get(index);
            if (previous != null && previous.sequence() > seq) return;
            if (events.ring.compareAndSet(index, previous, event)) return;
        }
    }

    long boundary() { return sequence.get(); }

    Window window(long boundary) {
        long begin = Math.max(1, boundary - SNAPSHOT_LIMIT + 1);
        var events = new ArrayList<Event>();
        int missing = 0;
        for (long seq = begin; seq <= boundary; seq++) {
            Event event = ring.get((int) ((seq - 1) % CAPACITY));
            if (event == null || event.sequence() != seq) missing++;
            else events.add(event);
        }
        return new Window(List.copyOf(events), missing, Math.max(0, begin - 1));
    }

    record Event(long sequence, long monotonicNs, String type, String source, String subject,
                 long tick, long durationNs, int firstCount, int secondCount) {}
    record Window(List<Event> events, int missing, long beforeWindow) {}
}
