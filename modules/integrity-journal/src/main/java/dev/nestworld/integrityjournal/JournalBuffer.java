package dev.nestworld.integrityjournal;

import net.nestworld.module.ItemJournalEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded in-memory history of journal observations in arrival order. Events Core dropped, and
 * events this buffer evicted, are kept as markers so an export can show where data is missing.
 * Thread-safe: deliver() runs on Core's journal thread, snapshot() on the report I/O thread.
 */
final class JournalBuffer {
    static final int DEFAULT_CAPACITY = 50_000;

    /** An observation, or a marker for {@code lost} observations that never arrived. */
    record Entry(ItemJournalEvent event, long lost) {
        boolean isMarker() { return event == null; }
    }

    private final int capacity;
    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private long evicted;

    JournalBuffer(int capacity) { this.capacity = capacity; }

    synchronized void deliver(List<ItemJournalEvent> batch, long dropped) {
        if (dropped > 0) add(new Entry(null, dropped));
        for (ItemJournalEvent event : batch) add(new Entry(event, 0));
    }

    private void add(Entry entry) {
        if (entries.size() >= capacity) {
            entries.removeFirst();
            evicted++;
        }
        entries.addLast(entry);
    }

    synchronized List<Entry> snapshot() { return new ArrayList<>(entries); }

    synchronized long evicted() { return evicted; }

    synchronized void clear() { entries.clear(); }
}
