package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * One entry of the server's metric registry (INS-007, protocol v3 section {@code core.metrics}). Added in SDK 0.2.0.
 *
 * @param value      the measurement; {@link Measure#isKnown()} false = not measured (never shown as 0)
 * @param norm       the normal range WITH its justification, or null when none is justified
 * @param thresholds null = informational metric (no thresholds; e.g. idle CPU is never a fault)
 * @param baseline   the server's own median of the last hour (relative thresholds), unknown when not available
 * @param state      sustained state: a deviation shorter than {@code thresholds.sustainSeconds} is a {@code spike}, not a state
 * @param spike      the latest sample is worse than the sustained state (a single peak)
 * @param sinceMillis when the current deviation started (0 = none)
 */
public record MetricInfo(String id, String name, String unit, String source, String method, String accuracy, int windowSeconds,
                         long measuredAtMillis, Measure value, String norm, Thresholds thresholds, String historySeries, Measure baseline,
                         List<String> related, List<String> articles, Health state, boolean spike, long sinceMillis) {
    public MetricInfo {
        related = List.copyOf(related);
        articles = List.copyOf(articles);
    }

    /**
     * @param direction "high" (bad when above) or "low" (bad when below)
     * @param warnRelative fraction worse than the baseline (0.5 = 50 %), NaN = none
     */
    public record Thresholds(String direction, double warn, double critical, double warnRelative, double criticalRelative, int sustainSeconds) {}
}
