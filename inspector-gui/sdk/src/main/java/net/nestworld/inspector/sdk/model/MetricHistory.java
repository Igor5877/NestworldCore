package net.nestworld.inspector.sdk.model;

import java.util.Map;
import java.util.Set;

/**
 * Time series of the server (Core history tiers: 0 = 1 s × 600, 1 = 10 s × 720, 2 = 60 s × 1440).
 * Points without data are NaN.
 *
 * @param stepSeconds  seconds per point
 * @param endEpochSecond epoch second of the LAST point
 * @param series       name → values, oldest first (names: tps, mspt, msptMax, serialMs, parallelMs, heapUsedMb,
 *                     heapAfterGcMb, gcPauseMs, players)
 */
public record MetricHistory(int tier, int stepSeconds, long endEpochSecond, Map<String, double[]> series) {
    public MetricHistory {
        series = Map.copyOf(series);
    }

    public Set<String> names() { return series.keySet(); }

    /** The series or an empty array. */
    public double[] get(String name) {
        double[] v = series.get(name);
        return v == null ? new double[0] : v.clone();
    }
}
