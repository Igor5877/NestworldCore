package net.nestworld.inspect;

import java.util.ArrayList;
import java.util.List;

/**
 * Recent per-dimension tick spikes, fed by the Core's existing tick-spike log ({@code NestworldDimensionRegion
 * .nestworldLogSpike}, threshold {@code -Dnestworld.spikeLogThresholdMs}, default 50 ms) — the inspector reuses that
 * data, it does not time anything itself. The collector joins these records with the long server ticks it sees in
 * vanilla's {@code tickTimes}, GC pauses and the top consumer of that second ("why did it drop").
 *
 * <p>Threading: {@link #record} is called on the thread that ticks the dimension (MAIN) only when a spike was
 * already detected (rare; that path also writes a log line and a file synchronously); {@link #recent} on the
 * collector thread. A small synchronized ring: 128 entries.
 */
public final class InspectorSpikes {
    private InspectorSpikes() {}

    /** One spike: wall clock, dimension, tick wall ms, phase names and ms (same order), index of the dominant phase. */
    public record Spike(long epochMs, String dim, float tickMs, String[] phases, float[] phaseMs, int dominant) {}

    private static final int CAP = 128;
    private static final Spike[] RING = new Spike[CAP];
    private static int write, size;
    private static long total;

    /** Spike-log hook. Never throws. */
    public static void record(String dim, double tickWallMs, String[] phaseNames, long[] phaseNanos, int dominant) {
        try {
            float[] ms = new float[phaseNanos.length];
            for (int i = 0; i < ms.length; i++) ms[i] = phaseNanos[i] / 1e6f;
            Spike s = new Spike(System.currentTimeMillis(), dim, (float) tickWallMs, phaseNames, ms, dominant);
            synchronized (RING) {
                RING[write] = s;
                write = (write + 1) % CAP;
                if (size < CAP) size++;
                total++;
            }
        } catch (Throwable ignored) {
            // diagnostics only
        }
    }

    /** Spikes with {@code epochMs >= sinceMs}, oldest first. */
    static List<Spike> recent(long sinceMs) {
        List<Spike> out = new ArrayList<>();
        synchronized (RING) {
            int start = (write - size + CAP) % CAP;
            for (int k = 0; k < size; k++) {
                Spike s = RING[(start + k) % CAP];
                if (s != null && s.epochMs() >= sinceMs) out.add(s);
            }
        }
        return out;
    }

    static long total() {
        synchronized (RING) { return total; }
    }
}
