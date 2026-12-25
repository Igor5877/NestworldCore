package net.nestworld.inspector.sdk.model;

/**
 * One measured number with its unit. A missing measurement is {@link #unknown(String)} (NaN), never 0.
 *
 * @param value the value, NaN when not measured
 * @param unit  unit symbol (e.g. "ms", "MiB", "tps", "%", "count"); never null
 */
public record Measure(double value, String unit) {
    public Measure {
        unit = unit == null ? "" : unit;
    }

    public static Measure of(double value, String unit) { return new Measure(value, unit); }

    public static Measure unknown(String unit) { return new Measure(Double.NaN, unit); }

    public boolean isKnown() { return !Double.isNaN(value) && !Double.isInfinite(value); }

    /** The value or the fallback when unknown — for arithmetic only; never display the fallback as data. */
    public double orElse(double fallback) { return isKnown() ? value : fallback; }

    @Override
    public String toString() { return isKnown() ? (value == Math.rint(value) && Math.abs(value) < 1e15 ? String.valueOf((long) value) : String.format(java.util.Locale.ROOT, "%.2f", value)) + (unit.isEmpty() ? "" : " " + unit) : "unknown"; }
}
