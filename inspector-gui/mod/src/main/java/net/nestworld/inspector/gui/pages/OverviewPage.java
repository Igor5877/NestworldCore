package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.List;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Page;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Verdict;
import net.nestworld.inspector.gui.ui.Chart;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Num;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.ArticleSummary;
import net.nestworld.inspector.sdk.model.DimensionInfo;
import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.Issue;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.MemoryInfo;
import net.nestworld.inspector.sdk.model.MetricHistory;
import net.nestworld.inspector.sdk.model.PublicStatus;
import net.nestworld.inspector.sdk.model.ServerDetails;
import net.nestworld.inspector.sdk.model.ServerOverview;
import net.nestworld.inspector.sdk.spi.Request;

/** Is the server all right, how much of the tick is left, and what needs a look. */
public final class OverviewPage extends Page {
    private final Scroll scroll = new Scroll();

    public OverviewPage(Hub hub) { super(hub); }

    @Override
    public void draw(Rect r) {
        if (session().staff()) staff(r); else player(r);
    }

    // ------------------------------------------------------------------ staff

    private void staff(Rect r) {
        Live<ServerOverview> lo = session().overview();
        if (empty(r, lo)) return;
        ServerOverview o = lo.value();
        Live<List<Issue>> li = data().stream(new Request.ActiveIssues());
        Live<ServerDetails> ld = data().stream(new Request.ServerDetailsOf());
        ServerDetails d = ld.value();
        List<Issue> issues = attention(li.value());

        Rect in = ui.beginScroll(r, scroll);
        int y = in.y(), w = in.w(), x = in.x();
        long silent = lo.age(ui.now(), session().sourceNow());
        Verdict v = Verdict.of(ui.say, num, o.tps(), o.msptMean(), silent, li.value());
        y = verdict(v, x, y, w);
        y = budget(o, d, x, y + 8, w) + 14;

        boolean two = w >= 560;
        int lw = two ? (w - 24) * 6 / 10 : w, rx = two ? x + lw + 24 : x, rw = two ? w - lw - 24 : w;
        int left = y, right = y;
        if (!two) right = left = attention(li, issues, x, y, w) + 12;
        else right = attention(li, issues, rx, right, rw) + 12;
        int rows = o.dimensions().isEmpty() ? 0 : 39 + o.dimensions().size() * Ui.ROW;
        left = history(x, left, lw, two ? Math.max(100, Math.min(230, in.y() + r.h() - left - 13 - rows - 8)) : 104) + 14;
        left = dimensions(o.dimensions(), x, left, lw);
        if (!two) right = left + 14;
        right = vitals(o, d, rx, right, rw);
        ui.endScroll(Math.max(left, right) + 4);
    }

    /** Only what asks for attention; notes about healthy things stay in the diagnostics page. */
    private static List<Issue> attention(List<Issue> all) {
        List<Issue> l = new ArrayList<>();
        if (all != null) for (Issue i : all) if (i.level() != Health.NORMAL) l.add(i);
        l.sort((a, b) -> Integer.compare(rank(b.level()), rank(a.level())));
        return l;
    }

    private static int rank(Health h) { return h == Health.CRITICAL ? 3 : h == Health.WARNING ? 2 : h == Health.UNKNOWN ? 1 : 0; }

