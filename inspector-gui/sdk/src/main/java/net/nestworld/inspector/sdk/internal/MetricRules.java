package net.nestworld.inspector.sdk.internal;

import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.MetricInfo;

/**
 * The Core's metric evaluation rule (protocol v3 §9), mirrored for the DemoProvider: a deviation becomes the state only
 * after it has lasted {@code sustainSeconds}; before that it is a spike. NaN → UNKNOWN; no thresholds → NORMAL.
 * One instance per metric; not thread-safe.
 */
public final class MetricRules {
    private final MetricInfo.Thresholds th;
    private long warnSince = -1, critSince = -1;

    public MetricRules(MetricInfo.Thresholds th) { this.th = th; }

    public static Health level(MetricInfo.Thresholds th, double v, double baseline) {
        if (Double.isNaN(v)) return Health.UNKNOWN;
        if (th == null) return Health.NORMAL;
        boolean high = "high".equals(th.direction());
        Health s = Health.NORMAL;
        if (!Double.isNaN(th.warn()) && (high ? v >= th.warn() : v <= th.warn())) s = Health.WARNING;
        if (!Double.isNaN(th.critical()) && (high ? v >= th.critical() : v <= th.critical())) s = Health.CRITICAL;
        if (!Double.isNaN(baseline) && baseline > 0) {
            double dev = high ? (v - baseline) / baseline : (baseline - v) / baseline;
            if (!Double.isNaN(th.criticalRelative()) && dev >= th.criticalRelative()) s = Health.CRITICAL;
            else if (!Double.isNaN(th.warnRelative()) && dev >= th.warnRelative() && s == Health.NORMAL) s = Health.WARNING;
        }
        return s;
    }

    /** @return {state, raw} and whether it is a spike via {@link #lastSpike} */
    public Health sample(double v, double baseline, long nowMs) {
        Health raw = level(th, v, baseline);
        lastRaw = raw;
        if (raw == Health.UNKNOWN || raw == Health.NORMAL) {
            warnSince = critSince = -1;
            lastSpike = false;
            return raw;
        }
        if (warnSince < 0) warnSince = nowMs;
        if (raw == Health.CRITICAL) { if (critSince < 0) critSince = nowMs; } else critSince = -1;
        long sustain = th == null ? 0 : Math.max(0, th.sustainSeconds()) * 1000L;
        Health state = critSince >= 0 && nowMs - critSince >= sustain ? Health.CRITICAL : nowMs - warnSince >= sustain ? Health.WARNING : Health.NORMAL;
        lastSpike = raw.ordinal() > state.ordinal();
        lastSince = warnSince;
        return state;
    }

    public boolean lastSpike;
    public Health lastRaw = Health.UNKNOWN;
    public long lastSince;
}
