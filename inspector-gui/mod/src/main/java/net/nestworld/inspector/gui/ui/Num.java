package net.nestworld.inspector.gui.ui;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import net.nestworld.inspector.sdk.model.Measure;

/** Numbers and times as text. An unknown number is a dash, never a zero. */
public final class Num {
    public static final String NONE = "—";
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss"), SHORT = DateTimeFormatter.ofPattern("HH:mm"),
            DAY = DateTimeFormatter.ofPattern("dd.MM HH:mm");
    private final Say say;

    public Num(Say say) { this.say = say; }

    public static String whole(long n, boolean uk) {
        String s = Long.toString(Math.abs(n));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0 && s.length() > 4) b.append(uk ? ' ' : ',');
            b.append(s.charAt(i));
        }
        return n < 0 ? "-" + b : b.toString();
    }

    public String whole(long n) { return whole(n, say.uk()); }

    /** A count where negative means "not known". */
    public String count(long n) { return n < 0 ? NONE : whole(n); }

    public String dec(double v, int digits) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return NONE;
        if (Math.abs(v) >= 10_000) return whole(Math.round(v));
        String s = String.format(Locale.ROOT, "%." + digits + "f", v);
        if (s.startsWith("-") && s.substring(1).chars().allMatch(ch -> ch == '0' || ch == '.')) s = s.substring(1);
        return say.uk() ? s.replace('.', ',') : s;
    }

    /** As many digits as the size of the number deserves. */
    public String auto(double v) {
        double a = Math.abs(v);
        return dec(v, a >= 100 || v == Math.rint(v) ? 0 : a >= 10 ? 1 : 2);
    }

    public String ms(double v) {
        if (Double.isNaN(v)) return NONE;
        double a = Math.abs(v);
        if (v >= 10_000) return span(Math.round(v / 1000));
        return dec(v, a == 0 || a >= 100 ? 0 : a < 10 ? 2 : 1) + " " + say.t("unit.ms");
    }

    /** Milliseconds, or the value with its own unit when the source measured something else (per second, per tick). */
    public String ms(Measure m) { return m == null || !m.isKnown() ? NONE : m.unit() == null || m.unit().isEmpty() || m.unit().equals("ms") ? ms(m.value()) : measure(m); }

    /** What one tick takes. Some rows of a real server come per second; the SDK itself counts 20 ticks to a second. */
    public static double perTick(Measure m) { return m == null || !m.isKnown() ? Double.NaN : "ms/s".equals(m.unit()) ? m.value() / 20 : m.value(); }

    public String tps(Measure m) { return m == null || !m.isKnown() ? NONE : dec(m.value(), 1); }

    /** 0..1 as percent. */
    public String share(double v) { return Double.isNaN(v) ? NONE : trim(v * 100, Math.abs(v) >= .1 ? 0 : 1) + "%"; }

    public String mib(double v) {
        if (Double.isNaN(v) || v < 0) return NONE;
        return v >= 1024 ? trim(v / 1024, 1) + " " + say.t("unit.gib") : dec(v, 0) + " " + say.t("unit.mib");
    }

    /** Without zeros at the end: a limit of 10 GiB is "10", not "10,0". */
    public String trim(double v, int digits) {
        double k = Math.pow(10, digits), r = Math.round(v * k) / k;
        for (int d = 0; d < digits; d++) { double f = Math.pow(10, d); if (Math.abs(Math.round(r * f) / f - r) < 1e-9) return dec(r, d); }
        return dec(r, digits);
    }

    /** A mark on a scale: as short as possible, the unit only where asked. */
    public String mark(double v, String unit, boolean withUnit) {
        if (v == 0) return "0";
        if ("MiB".equals(unit)) return v >= 1024 ? trim(v / 1024, 1) + (withUnit ? " " + say.t("unit.gib") : "") : trim(v, 0) + (withUnit ? " " + say.t("unit.mib") : "");
        if ("%".equals(unit)) return trim(v, 1) + (withUnit ? "%" : "");
        if ("share".equals(unit)) return trim(v * 100, 1) + (withUnit ? "%" : "");
        String s = trim(v, v < 1 ? 2 : 1);
        return !withUnit || unit == null || unit.isEmpty() || "count".equals(unit) || "tps".equals(unit) ? s : s + " " + unit(unit);
    }

    /** "3,1 of 8 GiB": both in the unit of the limit. */
    public String mibOf(double v, double max) {
        if (Double.isNaN(max) || max <= 0) return mib(v);
        boolean g = max >= 1024;
        String a = Double.isNaN(v) ? NONE : g ? trim(v / 1024, 1) : dec(v, 0);
        return say.t("num.of", a, (g ? trim(max / 1024, 1) : dec(max, 0)) + " " + say.t(g ? "unit.gib" : "unit.mib"));
    }

    /** Any measured value with its own unit. */
    public String measure(Measure m) {
        if (m == null || !m.isKnown()) return NONE;
        return value(m.value(), m.unit());
    }

    public String value(double v, String unit) {
        String u = unit == null ? "" : unit;
        if (Double.isNaN(v)) return NONE;
        switch (u) {
            case "ms" -> { return ms(v); }
            case "MiB" -> { return mib(v); }
            case "share", "ratio" -> { return share(v); }
            case "%" -> { return trim(v, Math.abs(v) >= 10 ? 0 : 1) + "%"; }
            case "", "count" -> { return auto(v); }
            case "s" -> { return v >= 60 ? span((long) v) : auto(v) + " " + say.t("unit.s"); }
            default -> { }
        }
        String w = unit(u);
        return w.isEmpty() ? auto(v) : auto(v) + " " + w;
    }

    public String unit(String u) { return say.or("unit." + u.replace('/', '_'), u); }

    /** Length of time, the two largest parts. */
    public String span(long seconds) {
        if (seconds < 0) return NONE;
        if (seconds < 60) return seconds + " " + say.t("unit.s");
        long m = seconds / 60, h = m / 60, d = h / 24;
        if (m < 10) return m + " " + say.t("unit.min") + (seconds % 60 == 0 ? "" : " " + seconds % 60 + " " + say.t("unit.s"));
        if (h < 1) return m + " " + say.t("unit.min");
        if (d < 1) return h + " " + say.t("unit.h") + (m % 60 == 0 ? "" : " " + m % 60 + " " + say.t("unit.min"));
        return d + " " + say.t("unit.d") + (h % 24 == 0 ? "" : " " + h % 24 + " " + say.t("unit.h"));
    }

    public String ago(long millis, long now) {
        if (millis <= 0) return NONE;
        long s = Math.max(0, (now - millis) / 1000);
        return s < 3 ? say.t("num.now") : say.t("num.ago", span(s));
    }

    public String clock(long millis) { return millis <= 0 ? NONE : CLOCK.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())); }
    public String clockShort(long millis) { return millis <= 0 ? NONE : SHORT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())); }

    /** Time alone for today, with the day for anything older. */
    public String when(long millis, long now) {
        if (millis <= 0) return NONE;
        var a = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault());
        return (a.toLocalDate().equals(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()) ? CLOCK : DAY).format(a);
    }

    public String bytes(long n) {
        if (n < 0) return NONE;
        return n < 1024 ? whole(n) + " " + say.t("unit.b") : n < 1024 * 1024 ? dec(n / 1024.0, 1) + " " + say.t("unit.kib") : mib(n / 1048576.0);
    }
}