    private int verdict(Verdict v, int x, int y, int w) {
        float scale = ui.largeWidth(v.title(), 2, true) <= w ? 2 : 1.5f;
        int h = ui.largeHeight(scale);
        if (ui.largeWidth(v.title(), scale, true) > w) {
            for (String s : ui.wrap(v.title(), w)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        } else {
            ui.large(v.title(), x, y, v.level() == Health.CRITICAL ? Theme.RED_TEXT : v.level() == Health.WARNING ? Theme.AMBER : Theme.INK, scale, true);
            y += h + 4;
        }
        if (v.detail().isEmpty()) return y;
        return y + ui.para(v.detail(), x, y, w, Theme.MUTED);
    }

    /**
     * The 50 ms of a tick as one bar. The Core defines waiting as tick time minus the main thread's CPU time over the
     * same 10 seconds, so the two parts are drawn only when both windows are known; work on other threads runs beside
     * it and gets its own thin line.
     */
    private int budget(ServerOverview o, ServerDetails d, int x, int y, int w) {
        Measure total = d != null && d.tick10s() != null && d.tick10s().mean().isKnown() ? d.tick10s().mean() : Measure.unknown("ms");
        boolean split = total.isKnown() && o.serialMs().isKnown();
        double whole = split ? Math.max(total.value(), o.serialMs().value()) : o.msptMean().orElse(Double.NaN);
        double scale = Math.max(Hub.BUDGET * 1.2, Double.isNaN(whole) ? 0 : whole * 1.05);
        int h = 16, bx = x + (int) Math.round(w * Hub.BUDGET / scale);
        Rect bar = new Rect(x, y, w, h);
        ui.panel(new Rect(x - 1, y - 1, w + 2, h + 2), Theme.WELL, Theme.EDGE);
        for (int ms = 10; ms < scale; ms += 10) if (ms != 50) ui.fill(x + (int) Math.round(w * ms / scale), y + h - 3, 1, 3, Theme.OFF);
        if (!Double.isNaN(whole)) {
            int full = (int) Math.round(w * whole / scale), work = split ? (int) Math.round(w * o.serialMs().value() / scale) : full;
            ui.fill(x, y, work, h, Theme.DATA);
            if (full > work) for (int i = work; i < full; i++) if ((i & 3) < 2) ui.fill(x + i, y, 1, h, Theme.OFF);   // waiting: hatched, so not a second colour
            if (full > bx - x) ui.fill(bx, y, full - (bx - x), 3, Theme.RED);
        }
        ui.fill(bx, y - 4, 1, h + 8, whole > Hub.BUDGET ? Theme.RED : Theme.INK);
        ui.tip(bar, t("budget.tip"));
        y += h + 4;
        int right = x + w;
        String b = t("budget.limit");
        int bw = ui.width(b);
        ui.text(b, Math.min(right - bw, bx - bw / 2), y, whole > Hub.BUDGET ? Theme.RED_TEXT : Theme.FAINT);
        int free = Math.min(right - bw, bx - bw / 2) - 8 - x;
        int at = x;
        if (split) {
            at += swatch(at, y, Theme.DATA, false, t("budget.work", num.ms(o.serialMs())), free);
            double wait = Math.max(0, total.value() - o.serialMs().value());
            if (at < x + free) at += swatch(at, y, Theme.OFF, true, t("budget.wait", num.ms(wait)), x + free - at);
        } else {
            at += swatch(at, y, Theme.DATA, false, t("budget.tick", num.ms(whole)), free);
            String own = o.serialMs().isKnown() ? t("budget.work", num.ms(o.serialMs())) : "";     // another window than the mean tick, so not a part of the bar
            if (!own.isEmpty() && at + ui.width(own) + 14 < x + free) { ui.text(own, at, y, Theme.FAINT); at += ui.width(own) + 14; }
        }
        if (o.parallelMs().isKnown()) {
            String s = t("budget.parallel", num.ms(o.parallelMs()));
            if (at + ui.width(s) + 10 < x + free) ui.text(s, at, y, Theme.FAINT);
            else { y += 11; ui.line(s, new Rect(x, y, w, 10), Theme.FAINT); }
        }
        return y + 9;
    }

    private int swatch(int x, int y, int col, boolean hatched, String s, int w) {
        for (int i = 0; i < 7; i++) if (!hatched || (i & 3) < 2) ui.fill(x + i, y + 1, 1, 6, col);
        ui.line(s, new Rect(x + 10, y - 1, Math.max(0, w - 10), 10), Theme.MUTED);
        return Math.min(w, 10 + ui.width(s)) + 14;
    }

    private int history(int x, int y, int w, int h1) {
        Live<MetricHistory> h = data().poll(new Request.History(0), 10_000);
        y = heading(t("overview.history"), x, y, w);
        Rect r = new Rect(x, y, w, h1);
        if (empty(r, h)) return r.bottom();
        MetricHistory m = h.value();
        new Chart("ms", m.endEpochSecond() * 1000, m.stepSeconds() * 1000L).line(t("series.mspt"), Theme.DATA, m.get("mspt"))
                .limit(Hub.BUDGET, t("budget.limit"), true).draw(ui, r);
        return r.bottom();
    }

    private int dimensions(List<DimensionInfo> l, int x, int y, int w) {
        if (l.isEmpty()) return y;
        y = heading(t("overview.dimensions"), x, y, w);
        int[] c = {60, 44, 50, 46};
        String[] names = {t("col.tick"), t("col.players"), t("col.chunks"), t("col.regions")};
        int at = x + w;
        for (int i = 3; i >= 0; i--) {
            ui.line(names[i], new Rect(at - c[i], y, c[i] - 4, 10), Theme.FAINT, 2, false);
            at -= c[i];
        }
        y += 12;
        for (DimensionInfo d : l) {
            Rect row = new Rect(x, y, w, Ui.ROW);
            if (ui.hot(row)) ui.fill(row, Theme.RAISED);
            int name = x + 2;
            if (d.health() == Health.WARNING || d.health() == Health.CRITICAL) { ui.mark(d.health(), name, y + 4); name += 11; }
            at = x + w;
            String[] v = {num.count(d.regions()), num.count(d.loadedChunks()), num.count(d.players()), num.ms(d.tickMs())};
            for (int i = 0; i < 4; i++) {
                int k = 3 - i;
                ui.line(v[i], new Rect(at - c[k], y, c[k] - 4, Ui.ROW), i == 3 ? Theme.INK : Theme.MUTED, 2, false);
                at -= c[k];
            }
            ui.line(Names.dim(d.id()), new Rect(name, y, Math.max(0, at - name - 4), Ui.ROW), Theme.INK);
            if (ui.area("dim:" + d.id(), row)) hub.open(Tab.REGIONS, d.id());
            y += Ui.ROW;
        }
        return y;
    }

    private int attention(Live<List<Issue>> li, List<Issue> l, int x, int y, int w) {
        y = heading(t("overview.attention"), x, y, w);
        if (!li.has()) {
            ui.line(li.waiting() ? t("why.loading") : net.nestworld.inspector.gui.Why.of(ui.say, li.state(), li.error()).title(),
                    new Rect(x, y, w, 10), Theme.FAINT);
            return y + 12;
        }
        if (l.isEmpty()) {
            ui.icon(Icon.OK, x, y + 1, Theme.MINT);
            y += ui.para(t("overview.calm"), x + 12, y, w - 12, Theme.MUTED) - 10;
            return y + 12;
        }
        int shown = 0;
        for (Issue i : l) {
            if (++shown > 5) {
                if (ui.link(x + 12, y + 1, t("overview.more", l.size() - 5), w - 12)) hub.open(Tab.DIAGNOSTICS);
                y += 14;
                break;
            }
            List<String> name = ui.wrap(Names.issue(ui.say, i), w - 16);
            String sub = sub(i);
            Rect row = new Rect(x - 3, y - 2, w + 6, name.size() * Ui.LINE + 15);
            if (ui.hot(row)) ui.box(row, Theme.RAISED);
            ui.mark(i.level(), x, y + 1);
            for (int k = 0; k < name.size(); k++) ui.text(name.get(k), x + 13, y + k * Ui.LINE, Theme.INK);
            ui.line(sub, new Rect(x + 13, y + name.size() * Ui.LINE, w - 16, 10), Theme.FAINT);
            if (ui.area("issue:" + i.id(), row)) hub.open(Tab.DIAGNOSTICS, i.id());
            y += row.h() + 3;
        }
        return y;
    }

    private String sub(Issue i) {
        String where = Names.component(ui.say, i.component());
        String since = i.sinceMillis() > 0 ? t("since", num.span(Math.max(0, (session().sourceNow() - i.sinceMillis()) / 1000))) : "";
        return where.isEmpty() ? since : since.isEmpty() ? where : where + ", " + since;
    }

    private int vitals(ServerOverview o, ServerDetails d, int x, int y, int w) {
        y = heading(t("overview.vitals"), x, y, w);
        MemoryInfo m = o.memory();
        y = pair(t("vital.p95"), num.ms(o.msptP95()), o.msptP95().orElse(0) > Hub.BUDGET ? Theme.RED_TEXT : Theme.INK, x, y, w);
        y = pair(t("vital.max"), num.ms(o.msptMax()), o.msptMax().orElse(0) > Hub.BUDGET ? Theme.AMBER : Theme.INK, x, y, w);
        y = pair(t("vital.long"), num.count(o.longTicks10m()), x, y, w) + 4;
        int hc = m.health() == Health.CRITICAL ? Theme.RED_TEXT : m.health() == Health.WARNING ? Theme.AMBER : Theme.INK;
        y = pair(t("vital.heap"), num.mibOf(m.heapUsed().orElse(Double.NaN), m.heapMax().orElse(Double.NaN)), hc, x, y, w);
        if (m.heapUsed().isKnown() && m.heapMax().isKnown()) {
            double max = m.heapMax().value();
            Rect b = new Rect(x, y - 1, w, 3);
            ui.bar(b, m.heapUsed().value() / max, m.health() == Health.NORMAL ? Theme.MUTED : hc);
            if (m.heapAfterGc().isKnown() && m.afterGcHeapOnly()) {
                ui.fill(x + (int) Math.round(w * Math.min(1, m.heapAfterGc().value() / max)), y - 3, 1, 7, Theme.INK);
                ui.tip(new Rect(x, y - 4, w, 9), t("vital.heap.tip", num.mib(m.heapAfterGc().value())));
            }
            y += 6;
        }
        y = pair(t("vital.gc"), m.heapAfterGc().isKnown() ? num.mib(m.heapAfterGc().value()) : Num.NONE, x, y, w);
        if (d != null) {
            y = pair(t("vital.gc60"), num.ms(d.gc() == null ? Measure.unknown("ms") : d.gc().pauseMsLast60s()), x, y, w);
            y = pair(t("vital.cpu"), num.measure(d.cpuProcessPercent()), x, y, w);
        }
        y += 4;
        String players = num.count(o.playerCount());
        if (d != null && d.maxPlayers() > 0 && o.playerCount() >= 0) players = t("num.of", players, num.whole(d.maxPlayers()));
        y = pair(t("vital.players"), players, x, y, w);
        y = pair(t("vital.up"), num.span(o.uptimeSeconds()), x, y, w);
        y = pair(t("vital.core"), o.coreVersion() == null || o.coreVersion().isEmpty() ? Num.NONE : o.coreVersion(), x, y, w);
        return y;
    }

    // ------------------------------------------------------------------ player

    private void player(Rect r) {
        Live<PublicStatus> lp = session().publicStatus();
        Live<List<Issue>> li = data().stream(new Request.ActiveIssues());
        Rect in = ui.beginScroll(r, scroll);
        int x = in.x(), y = in.y(), w = in.w();
        if (lp.has()) {
            PublicStatus p = lp.value();
            Verdict v = p.isOff("tps") && p.isOff("mspt") ? new Verdict(Health.UNKNOWN, t("verdict.hidden"), t("verdict.hidden.more"))
                    : Verdict.of(ui.say, num, p.tps(), p.mspt(), lp.age(ui.now(), session().sourceNow()), null);
            y = verdict(v, x, y, w) + 14;
            int n = w >= 420 ? 4 : 2, cw = w / n;
            Object[][] all = {{"tps", num.tps(p.tps())}, {"mspt", num.ms(p.mspt())}, {"ping", p.pingMs().isKnown() ? num.dec(p.pingMs().value(), 0) + " " + t("unit.ms") : Num.NONE},
                    {"players", p.visiblePlayers().isKnown() ? num.whole((long) p.visiblePlayers().value()) : Num.NONE}};
            for (int i = 0; i < 4; i++) {
                String k = (String) all[i][0], value = p.isOff(k) ? t("public.off") : (String) all[i][1];
                int cx = x + i % n * cw, cy = y + i / n * 34;
                ui.line(t("public." + k), new Rect(cx, cy, cw - 8, 10), Theme.FAINT);
                if (p.isOff(k)) ui.line(value, new Rect(cx, cy + 13, cw - 8, 10), Theme.MUTED);
                else ui.large(value, cx, cy + 12, Theme.INK, 1.5f, true);
                String why = p.unavailable().get(k);
                ui.tip(new Rect(cx, cy, cw - 8, 28), p.isOff(k) ? t("public.off.tip") : why == null || why.isEmpty() ? t("public." + k + ".tip") : said(why));
            }
            y += (3 / n + 1) * 34 + 10;
        } else {
            Rect b = new Rect(x, y, w, 60);
            why(b, lp);
            y += 70;
        }
        y = own(li, x, y, w) + 14;
        y = heading(t("player.help"), x, y, w);
        Live<List<ArticleSummary>> la = data().once(new Request.ArticleSearch("", ui.say.locale()));
        if (la.has()) for (ArticleSummary a : la.value()) {
            if (ui.link(x, y + 1, a.title(), w)) hub.open(Tab.HELP, a.id());
            y += 13;
            y += ui.para(a.summary(), x, y, Math.min(w, 460), Theme.FAINT) + 5;
        }
        ui.endScroll(y + 4);
    }

    private int own(Live<List<Issue>> li, int x, int y, int w) {
        y = heading(t("player.own"), x, y, w);
        if (!li.has()) {
            net.nestworld.inspector.gui.Why k = net.nestworld.inspector.gui.Why.of(ui.say, li.state(), li.error());
            return y + ui.para(k.line(), x, y, Math.min(w, 460), Theme.FAINT);
        }
        if (li.value().isEmpty()) {
            ui.icon(Icon.OK, x, y + 1, Theme.MINT);
            y += ui.para(t("player.own.calm"), x + 12, y, w - 12, Theme.MUTED) - 10;
            return y + 12;
        }
        for (Issue i : li.value()) {
            ui.mark(i.level(), x, y + 1);
            ui.line(Names.issue(ui.say, i), new Rect(x + 13, y - 1, w - 13, 10), Theme.INK);
            y += 11;
            for (String s : Names.said(ui.say, i.id(), "advice", i.advice())) y += ui.para(s, x + 13, y, Math.min(w - 13, 460), Theme.MUTED);
            y += 4;
        }
        return y;
    }
}
