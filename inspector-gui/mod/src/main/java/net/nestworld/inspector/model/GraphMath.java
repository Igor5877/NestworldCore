package net.nestworld.inspector.model;

/** Pure helpers for the history graphs (bucketing to pixel columns, "nice" axis maxima, colour by load). */
public final class GraphMath {
    private GraphMath() {}

    /** Per pixel column {min, max, mean} of the samples mapped to it (NaN when the column has no sample). */
    public static float[][] columns(float[] v, int width) {
        float[][] out = new float[3][Math.max(0, width)];
        if (width <= 0) return out;
        for (int x = 0; x < width; x++) {
            int from = (int) ((long) x * v.length / width);
            int to = (int) ((long) (x + 1) * v.length / width);
            if (to <= from) to = Math.min(v.length, from + 1);
            float mn = Float.NaN, mx = Float.NaN;
            double sum = 0;
            int n = 0;
            for (int i = from; i < to && i < v.length; i++) {
                float s = v[i];
                if (Float.isNaN(s)) continue;
                mn = Float.isNaN(mn) ? s : Math.min(mn, s);
                mx = Float.isNaN(mx) ? s : Math.max(mx, s);
                sum += s;
                n++;
            }
            out[0][x] = mn;
            out[1][x] = mx;
            out[2][x] = n == 0 ? Float.NaN : (float) (sum / n);
        }
        return out;
    }

    /** Smallest of 1, 2, 2.5, 5 x 10^k that is &gt;= max (at least {@code floor}). */
    public static float niceMax(float max, float floor) {
        float m = Math.max(Float.isNaN(max) ? 0 : max, floor);
        if (m <= 0) return 1;
        double p = Math.pow(10, Math.floor(Math.log10(m)));
        for (double k : new double[] {1, 2, 2.5, 5, 10}) {
            if (k * p >= m - 1e-6) return (float) (k * p);
        }
        return (float) (10 * p);
    }

    public static float max(float[] v) {
        float m = Float.NaN;
        for (float s : v) if (!Float.isNaN(s)) m = Float.isNaN(m) ? s : Math.max(m, s);
        return m;
    }

    /** Pixel row (0 = top) of value {@code v} in a graph of {@code height} pixels scaled 0..max. */
    public static int y(float v, float max, int height) {
        if (Float.isNaN(v) || max <= 0) return height;
        float c = Math.max(0, Math.min(1, v / max));
        return Math.round((1 - c) * (height - 1));
    }

    /** ARGB for a tick time: green below 25 ms, yellow below 50 ms, red above (the 20 TPS budget). */
    public static int loadColor(float ms) {
        if (Float.isNaN(ms)) return 0xFF808080;
        if (ms < 25) return 0xFF55DD55;
        if (ms < 50) return 0xFFFFDD44;
        return 0xFFFF5555;
    }

    /** Occupancy only. A transient peak prior to GC is not a leak diagnosis. */
    public static int heapColor(float value, float limit) {
        if (!Float.isFinite(limit) || limit <= 0 || !Float.isFinite(value) || value < 0) return 0xFFB5B5C0;
        float used = value / limit;
        return used >= .90f ? 0xFFFF6666 : used >= .80f ? 0xFFFFBB68 : 0xFF60E3B0;
    }

    /** Stable per-region hue (never red; red means MAIN). Same walk as the former overlay. */
    public static int regionColor(int id) {
        if (id == Integer.MIN_VALUE) return 0xFF8C8C8C;
        float hue = (float) ((0.08 + (id & 0x7fffffff) * 0.618034) % 1.0);
        hue = 0.08f + hue * 0.84f;
        return 0xFF000000 | hsv(hue, 0.8f, 1f);
    }

    static int hsv(float h, float s, float v) {
        int i = (int) (h * 6) % 6;
        float f = h * 6 - (int) (h * 6), p = v * (1 - s), q = v * (1 - f * s), t = v * (1 - (1 - f) * s);
        float r, g, b;
        switch (i) {
            case 0 -> { r = v; g = t; b = p; }
            case 1 -> { r = q; g = v; b = p; }
            case 2 -> { r = p; g = v; b = t; }
            case 3 -> { r = p; g = q; b = v; }
            case 4 -> { r = t; g = p; b = v; }
            default -> { r = v; g = p; b = q; }
        }
        return ((int) (r * 255) << 16) | ((int) (g * 255) << 8) | (int) (b * 255);
    }
}
