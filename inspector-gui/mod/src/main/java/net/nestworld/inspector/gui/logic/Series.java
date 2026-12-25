package net.nestworld.inspector.gui.logic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** The server's measured series: their order on the page and their units. A name from a newer server is shown as it is. */
public final class Series {
    private Series() {}

    public static final List<String> ORDER = List.of("mspt", "msptP95", "msptMax", "tps", "serialMs", "waitMs", "parallelMs", "heapUsedMb", "heapAfterGcMb",
            "gcPauseMs", "gcCount", "cpuProcessPct", "players", "chunks", "regions", "frQueueDepth", "frTickDebtMax", "mailboxDepth", "bpWaitMs",
            "faultEvents", "loadEvents", "lossUnits");
    /** Series whose highest single value says nothing new beside the mean. */
    private static final java.util.Set<String> EVEN = java.util.Set.of("tps", "players", "chunks", "regions", "heapAfterGcMb", "msptMax");

    public static boolean peaks(String name) { return !EVEN.contains(name); }

    private static final Map<String, String> UNITS = Map.of("tps", "tps", "heapUsedMb", "MiB", "heapAfterGcMb", "MiB", "cpuProcessPct", "%", "gcPauseMs", "ms/s",
            "bpWaitMs", "ms/s", "frTickDebtMax", "ticks", "faultEvents", "1/s", "loadEvents", "1/s", "lossUnits", "1/s");

    public static String unit(String name) {
        String u = UNITS.get(name);
        return u != null ? u : name.startsWith("mspt") || name.endsWith("Ms") ? "ms" : "count";
    }

    /** Known ones first and in our order, then the rest by name; "<name>.max" belongs to its series and is left out. */
    public static List<String> sorted(Collection<String> names) {
        List<String> l = new ArrayList<>();
        for (String s : names) if (!s.endsWith(".max")) l.add(s);
        l.sort(java.util.Comparator.comparingInt((String s) -> ORDER.contains(s) ? ORDER.indexOf(s) : 99).thenComparing(s -> s));
        return l;
    }

    /** Mean of the known points and the highest value ({@code max} may be empty), or NaN when there is no point. */
    public record Stats(int points, double mean, double max) {
        public static Stats of(double[] v, double[] max, int from, int to) {
            int n = 0;
            double sum = 0, top = Double.NaN;
            for (int i = Math.max(0, from); i <= Math.min(v.length - 1, to); i++) {
                if (Double.isNaN(v[i])) continue;
                n++;
                sum += v[i];
                double m = i < max.length && !Double.isNaN(max[i]) ? max[i] : v[i];
                top = Double.isNaN(top) ? m : Math.max(top, m);
            }
            return new Stats(n, n == 0 ? Double.NaN : sum / n, top);
        }
    }

    public static double last(double[] v) {
        for (int i = v.length - 1; i >= 0 && i >= v.length - 5; i--) if (!Double.isNaN(v[i])) return v[i];
        return Double.NaN;
    }
}
