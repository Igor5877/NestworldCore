package net.nestworld.inspector.gui.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Lines over time with one scale. Missing points leave a gap and are never drawn as zero. Under the mouse: the time
 * and every value at once.
 */
public final class Chart {
    /** @param quiet stays grey even above the limit (the highest single values beside the mean) */
    public record Line(String name, int colour, double[] values, boolean quiet) {
        public Line(String name, int colour, double[] values) { this(name, colour, values, false); }
    }

    /** Something that happened at one moment; shown as a tick at the top edge. */
    public record Mark(long millis, int colour, String text) {}

    private final List<Line> lines = new ArrayList<>();
    private final List<Mark> marks = new ArrayList<>();
    private final String unit;
    private final long end, step;
    private double limit = Double.NaN, least = 0;
    private int margin;
    private String limitName = "";
    private boolean alarm;
    private Rect plot = Rect.EMPTY;
    private double top = 1, highest;
    private boolean cut;
    private long[] spanA, spanB;

    /** @param end time of the last point; step between two points, both in milliseconds */
    public Chart(String unit, long end, long step) {
        this.unit = unit;
        this.end = end;
        this.step = Math.max(1, step);
    }

    public Chart line(String name, int colour, double[] values) {
        lines.add(new Line(name, colour, values));
        return this;
    }

    public Chart quiet(String name, double[] values) {
        lines.add(new Line(name, Theme.OFF, values, true));
        return this;
    }

    public List<Line> lines() { return lines; }

    /** A dashed line with its meaning; {@code alarm} paints what is above it red. */
    public Chart limit(double value, String name, boolean alarm) {
        limit = value;
        limitName = name;
        this.alarm = alarm;
        return this;
    }

    /** The scale reaches at least this far, so that a quiet line does not look dramatic. */
    public Chart least(double v) { least = v; return this; }

    public Chart marks(List<Mark> m) { marks.addAll(m); return this; }

    /** Two marked intervals {from, to} in milliseconds, either may be null. */
    public Chart spans(long[] a, long[] b) {
        spanA = a;
        spanB = b;
        return this;
    }

    /** Room for the numbers of the scale: charts under each other get the same, so that their times line up. */
    public Chart margin(int w) { margin = w; return this; }

    public int margin(Ui ui) {
        int w = 0;
        for (String s : scale(ui)) w = Math.max(w, ui.width(s));
        return w;
    }

    public Rect plot() { return plot; }

    private int points() {
        int n = 0;
        for (Line l : lines) n = Math.max(n, l.values.length);
        return n;
    }

    public long start() { return end - Math.max(0, points() - 1) * step; }

    public long timeAt(double px) {
        double f = plot.w() <= 1 ? 1 : Math.max(0, Math.min(1, (px - plot.x()) / (plot.w() - 1)));
        return start() + Math.round(f * (end - start()));
    }

    public int xAt(long millis) {
        long len = Math.max(1, end - start());
        return plot.x() + (int) Math.round((double) (millis - start()) / len * (plot.w() - 1));
    }

    private int y(double v) { return plot.bottom() - 1 - (int) Math.round(Math.max(0, Math.min(1, v / top)) * (plot.h() - 1)); }

    /** 1, 2, 2.5 or 5 times a power of ten, not below {@code v}. */
    public static double nice(double v) {
        if (!(v > 0) || Double.isInfinite(v)) return 1;
        double p = Math.pow(10, Math.floor(Math.log10(v)));
        for (double k : new double[] {1, 2, 2.5, 5, 10}) if (v <= k * p * 1.0000001) return k * p;
        return 10 * p;
    }

    /** The value that 19 of 20 points stay below; NaN without points. */
    private double usual() {
        int n = 0;
        for (Line l : lines) for (double v : l.values) if (!Double.isNaN(v)) n++;
        if (n == 0) return Double.NaN;
        double[] all = new double[n];
        n = 0;
        for (Line l : lines) for (double v : l.values) if (!Double.isNaN(v)) all[n++] = v;
        java.util.Arrays.sort(all);
        return all[Math.min(n - 1, n * 19 / 20)];
    }

