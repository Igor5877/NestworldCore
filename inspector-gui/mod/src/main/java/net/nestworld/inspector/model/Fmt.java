package net.nestworld.inspector.model;

import java.util.Locale;

/** Number/text formatting for the screens (pure). */
public final class Fmt {
    private Fmt() {}

    public static String f1(float v) { return Float.isNaN(v) ? "-" : String.format(Locale.ROOT, "%.1f", v); }
    public static String f2(float v) { return Float.isNaN(v) ? "-" : String.format(Locale.ROOT, "%.2f", v); }
    public static String pct(float share) { return Float.isNaN(share) ? "-" : String.format(Locale.ROOT, "%.1f%%", share * 100); }

    public static String mb(long mb) {
        if (mb < 0) return "-";
        return mb >= 10240 ? String.format(Locale.ROOT, "%.1f GB", mb / 1024.0) : mb + " MB";
    }

    /** Core sends binary mebibytes. Never mix different units within one fraction. */
    public static String memory(long mib, long limit) {
        if (mib < 0) return "—";
        return mib + (limit > 0 ? " / " + limit : "") + " MiB";
    }

    public static String duration(long seconds) {
        if (seconds < 120) return seconds + "s";
        if (seconds < 7200) return (seconds / 60) + "m";
        return (seconds / 3600) + "h" + ((seconds % 3600) / 60) + "m";
    }

    /** Clip {@code s} to {@code max} characters with an ellipsis. */
    public static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, Math.max(0, max - 1)) + "…";
    }

    /** "minecraft:overworld" → "overworld"; other namespaces kept. */
    public static String dim(String id) {
        return id != null && id.startsWith("minecraft:") ? id.substring(10) : id;
    }
}
