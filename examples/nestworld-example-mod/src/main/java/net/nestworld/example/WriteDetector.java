package net.nestworld.example;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * Test instrument (not something a production mod needs): detects two threads writing the same block entity's inventory
 * at the same time. One detector per block entity; the counter is a static ATOMIC diagnostic total — static state is fine
 * when it is a thread-safe counter that nothing in the game logic reads (rule 1 in docs/MOD_AUTHOR_GUIDE.md is about
 * shared MUTABLE GAME state).
 */
public final class WriteDetector {
    /** Concurrent writes seen on right-way bins / on antipattern bins. */
    public static final LongAdder CONCURRENT_RIGHT = new LongAdder(), CONCURRENT_ANTI = new LongAdder();
    public static final LongAdder WRITES = new LongAdder();
    private final AtomicReference<Thread> writer = new AtomicReference<>();
    private final LongAdder concurrent;

    public WriteDetector(boolean anti) {
        this.concurrent = anti ? CONCURRENT_ANTI : CONCURRENT_RIGHT;
    }

    /** Enter a write; returns true if this call owns the write section and must call {@link #exit}. */
    public boolean enter() {
        WRITES.increment();
        Thread me = Thread.currentThread();
        if (writer.compareAndSet(null, me)) return true;
        if (writer.get() != me) concurrent.increment();   // somebody else is writing this inventory right now
        return false;
    }

    public void exit(boolean owned) {
        if (owned) writer.set(null);
    }
}
