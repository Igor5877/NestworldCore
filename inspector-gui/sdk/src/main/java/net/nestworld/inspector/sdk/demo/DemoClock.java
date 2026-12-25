package net.nestworld.inspector.sdk.demo;

/**
 * Time source of the demo. MANUAL: time moves only with {@link #advance} (deterministic tests, step-through GUI work);
 * SYSTEM: wall clock (the demo then runs its own background pump).
 */
public final class DemoClock {
    private final boolean manual;
    private volatile long now;

    private DemoClock(boolean manual, long start) {
        this.manual = manual;
        this.now = start;
    }

    public static DemoClock manual(long startMillis) { return new DemoClock(true, startMillis); }

    public static DemoClock system() { return new DemoClock(false, 0); }

    public boolean isManual() { return manual; }

    public long now() { return manual ? now : System.currentTimeMillis(); }

    /** Manual clocks only. */
    public synchronized void advance(long millis) {
        if (!manual) throw new IllegalStateException("system clock");
        if (millis < 0) throw new IllegalArgumentException("negative");
        now += millis;
    }
}
