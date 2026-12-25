package net.nestworld.inspector.gui.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The inside of a stored record as lines of text. What a record holds depends on the server's version, so nothing is
 * left out and names stay as the server writes them.
 */
public final class Plain {
    private Plain() {}

    /** @param series numbers to draw as a small line instead of writing them out, or null */
    public record Row(int depth, String key, String value, double[] series) {}

    public static List<Row> rows(Map<String, ?> data, int most) {
        List<Row> out = new ArrayList<>();
        map(data, 0, out, most);
        return out;
    }

    private static void map(Map<?, ?> m, int depth, List<Row> out, int most) {
        TreeMap<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) sorted.put(String.valueOf(e.getKey()), e.getValue());
        for (Map.Entry<String, Object> e : sorted.entrySet()) put(e.getKey(), e.getValue(), depth, out, most);
    }

    private static void put(String key, Object v, int depth, List<Row> out, int most) {
        if (out.size() >= most) return;
        double[] a = numbers(v);
        if (a != null && a.length > 4) { out.add(new Row(depth, key, "", a)); return; }
        if (v instanceof Map<?, ?> m) {
            String one = line(m);
            if (one != null) { out.add(new Row(depth, key, one, null)); return; }
            out.add(new Row(depth, key, "", null));
            map(m, depth + 1, out, most);
            return;
        }
        if (v instanceof List<?> l) {
            StringBuilder b = new StringBuilder();
            boolean flat = true;
            for (Object o : l) {
                if (o instanceof Map || o instanceof List) { flat = false; break; }
                b.append(b.length() == 0 ? "" : ", ").append(o);
            }
            if (flat && b.length() <= 60) { out.add(new Row(depth, key, l.isEmpty() ? "0" : b.toString(), null)); return; }
            if (!key.isEmpty()) out.add(new Row(depth, key, "", null));
            for (Object o : l) put("", o, key.isEmpty() ? depth : depth + 1, out, most);
            return;
        }
        if (a != null) {
            StringBuilder b = new StringBuilder();
            for (double d : a) b.append(b.length() == 0 ? "" : ", ").append(number(d));
            out.add(new Row(depth, key, b.toString(), null));
            return;
        }
        out.add(new Row(depth, key, text(v), null));
    }

    /** A small flat map in one line, or null when it has to be opened up. */
    public static String line(Map<?, ?> m) {
        if (m.isEmpty()) return "0";
        if (m.size() > 5) return null;
        TreeMap<String, String> l = new TreeMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            Object v = e.getValue();
            if (v instanceof Map || v instanceof List || v != null && v.getClass().isArray()) return null;
            l.put(String.valueOf(e.getKey()), text(v));
        }
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : l.entrySet()) b.append(b.length() == 0 ? "" : ", ").append(e.getKey()).append(' ').append(e.getValue());
        return b.length() > 110 ? null : b.toString();
    }

    /** Numbers of an array or of a list that holds nothing else; null for everything else. */
    public static double[] numbers(Object v) {
        if (v instanceof double[] a) return a.clone();
        if (v instanceof List<?> l) {
            if (l.isEmpty()) return null;
            double[] a = new double[l.size()];
            for (int i = 0; i < a.length; i++) if (l.get(i) instanceof Number n) a[i] = n.doubleValue(); else return null;
            return a;
        }
        if (v == null || !v.getClass().isArray() || !v.getClass().getComponentType().isPrimitive()) return null;
        int n = java.lang.reflect.Array.getLength(v);
        double[] a = new double[n];
        for (int i = 0; i < n; i++) if (java.lang.reflect.Array.get(v, i) instanceof Number x) a[i] = x.doubleValue(); else return null;
        return a;
    }

    /** Are these real measurements? Whole numbers may be counts or packed values, so they get no unit. */
    public static boolean measured(Object v) {
        return v instanceof double[] || v instanceof float[] || v instanceof List<?> l && !l.isEmpty() && (l.get(0) instanceof Double || l.get(0) instanceof Float);
    }

    private static String text(Object v) { return v == null ? "" : v instanceof Double || v instanceof Float ? number(((Number) v).doubleValue()) : String.valueOf(v); }

    private static String number(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
        return String.valueOf(Math.round(d * 1000) / 1000.0);
    }
}
