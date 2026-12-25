package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Page;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Series;
import net.nestworld.inspector.gui.ui.Chart;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.Availability;
import net.nestworld.inspector.sdk.model.MetricHistory;
import net.nestworld.inspector.sdk.model.TelemetryEvent;
import net.nestworld.inspector.sdk.spi.Request;

/** What the numbers did in the last minute, hour or day; two stretches of time can be compared by marking them. */
public final class HistoryPage extends Page {
    private static final int[] EVERY = {1000, 2000, 10_000, 60_000};
    private static final long[] LENGTH = {60_000, 300_000, 3_600_000, 86_400_000};
    private static final int MOST = 5;
    private static final Set<String> BAD = Set.of("LOAD_PEAK", "FAULT", "HANG", "QUARANTINE", "INCIDENT");
    private int tier = 2;
    private Set<String> shown;
    private boolean aside;
    private String kind = "";
    private long[] a, b, drag;
    private final Scroll charts = new Scroll(), side = new Scroll();

    public HistoryPage(Hub hub) { super(hub); }

    @Override
    public void reset() { a = b = drag = null; }

    /** @param target names of series with commas between them; shown now, the user's own choice is kept for the next time */
    @Override
    public void show(Object target) {
        if (!(target instanceof String s)) return;
        shown = new LinkedHashSet<>(List.of(s.split(",")));
        if (tier == 0) tier = 2;
        aside = false;
    }

    @Override
    public boolean back() {
        if (a == null) return false;
        a = b = null;
        return true;
    }

    private Set<String> shown() {
        if (shown == null) {
            shown = new LinkedHashSet<>();
            for (String s : hub.host.pref("history.series", "mspt,tps,heapUsedMb").split(",")) if (!s.isBlank()) shown.add(s.trim());
        }
        return shown;
    }

    private void toggle(String name) {
        if (!shown().remove(name)) {
            if (shown.size() >= MOST) { hub.toast(n("history.most", MOST), false); return; }
            shown.add(name);
        }
        hub.host.keep("history.series", String.join(",", shown));
    }

    /** An older Core has no telemetry section, but still keeps three plain histories. */
    private Live<MetricHistory> history(int tier, List<String> series, int points, long every) {
        Live<MetricHistory> l = data().poll(new Request.TelemetryHistory(tier, series, points), every);
        if (l.failed() && !l.has() && l.state() == Availability.UNAVAILABLE) return data().poll(new Request.History(Math.max(0, tier - 1)), Math.max(5000, every));
        return l;
    }

