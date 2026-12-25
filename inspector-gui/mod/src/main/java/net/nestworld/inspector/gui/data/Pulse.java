package net.nestworld.inspector.gui.data;

/** The last two minutes of the tick, one entry per second: mean and longest tick. NaN where nothing was measured. */
public final class Pulse {
    public static final int SECONDS = 120;
    private final float[] mean = new float[SECONDS], max = new float[SECONDS];
    private final long[] second = new long[SECONDS];
    private long newest;

    public void clear() {
        newest = 0;
        java.util.Arrays.fill(second, 0);
    }

    public void put(long sec, double meanMs, double maxMs) {
        if (sec <= 0 || sec <= newest - SECONDS) return;
        int i = (int) (sec % SECONDS);
        second[i] = sec;
        mean[i] = (float) meanMs;
        max[i] = (float) (Double.isNaN(maxMs) ? meanMs : maxMs);
        newest = Math.max(newest, sec);
    }

    /** History that came in one piece never replaces what was seen live. */
    public void fill(long sec, double meanMs, double maxMs) {
        if (sec > 0 && second[(int) (sec % SECONDS)] != sec) put(sec, meanMs, maxMs);
    }

    public long newest() { return newest; }
    public boolean has(long sec) { return sec > 0 && second[(int) (sec % SECONDS)] == sec; }
    public double mean(long sec) { return has(sec) ? mean[(int) (sec % SECONDS)] : Double.NaN; }
    public double max(long sec) { return has(sec) ? max[(int) (sec % SECONDS)] : Double.NaN; }
}
