package net.nestworld.inspect;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;

/**
 * Tiered in-memory history of the once-per-second inspector sample (docs/contracts/InspectorProtocol.md "History").
 *
 * <pre>
 * tier 0: 1 s  x 600  = 10 min
 * tier 1: 10 s x 720  = 2 h
 * tier 2: 60 s x 1440 = 24 h
 * </pre>
 * A coarser slot aggregates the finer samples of its period per series ({@link #AGG}: mean, max, sum or last).
 * NaN = no data (e.g. serial KPI disabled) and is skipped by the aggregation. Memory: 9 series x 2760 floats ≈ 100 KiB.
 *
 * <p>Threading: NOT thread-safe; owned by the collector thread (every add and every read runs on it).
 * Not persisted (a restart starts empty; owner plan allows optional off-thread persistence later — open point H1).
 */
public final class InspectorHistory {
    public static final int TPS = 0, MSPT = 1, MSPT_MAX = 2, SERIAL_MS = 3, PARALLEL_MS = 4, HEAP_USED_MB = 5,
            HEAP_AFTER_GC_MB = 6, GC_PAUSE_MS = 7, PLAYERS = 8, SERIES = 9;
    public static final String[] NAMES = {"tps", "mspt", "msptMax", "serialMs", "parallelMs", "heapUsedMb",
            "heapAfterGcMb", "gcPauseMs", "players"};
    static final int MEAN = 0, MAX = 1, SUM = 2, LAST = 3;
    static final int[] AGG = {MEAN, MEAN, MAX, MEAN, MEAN, MEAN, LAST, SUM, MAX};

    public static final int[] STEP_SECONDS = {1, 10, 60};
    public static final int[] CAPACITY = {600, 720, 1440};

    private final Tier[] tiers = new Tier[STEP_SECONDS.length];

    public InspectorHistory() {
        for (int i = 0; i < tiers.length; i++) tiers[i] = new Tier(CAPACITY[i]);
    }

    private static final class Tier {
        final float[][] v;
        final long[] t;     // epoch second of the slot's period start
        int write, size;
        // pending aggregation for the next slot of this tier
        final double[] acc = new double[SERIES];
        final int[] n = new int[SERIES];
        long periodStart = Long.MIN_VALUE;

        Tier(int cap) {
            v = new float[SERIES][cap];
            t = new long[cap];
        }

        void put(long epochSec, float[] values) {
            for (int s = 0; s < SERIES; s++) v[s][write] = values[s];
            t[write] = epochSec;
            write = (write + 1) % t.length;
            if (size < t.length) size++;
        }
    }

    /** One 1-second sample ({@code values.length == SERIES}); feeds every tier. */
    public void add(long epochSec, float[] values) {
        tiers[0].put(epochSec, values);
        for (int i = 1; i < tiers.length; i++) {
            Tier tr = tiers[i];
            long period = epochSec - Math.floorMod(epochSec, STEP_SECONDS[i]);
            if (tr.periodStart != Long.MIN_VALUE && period != tr.periodStart) flush(tr);
            tr.periodStart = period;
            for (int s = 0; s < SERIES; s++) {
                float x = values[s];
                if (Float.isNaN(x)) continue;
                switch (AGG[s]) {
                    case MAX -> tr.acc[s] = tr.n[s] == 0 ? x : Math.max(tr.acc[s], x);
                    case LAST -> tr.acc[s] = x;
                    default -> tr.acc[s] += x;
                }
                tr.n[s]++;
            }
        }
    }

    private static void flush(Tier tr) {
        float[] out = new float[SERIES];
        for (int s = 0; s < SERIES; s++) {
            if (tr.n[s] == 0) out[s] = Float.NaN;
            else out[s] = (float) (AGG[s] == MEAN ? tr.acc[s] / tr.n[s] : tr.acc[s]);
            tr.acc[s] = 0;
            tr.n[s] = 0;
        }
        tr.put(tr.periodStart, out);
    }

    public int size(int tier) { return tiers[tier].size; }

    /** Values of {@code series} in tier {@code tier}, oldest first (length = size). */
    public float[] series(int tier, int series) {
        Tier tr = tiers[tier];
        float[] out = new float[tr.size];
        int start = (tr.write - tr.size + tr.t.length) % tr.t.length;
        for (int k = 0; k < tr.size; k++) out[k] = tr.v[series][(start + k) % tr.t.length];
        return out;
    }

    /** Epoch second of the newest slot of {@code tier}, or 0 when empty. */
    public long newestEpoch(int tier) {
        Tier tr = tiers[tier];
        return tr.size == 0 ? 0 : tr.t[(tr.write - 1 + tr.t.length) % tr.t.length];
    }

    /** Centi-units (value x 100, rounded); NaN = {@link Integer#MIN_VALUE}. */
    static int[] centi(float[] v, int from) {
        int[] out = new int[v.length - from];
        for (int k = from; k < v.length; k++) out[k - from] = Float.isNaN(v[k]) ? Integer.MIN_VALUE : Math.round(v[k] * 100f);
        return out;
    }

    /** {tier, step, end, n, s:{name:int[] centi}} with at most {@code maxPoints} newest points per series. */
    public CompoundTag toNbt(int tier, int maxPoints) {
        int ti = Math.max(0, Math.min(tiers.length - 1, tier));
        CompoundTag t = new CompoundTag();
        t.putInt("tier", ti);
        t.putInt("step", STEP_SECONDS[ti]);
        t.putLong("end", newestEpoch(ti));
        CompoundTag s = new CompoundTag();
        int n = 0;
        for (int k = 0; k < SERIES; k++) {
            float[] v = series(ti, k);
            int from = Math.max(0, v.length - Math.max(1, maxPoints));
            s.put(NAMES[k], new IntArrayTag(centi(v, from)));
            n = v.length - from;
        }
        t.putInt("n", n);
        t.put("s", s);
        return t;
    }
}