    @Override
    public void draw(Rect r) {
        Flow f = Hub.controls(title(r, t("tab.history")));
        int k = ui.tabs(f, List.of(t("history.tier.0"), t("history.tier.1"), t("history.tier.2"), t("history.tier.3")), tier);
        if (k != tier) { tier = k; a = b = null; }
        boolean wide = r.w() >= 520;
        if (!wide) {
            f.space(8);
            String s = t(aside ? "history.charts" : "history.choose");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) aside = !aside;
        }
        Rect body = r.dropTop(f.bottom() - r.y() + 7);
        List<String> want = new ArrayList<>(tier == 0 ? List.of("mspt") : shown());
        Live<MetricHistory> h = history(tier, want, 1440, EVERY[tier]);
        long since = Math.max(1, (session().sourceNow() - LENGTH[tier]) / 60_000 * 60_000);        // a round minute: the same question for a while
        Live<List<TelemetryEvent>> e = data().poll(new Request.TelemetryEvents(since, null, 200), 5000);
        if (wide) {
            Rect s = body.tail(230);
            ui.fill(s.x() - 8, s.y(), 1, s.h(), Theme.EDGE);
            charts(body.dropTail(246), h, want, e);
            side(s, h, e);
        } else if (aside) side(body, h, e); else charts(body, h, want, e);
    }

    // ------------------------------------------------------------------ charts

    private static long step(MetricHistory h) { return h.stepSeconds() <= 0 ? 50 : h.stepSeconds() * 1000L; }

    private void charts(Rect r, Live<MetricHistory> l, List<String> want, Live<List<TelemetryEvent>> events) {
        if (empty(r, l)) return;
        MetricHistory h = l.value();
        List<String> names = new ArrayList<>();
        for (String s : want) if (h.names().contains(s)) names.add(s);
        if (names.isEmpty()) { nothing(r, t(want.isEmpty() ? "history.nothing" : "chart.none")); return; }
        List<Chart.Mark> marks = new ArrayList<>();
        if (events.has()) for (TelemetryEvent e : events.value()) if (kind.isEmpty() || kind.equals(e.kind()))
            marks.add(new Chart.Mark(e.timeMillis(), BAD.contains(e.kind()) ? Theme.AMBER : Theme.FAINT, eventName(e)));
        String how = t(tier == 0 ? "history.ticks" : "history.how");
        int n = names.size(), foot = ui.paraHeight(how, r.w()) + 2, each = Math.max(78, Math.min(n == 1 ? 260 : 190, (r.h() - foot) / n)), margin = 0;
        List<Chart> all = new ArrayList<>();
        for (String s : names) {
            Chart c = chart(s, h).marks(marks);
            margin = Math.max(margin, c.margin(ui));
            all.add(c);
        }
        Rect k = ui.beginScroll(r, charts);
        int y = k.y();
        for (int i = 0; i < n; i++) {
            Rect c = new Rect(k.x(), y, k.w(), each - 8);
            if (ui.visible(c.y(), c.h())) chart(c, names.get(i), all.get(i).margin(margin), h);
            y += each;
        }
        y += ui.para(how, k.x(), y, k.w(), Theme.FAINT);
        ui.endScroll(y);
        stale(r.top(12), l);
    }

    private Chart chart(String name, MetricHistory h) {
        double[] m = h.get(name + ".max");
        boolean peaks = m.length > 0 && Series.peaks(name);
        Chart c = new Chart(Series.unit(name), h.endEpochSecond() * 1000, step(h));
        if (peaks) c.quiet(t("history.max"), m);
        c.line(peaks ? t("history.mean") : seriesName(name), Theme.DATA, h.get(name));
        if (name.equals("mspt") || name.equals("msptP95")) c.limit(Hub.BUDGET, t("budget.limit"), true);
        return name.equals("tps") ? c.least(20) : c;
    }

    private void chart(Rect r, String name, Chart c, MetricHistory h) {
        long[] one = a, two = b;
        if (drag != null) { if (a == null || b != null) { one = drag; two = null; } else two = drag; }
        c.spans(one, two);
        int w = ui.text(seriesName(name), r.x(), r.y(), Theme.INK);
        ui.tip(new Rect(r.x(), r.y() - 1, w, 11), ui.say.or("series." + name + ".tip", name));
        ui.lineRight(num.value(Series.last(h.get(name)), Series.unit(name)), new Rect(r.right() - 90, r.y() - 1, 90, 10), Theme.MUTED);
        if (c.lines().size() > 1) Chart.legend(ui, c.lines(), r.x() + w + 14, r.y());
        c.draw(ui, r.dropTop(12));
        mark(c, name);
    }

    /** Dragging over a chart marks a stretch of time; the second one is compared with the first. */
    private void mark(Chart c, String name) {
        Object owner = "history:" + name;
        if (ui.dragging(owner, c.plot())) {
            long t = c.timeAt(ui.mouseX());
            if (drag == null) drag = new long[] {t, t};
            drag[1] = t;
        }
        if (ui.dropped(owner) && drag != null) {
            long from = Math.min(drag[0], drag[1]), to = Math.max(drag[0], drag[1]);
            if (Math.abs(c.xAt(to) - c.xAt(from)) < 3) { a = b = null; }                              // a plain click clears the marks
            else if (a == null || b != null) { a = new long[] {from, to}; b = null; }
            else b = new long[] {from, to};
            drag = null;
        }
    }

    private String seriesName(String s) { return ui.say.or("series." + s, s); }

    // ------------------------------------------------------------------ beside the charts

    private void side(Rect r, Live<MetricHistory> h, Live<List<TelemetryEvent>> events) {
        Rect k = ui.beginScroll(r, side);
        int x = k.x(), y = k.y(), w = k.w();
        if (a != null && h.has()) y = compare(h.value(), x, y, w) + 10;
        if (tier > 0) y = series(x, y, w) + 8;
        y = events(events, x, y, w);
        ui.endScroll(y + 4);
    }

    private int compare(MetricHistory h, int x, int y, int w) {
        ui.line(t(b == null ? "history.one" : "history.two"), new Rect(x, y, w - 14, 10), Theme.INK, 0, true);
        if (ui.iconButton(new Rect(x + w - 12, y - 1, 12, 12), Icon.CLOSE, t("history.clear"), true)) { a = b = null; return y + 14; }
        y += 14;
        y = span("A", a, Theme.SIDE_A, x, y, w);
        if (b != null) y = span("B", b, Theme.SIDE_B, x, y, w);
        else y += ui.para(t("history.second"), x, y + 1, w, Theme.FAINT) + 3;
        long step = step(h), end = h.endEpochSecond() * 1000;
        for (String s : tier == 0 ? List.of("mspt") : shown()) {
            if (!h.names().contains(s)) continue;
            double[] v = h.get(s), m = h.get(s + ".max");
            String unit = Series.unit(s);
            Series.Stats p = stats(v, m, a, end, step), q = b == null ? null : stats(v, m, b, end, step);
            y = heading(seriesName(s), x, y + 5, w);
            y = row(t("history.mean"), p.mean(), q == null ? null : q.mean(), unit, x, y, w);
            if (Series.peaks(s)) y = row(t("history.max"), p.max(), q == null ? null : q.max(), unit, x, y, w);
            if (q != null && p.mean() > 0 && !Double.isNaN(q.mean())) {
                double d = q.mean() / p.mean() - 1;
                String words = Math.abs(d) < .005 ? t("history.same") : t(d > 0 ? "history.more" : "history.less", num.share(Math.abs(d)));
                ui.line(words, new Rect(x, y, w, 10), Theme.MUTED);
                y += 12;
            }
        }
        return y;
    }

    private int span(String name, long[] s, int colour, int x, int y, int w) {
        ui.fill(x, y + 1, 7, 7, colour);
        ui.line(name + "  " + t("map.range", num.clock(s[0]), num.clock(s[1])), new Rect(x + 11, y, w - 11, 9), Theme.INK);
        return y + 12;
    }

    private static Series.Stats stats(double[] v, double[] m, long[] s, long end, long step) {
        int last = v.length - 1;
        return Series.Stats.of(v, m, last - (int) ((end - s[0]) / step), last - (int) ((end - s[1] + step - 1) / step));
    }

    private int row(String label, double p, Double q, String unit, int x, int y, int w) {
        int col = 62;
        ui.line(label, new Rect(x, y, w - (q == null ? col : 2 * col) - 4, 10), Theme.FAINT);
        ui.lineRight(num.value(p, unit), new Rect(x + w - (q == null ? col : 2 * col), y, col, 10), Theme.INK);
        if (q != null) ui.lineRight(num.value(q, unit), new Rect(x + w - col, y, col, 10), Theme.INK);
        return y + 12;
    }

    /** Every series the server has, with its newest value; a press puts it on the page or takes it away. */
    private int series(int x, int y, int w) {
        Live<MetricHistory> l = history(1, List.of(), 60, 4000);
        y = heading(t("history.series"), x, y, w);
        if (!l.has()) {
            ui.line(net.nestworld.inspector.gui.Why.of(ui.say, l.state(), l.error()).title(), new Rect(x, y, w, 10), Theme.FAINT);
            return y + 12;
        }
        for (String s : Series.sorted(l.value().names())) {
            Rect line = new Rect(x, y - 2, w, 13);
            boolean on = shown().contains(s), hot = ui.hot(line);
            if (hot) ui.fill(line, Theme.RAISED);
            ui.outline(new Rect(x + 1, y, 8, 8), on ? Theme.RED : hot ? Theme.MUTED : Theme.OFF);
            if (on) ui.fill(x + 3, y + 2, 4, 4, Theme.RED);
            double[] v = l.value().get(s);
            String now = num.value(Series.last(v), Series.unit(s));
            int vw = ui.width(now), sw = 34, from = Math.min(x + w - vw - sw - 7, x + w - 58 - sw);          // the small pictures stand under each other
            ui.line(seriesName(s), new Rect(x + 13, y - 1, from - x - 17, 10), on ? Theme.INK : Theme.MUTED);
            spark(ui, v, new Rect(from, y - 1, sw, 9));
            ui.text(now, x + w - vw - 1, y, on ? Theme.INK : Theme.MUTED);
            if (ui.say.has("series." + s + ".tip")) ui.tip(line, t("series." + s + ".tip"));
            if (ui.area("series:" + s, line)) toggle(s);
            y += 13;
        }
        return y;
    }

    /** The shape of a series without numbers. */
    static void spark(Ui ui, double[] v, Rect r) {
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (double d : v) if (!Double.isNaN(d)) { lo = Math.min(lo, d); hi = Math.max(hi, d); }
        if (lo > hi) return;
        double span = Math.max(hi - lo, Math.max(1e-9, hi * .2));                               // a nearly constant value stays a flat line
        for (int i = 0; i < r.w(); i++) {
            double d = v.length == 0 ? Double.NaN : v[Math.min(v.length - 1, i * v.length / r.w())];
            if (!Double.isNaN(d)) ui.fill(r.x() + i, r.bottom() - 1 - (int) Math.round((d - lo) / span * (r.h() - 1)), 1, 1, Theme.FAINT);
        }
    }

    private String eventName(TelemetryEvent e) { return ui.say.or("event." + e.kind(), e.kind()); }

    private int events(Live<List<TelemetryEvent>> l, int x, int y, int w) {
        y = heading(t("history.events"), x, y, w);
        if (!l.has()) {
            ui.line(net.nestworld.inspector.gui.Why.of(ui.say, l.state(), l.error()).title(), new Rect(x, y, w, 10), Theme.FAINT);
            return y + 12;
        }
        if (l.value().isEmpty()) return y + ui.para(t("history.events.none"), x, y, w, Theme.FAINT);
        Set<String> kinds = new TreeSet<>();
        for (TelemetryEvent e : l.value()) kinds.add(e.kind());
        List<String> options = new ArrayList<>();
        options.add("");
        options.addAll(kinds);
        if (!options.contains(kind)) kind = "";
        if (kinds.size() > 1) {
            kind = ui.select(new Rect(x, y, Math.min(w, 170), Ui.BUTTON), t("history.kind"), options, kind, s -> s.isEmpty() ? t("history.kind.all") : ui.say.or("event." + s, s));
            y += 21;
        }
        List<TelemetryEvent> rows = new ArrayList<>(l.value());
        rows.sort(java.util.Comparator.comparingLong(TelemetryEvent::timeMillis).reversed());
        int n = 0;
        for (TelemetryEvent e : rows) {
            if (!kind.isEmpty() && !kind.equals(e.kind())) continue;
            if (++n > 60) break;
            if (ui.visible(y - 1, 12)) {
                boolean bad = BAD.contains(e.kind());
                String v = e.value() != null && e.value().isKnown() ? num.measure(e.value()) : "", time = num.when(e.timeMillis(), ui.now());
                int tw = ui.width(time), vw = ui.width(v);
                ui.text(time, x, y, Theme.FAINT);
                ui.line(eventName(e), new Rect(x + tw + 7, y - 1, w - tw - vw - 14, 10), bad ? Theme.AMBER : Theme.INK);
                ui.text(v, x + w - vw, y, Theme.MUTED);
                Rect line = new Rect(x, y - 1, w, 12);
                String where = Names.component(ui.say, e.component());
                ui.tip(line, (where.isEmpty() ? "" : where + "\n") + (e.text() == null || e.text().isEmpty() ? eventName(e) : said(e.text())));
            }
            y += 12;
        }
        return y;
    }
}