    /**
     * Finds the top of the scale; returns the three words beside it, from below. A few moments far above all others would
     * press the rest flat to the bottom: the scale then ends above the usual values, and the highest one is written out.
     */
    private String[] scale(Ui ui) {
        double high = Math.max(least, Double.isNaN(limit) ? 0 : limit * 1.12), usual = usual(), room = Math.max(high, Double.isNaN(usual) ? 0 : usual * 1.5);
        highest = 0;
        for (Line l : lines) for (double v : l.values) if (!Double.isNaN(v)) highest = Math.max(highest, v);
        cut = highest > nice(room) * 2;
        high = cut ? room : Math.max(high, highest);
        boolean gib = "MiB".equals(unit) && high >= 1024;
        top = gib ? nice(high / 1024) * 1024 : nice(high);
        return new String[] {"0", ui.num.mark(top / 2, unit, gib && top / 2 < 1024), ui.num.mark(top, unit, true)};     // half of 1 GiB is said in MiB
    }

    public void draw(Ui ui, Rect r) {
        String[] scale = scale(ui);
        boolean any = false;
        for (Line l : lines) for (double v : l.values) if (!Double.isNaN(v)) { any = true; break; }
        int left = Math.max(margin, margin(ui));
        plot = new Rect(r.x() + left + 5, r.y() + 3, Math.max(8, r.w() - left - 6), Math.max(8, r.h() - 15));
        ui.fill(plot, Theme.WELL);
        for (int i = 0; i < 3; i++) {
            int gy = y(top * i / 2);
            ui.fill(plot.x(), gy, plot.w(), 1, Theme.GRID);
            if (i != 1 || plot.h() >= 34) ui.lineRight(scale[i], new Rect(r.x(), gy - 5, left, 10), Theme.FAINT);
        }
        times(ui, r);
        if (!any) {
            String s = ui.say.t("chart.none");
            int w = Math.min(ui.width(s) + 8, plot.w());
            ui.fill(plot.x() + (plot.w() - w) / 2, plot.y() + plot.h() / 2 - 6, w, 12, Theme.WELL);        // off the grid line
            ui.line(s, plot, Theme.FAINT, 1, false);
            return;
        }
        span(ui, spanA, Theme.SIDE_A);
        span(ui, spanB, Theme.SIDE_B);
        ui.clip(plot);
        for (Line l : lines) line(ui, l, lines.size() == 1);
        ui.unclip();
        if (cut) summit(ui);
        if (!Double.isNaN(limit)) {
            int ly = y(limit);
            for (int x = plot.x(); x < plot.right(); x += 5) ui.fill(x, ly, Math.min(3, plot.right() - x), 1, Theme.FAINT);
            int w = ui.width(limitName);
            ui.fill(plot.x() + 2, ly - 10, w + 4, 9, Theme.alpha(Theme.WELL, 210));
            ui.text(limitName, plot.x() + 4, ly - 9, Theme.MUTED);
        }
        for (Mark m : marks) {
            if (m.millis < start() || m.millis > end) continue;
            int x = xAt(m.millis);
            ui.fill(x, plot.y(), 1, 5, m.colour);
            ui.fill(x - 1, plot.y(), 3, 2, m.colour);
        }
        hover(ui);
    }

    /** An arrow where the line leaves the picture, with the value it reached. */
    private void summit(Ui ui) {
        int total = points();
        for (Line l : lines) for (int i = 0; i < l.values.length; i++) {
            if (l.values[i] != highest) continue;
            int x = Math.max(plot.x() + 2, Math.min(plot.right() - 3, xAt(start() + (i + total - l.values.length) * step))), y = plot.y() + 1;
            int col = alarm && highest > limit ? Theme.RED_TEXT : Theme.INK;
            for (int k = 0; k < 3; k++) ui.fill(x - k, y + k, 2 * k + 1, 1, col);
            String s = ui.num.value(highest, unit);
            int w = ui.width(s), tx = x + 6 + w <= plot.right() ? x + 6 : x - 5 - w;
            ui.fill(tx - 1, y, w + 2, 9, Theme.alpha(Theme.WELL, 210));
            ui.text(s, tx, y + 1, Theme.MUTED);
            return;
        }
    }

    private void span(Ui ui, long[] s, int colour) {
        if (s == null) return;
        int a = Math.max(plot.x(), xAt(Math.min(s[0], s[1]))), b = Math.min(plot.right(), xAt(Math.max(s[0], s[1])) + 1);
        if (b <= a) return;
        ui.fill(a, plot.y(), b - a, plot.h(), Theme.alpha(colour, 44));
        ui.fill(a, plot.y(), 1, plot.h(), colour);
        ui.fill(b - 1, plot.y(), 1, plot.h(), colour);
    }

