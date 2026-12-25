package net.nestworld.inspector.sdk.model;

/**
 * Comparison of two time intervals of one history series (INS-013). B relative to A; unknown when either interval has no
 * point. SDK 0.3.0.
 */
public record IntervalComparison(String series, String unit, Interval a, Interval b, Measure deltaMean, Measure ratioMean) {
    /** {@code tier}: history tier the points came from (1 = 1 s, 2 = 10 s, 3 = 60 s). */
    public record Interval(long fromEpochSecond, long toEpochSecond, int tier, int points, Measure mean, Measure min, Measure p95, Measure max) {}
}