    private void times(Ui ui, Rect r) {
        long from = start(), len = end - from;
        if (len <= 0) return;
        int y = plot.bottom() + 2, n = plot.w() >= 260 ? 4 : plot.w() >= 130 ? 2 : 1;
        if (len < n * 1000L) n = (int) Math.max(1, len / 1000);                          // no second is named twice
        for (int i = 0; i <= n; i++) {
            long t = from + len * i / n;
            String s = len < 10 * 60_000L ? ui.num.clock(t) : ui.num.clockShort(t);
            int w = ui.width(s), x = plot.x() + (plot.w() - 1) * i / n;
            ui.text(s, Math.max(plot.x(), Math.min(plot.right() - w, x - w / 2)), y, Theme.FAINT);
        }
    }

    /** One vertical stroke per column: from the lowest to the highest value that falls into it. */
    private void line(Ui ui, Line l, boolean area) {
        double[] v = l.values;
        int n = v.length, total = points(), shift = total - n, w = plot.w(), base = plot.bottom() - 1;
        int before = Integer.MIN_VALUE;
        for (int c = 0; c < w; c++) {
            double lo = Double.NaN, hi = Double.NaN;
            if (total - 1 > w) {
                int a = (int) ((long) c * total / w) - shift, b = Math.max(a + 1, (int) ((long) (c + 1) * total / w) - shift);
                for (int i = Math.max(0, a); i < b && i < n; i++) {
                    if (Double.isNaN(v[i])) continue;
                    lo = Double.isNaN(lo) ? v[i] : Math.min(lo, v[i]);
                    hi = Double.isNaN(hi) ? v[i] : Math.max(hi, v[i]);
                }
            } else {
                double p = total <= 1 ? 0 : (double) c * (total - 1) / Math.max(1, w - 1) - shift;
                int i = (int) Math.floor(p);
                double f = p - i;
                double a = i >= 0 && i < n ? v[i] : Double.NaN, b = i + 1 >= 0 && i + 1 < n ? v[i + 1] : Double.NaN;
                if (f < 1e-6) lo = a; else if (!Double.isNaN(a) && !Double.isNaN(b)) lo = a + (b - a) * f;
                else if (f < .5 && total * 4 < w) lo = Double.NaN;
                hi = lo;
            }
            if (Double.isNaN(lo)) { before = Integer.MIN_VALUE; continue; }
            int y0 = y(hi), y1 = y(lo);
            if (before != Integer.MIN_VALUE) { if (before < y0) y0 = before + 1; if (before > y1) y1 = before - 1; }
            y0 = Math.min(y0, y(hi));
            y1 = Math.max(y1, y(lo));
            int x = plot.x() + c;
            if (area) ui.fill(x, y1 + 1, 1, base - y1, Theme.alpha(l.colour, 26));
            if (alarm && !l.quiet && hi > limit) {
                int cut = Math.min(y1, y(limit));
                ui.fill(x, y0, 1, cut - y0 + 1, Theme.RED);
                if (y1 > cut) ui.fill(x, cut + 1, 1, y1 - cut, l.colour);
            } else {
                ui.fill(x, y0, 1, y1 - y0 + 1, l.colour);
            }
            before = y(hi) == y(lo) ? y(lo) : (y(hi) + y(lo)) / 2;
        }
    }

    private void hover(Ui ui) {
        if (!ui.hot(plot)) return;
        long at = timeAt(ui.mouseX());
        int total = points();
        int i = (int) Math.round((double) (at - start()) / step);
        i = Math.max(0, Math.min(total - 1, i));
        long t = start() + i * step;
        int x = xAt(t);
        ui.fill(x, plot.y(), 1, plot.h(), Theme.alpha(Theme.INK, 80));
        StringBuilder b = new StringBuilder(ui.num.clock(t));
        for (Line l : lines) {
            int k = i - (total - l.values.length);
            double v = k >= 0 && k < l.values.length ? l.values[k] : Double.NaN;
            b.append('\n').append(l.name).append(": ").append(ui.num.value(v, unit));
            if (!Double.isNaN(v)) {
                int py = y(v);
                ui.fill(x - 2, py - 2, 5, 5, Theme.WELL);
                ui.fill(x - 1, py - 1, 3, 3, l.colour);
            }
        }
        for (Mark m : marks) if (Math.abs(xAt(m.millis) - ui.mouseX()) <= 3) b.append('\n').append(ui.num.clock(m.millis)).append("  ").append(m.text);
        ui.tip(plot, b.toString());
    }

    /** Names of the lines with their colours; returns the width used. */
    public static int legend(Ui ui, List<Line> lines, int x, int y) {
        int at = x;
        for (Line l : lines) {
            ui.fill(at, y + 3, 7, 2, l.colour);
            at += 10 + ui.text(l.name, at + 10, y, Theme.MUTED) + 12;
        }
        return at - x;
    }
}
