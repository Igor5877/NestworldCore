package net.nestworld.inspector.gui.pages;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Page;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.ui.Field;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Prose;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.commands.CommandCatalog;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.model.Article;
import net.nestworld.inspector.sdk.model.ArticleSummary;
import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.ImageRef;
import net.nestworld.inspector.sdk.model.KnowledgeCategory;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.MetricInfo;
import net.nestworld.inspector.sdk.spi.Request;

/** Articles that explain what the numbers mean and what to do, with the live value next to the explanation. */
public final class HelpPage extends Page {
    /** The panel's own article: it is about this window, so it is drawn here and not kept on a server. */
    private static final String SELF = "panel";
    private static final int COLUMN = 460;

    private final Field search = new Field(80);
    private final Scroll list = new Scroll(), page = new Scroll();
    private final Prose prose = new Prose();
    private final ArrayDeque<String> trail = new ArrayDeque<>();
    private final Map<String, String> pictures = new HashMap<>();
    private String article, typed = "", asked = "";
    private long typedAt;
    private List<ArticleSummary> found = List.of();

    public HelpPage(Hub hub) { super(hub); }

    @Override
    public void reset() {
        article = null;
        trail.clear();
        found = List.of();
    }

    /** @param target id of an article */
    @Override
    public void show(Object target) { if (target instanceof String s) read(s); }

    @Override
    public boolean back() {
        if (!trail.isEmpty()) { article = trail.pop(); page.to(0); return true; }
        if (article != null && narrow) { article = null; return true; }
        if (!search.isEmpty()) { search.set(""); return true; }
        return false;
    }

    private boolean narrow;

    private void read(String id) {
        if (id.equals(article)) return;
        if (article != null) trail.push(article);
        article = id;
        page.to(0);
    }

    // ------------------------------------------------------------------ the list

    @Override
    public void draw(Rect r) {
        narrow = r.w() < 520;
        Rect head = title(r, t("tab.help"));
        Rect body = r.dropTop(22);
        int side = Math.min(210, body.w() * 36 / 100);
        Rect l = !narrow ? body.left(side) : article == null ? body : null, d = !narrow ? body.dropLeft(side + 18) : article == null ? null : body;
        if (l != null) {
            ui.field(narrow ? new Rect(head.x(), head.y(), Math.min(head.w(), 240), Ui.BUTTON) : l.top(Ui.BUTTON), "help.search", search, t("help.search"));
            contents(narrow ? l : l.dropTop(22));
        }
        if (d == null) return;
        if (!narrow) ui.fill(d.x() - 9, d.y(), 1, d.h(), Theme.EDGE);
        if (narrow || !trail.isEmpty()) {
            String s = t("back");
            if (ui.button(new Rect(d.x(), d.y(), ui.buttonWidth(Icon.BACK, s), Ui.BUTTON), Icon.BACK, s, Ui.Look.QUIET, true, false)) { back(); return; }
            d = d.dropTop(20);
        }
        String id = article != null ? article : found.isEmpty() ? SELF : found.get(0).id();
        if (id.equals(SELF)) self(d); else article(d, id);
    }

    private void contents(Rect r) {
        String q = search.text().trim();
        if (!q.equals(typed)) { typed = q; typedAt = ui.now(); }
        if (q.isEmpty() || ui.now() - typedAt >= 140) asked = q;
        Live<List<ArticleSummary>> l = data().once(new Request.ArticleSearch(asked, ui.say.locale()));
        Live<List<KnowledgeCategory>> c = data().once(new Request.ArticleCategories(ui.say.locale()));
        if (l.has()) found = l.value();
        Rect in = ui.beginScroll(r, list);
        int y = in.y();
        String low = asked.toLowerCase(Locale.ROOT);
        if (low.isEmpty() || t("panel.title").toLowerCase(Locale.ROOT).contains(low) || t("panel.words").contains(low)) {
            y = section(t("help.panel"), in, y);
            y = row(SELF, t("panel.title"), in, y);
        }
        List<String> done = new ArrayList<>();
        if (c.has()) for (KnowledgeCategory k : c.value()) {
            y = group(k.id(), k.title(), in, y);
            done.add(k.id());
        }
        for (ArticleSummary s : found) if (!done.contains(s.category())) { y = group(s.category(), ui.say.or("help.cat." + s.category(), s.category()), in, y); done.add(s.category()); }
        if (!l.has()) { if (l.failed()) y += ui.para(net.nestworld.inspector.gui.Why.of(ui.say, l.state(), l.error()).line(), in.x(), y + 4, in.w(), Theme.FAINT) + 4; }
        else if (found.isEmpty() && y == in.y()) y += ui.para(t("help.none"), in.x() + 4, y + 4, in.w() - 8, Theme.FAINT) + 4;
        ui.endScroll(y);
    }

    private int group(String id, String name, Rect in, int y) {
        boolean first = true;
        for (ArticleSummary s : found) {
            if (!s.category().equals(id)) continue;
            if (first) y = section(name, in, y);
            first = false;
            y = row(s.id(), s.title(), in, y);
        }
        return y;
    }

    private int section(String name, Rect in, int y) {
        if (y > in.y()) y += 6;
        ui.line(name, new Rect(in.x() + 4, y, in.w() - 8, 10), Theme.FAINT);
        return y + 12;
    }

    private int row(String id, String name, Rect in, int y) {
        List<String> l = ui.wrap(name, in.w() - 14);
        Rect b = new Rect(in.x(), y, in.w(), l.size() * Ui.LINE + 5);
        String now = article != null ? article : narrow ? "" : found.isEmpty() ? SELF : found.get(0).id();
        if (id.equals(now)) { ui.fill(b, Theme.RED_DEEP); ui.fill(b.x(), b.y(), 2, b.h(), Theme.RED); }
        else if (ui.hot(b)) ui.fill(b, Theme.RAISED);
        for (int i = 0; i < l.size(); i++) ui.text(l.get(i), b.x() + 8, y + 3 + i * Ui.LINE, Theme.INK);
        if (ui.area("help:" + id, b)) { trail.clear(); article = id; page.to(0); }
        return b.bottom();
    }

    // ------------------------------------------------------------------ an article

    private void article(Rect r, String id) {
        Live<Article> l = data().once(new Request.ArticleOf(id, ui.say.locale()));
        if (empty(r, l)) return;
        Article a = l.value();
        Rect in = ui.beginScroll(r, page);
        int x = in.x(), y = in.y(), w = Math.min(in.w(), COLUMN);
        for (String s : ui.wrap(a.title(), w * 9 / 10)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        y += 3;
        if (!a.summary().isEmpty()) y += ui.para(a.summary(), x, y, w, Theme.MUTED) + 6;
        for (Article.Block b : a.blocks()) y = block(b, x, y + 4, w) + 4;
        List<String> more = new ArrayList<>(a.related());
        for (Article.Block b : a.blocks()) if (b instanceof Article.Link k) more.remove(k.articleId());         // already named in the text
        boolean first = true;
        for (String o : more) for (ArticleSummary s : all()) {
            if (!s.id().equals(o)) continue;
            if (first) y = heading(t("help.more"), x, y + 8, w);
            first = false;
            if (ui.link(x, y, s.title(), w)) read(o);
            y += 14;
        }
        ui.endScroll(y + 8);
    }

    private List<ArticleSummary> all() {
        Live<List<ArticleSummary>> l = data().once(new Request.ArticleSearch("", ui.say.locale()));
        return l.has() ? l.value() : List.of();
    }

    private int block(Article.Block b, int x, int y, int w) {
        if (b instanceof Article.Text k) return y + prose.draw(ui, k.markdown(), x, y, w, Theme.INK);
        if (b instanceof Article.Image k) return image(k.ref(), k.caption(), x, y, w);
        if (b instanceof Article.Metric k) return metric(k, x, y, w);
        if (b instanceof Article.Steps k) return steps(k.steps(), x, y, w);
        if (b instanceof Article.Link k) return link(k, x, y, w);
        if (b instanceof Article.ActionRef k) return action(k, x, y, w);
        if (b instanceof Article.Command k) return command(k, x, y, w);
        if (b instanceof Article.Table k) return table(k.columns(), k.rows(), k.caption(), x, y, w);
        if (b instanceof Article.Comparison k) return comparison(k, x, y, w);
        if (b instanceof Article.Telemetry k) return samples(k, x, y, w);
        return y;                                                                                                // a kind this version does not know
    }

    private int image(ImageRef ref, String caption, int x, int y, int w) {
        y = picture(ref, x, y, w);
        if (caption != null && !caption.isEmpty()) y += ui.para(caption, x, y + 3, w, Theme.FAINT) + 3;
        return y;
    }

    private int picture(ImageRef ref, int x, int y, int w) {
        if (ref == null || ref.width() <= 0 || ref.height() <= 0) return y;
        int iw = Math.min(ref.width(), w), ih = Math.max(1, ref.height() * iw / ref.width());
        String key = pictures.get(ref.id() + ref.sha256());
        if (key == null) {
            Live<byte[]> l = data().once(new Request.Image(ref));
            if (l.has()) {
                key = hub.host.image(ref.id(), l.value());
                if (key != null) pictures.put(ref.id() + ref.sha256(), key);
            }
            if (key == null) {
                Rect box = new Rect(x, y, iw, l.failed() ? 20 : ih);
                ui.panel(box, Theme.WELL, Theme.EDGE);
                ui.line(l.failed() ? t("help.image.none") : t("why.loading"), box, Theme.FAINT, 1, false);
                return box.bottom();
            }
        }
        if (ui.visible(y, ih)) ui.canvas().image(key, x, y, iw, ih);
        return y + ih;
    }

    /** The value is asked for now: an explanation with the reader's own number beside it says more. */
    private int metric(Article.Metric k, int x, int y, int w) {
        MetricInfo info = null;
        Measure v = null;
        Health h = Health.UNKNOWN;
        boolean tps = k.metricId().endsWith(".tps"), mspt = k.metricId().endsWith(".mspt");
        if (session().ready() && session().who() != null) {
            if (tps || mspt) {
                if (session().staff()) { var o = session().overview(); if (o.has()) v = tps ? o.value().tps() : o.value().msptMean(); }
                else { var o = session().publicStatus(); if (o.has()) v = tps ? o.value().tps() : o.value().mspt(); }
                if (v != null && v.isKnown()) h = tps ? v.value() < 15 ? Health.CRITICAL : v.value() < 19 ? Health.WARNING : Health.NORMAL
                        : v.value() > Hub.BUDGET ? Health.CRITICAL : v.value() > 40 ? Health.WARNING : Health.NORMAL;
            } else {
                Live<List<MetricInfo>> l = data().poll(new Request.Metrics(), 5000);
                if (l.has()) for (MetricInfo m : l.value()) if (m.id().equals(k.metricId())) { info = m; v = m.value(); h = m.state(); }
            }
        }
        String name = ui.say.or("metric." + k.metricId(), info != null && info.name() != null ? info.name() : k.metricId());
        int top = y, in = w - 16, rows = 0;
        List<String> norm = k.normalRange() == null || k.normalRange().isEmpty() ? List.of() : ui.wrap(t("help.norm", k.normalRange()), in);
        List<String> why = k.explanation() == null ? List.of() : ui.wrap(k.explanation(), in);
        rows = norm.size() + why.size();
        Rect box = new Rect(x, top, w, 20 + rows * Ui.LINE + 4);
        ui.panel(box, Theme.WELL, Theme.EDGE);
        String now = v == null || !v.isKnown() ? null : tps ? num.tps(v) + " TPS" : num.measure(v);
        if (now != null) {
            int nw = ui.width(now, true);
            ui.line(now, new Rect(box.right() - 8 - nw, y + 6, nw + 1, 10), Theme.INK, 0, true);
            if (h != Health.UNKNOWN) ui.icon(Icon.of(h), box.right() - 18 - nw, y + 7, Theme.of(h));
            String s = t("help.now");
            ui.text(s, box.right() - 24 - nw - ui.width(s), y + 6, Theme.FAINT);
        }
        ui.line(name, new Rect(x + 8, y + 6, w / 2, 10), Theme.INK);
        y += 19;
        for (String s : norm) { ui.text(s, x + 8, y, Theme.MUTED); y += Ui.LINE; }
        for (String s : why) { ui.text(s, x + 8, y, Theme.MUTED); y += Ui.LINE; }
        return box.bottom();
    }

    private int steps(List<String> steps, int x, int y, int w) {
        int i = 1, left = ui.width(steps.size() + ".") + 5;
        for (String s : steps) {
            ui.text(i++ + ".", x, y, Theme.FAINT);
            y += prose.draw(ui, s, x + left, y, w - left, Theme.INK) + 3;
        }
        return y - 3;
    }

    private int link(Article.Link k, int x, int y, int w) {
        boolean there = false;
        for (ArticleSummary s : all()) there |= s.id().equals(k.articleId());
        if (!there) return y - 8;                                                                               // not for this reader
        ui.icon(Icon.BOOK, x, y, Theme.FAINT);
        if (ui.link(x + 13, y, k.title() == null || k.title().isEmpty() ? k.articleId() : k.title(), w - 13)) read(k.articleId());
        return y + 12;
    }

    /** Actions are started where their object is chosen, so the button leads there. */
    private int action(Article.ActionRef k, int x, int y, int w) {
        Tab tab;
        String target = null;
        if (k.actionId().startsWith("core.pin.")) { tab = Tab.MACHINES; target = "pins"; }
        else if (k.actionId().startsWith("core.quarantine.")) { tab = Tab.MACHINES; target = "quarantine"; }
        else if (k.actionId().startsWith("core.region.")) tab = Tab.REGIONS;
        else if (k.actionId().equals("core.incident.record")) { tab = Tab.DIAGNOSTICS; target = "incidents"; }
        else if (k.actionId().startsWith("core.diagnostics.")) tab = Tab.DIAGNOSTICS;
        else return y - 8;
        if (action(k.actionId()) == null || !hub.allowed(tab)) return y - 8;
        String s = ui.fit(k.label() == null || k.label().isEmpty() ? k.actionId() : k.label(), w - 20);
        if (ui.button(new Rect(x, y, ui.buttonWidth(s), Ui.BUTTON), s)) hub.open(tab, target);
        return y + Ui.BUTTON;
    }

    private int command(Article.Command k, int x, int y, int w) {
        String line = k.syntax().startsWith("/") ? k.syntax() : "/" + k.syntax();
        CommandTree tree = data().stream(new Request.Tree()).value();
        CommandCatalog.Parse p = tree == null ? null : CommandCatalog.parse(tree, line);
        boolean mine = p != null && (p.complete() || line.contains("<") && p.errorAt() > line.indexOf(' '));     // a pattern such as "/pin <type>" is opened for filling in
        ui.icon(Icon.PROMPT, x, y, Theme.FAINT);
        if (!mine) ui.text(ui.fit(line, w - 13), x + 13, y, Theme.INK);
        else if (ui.link(x + 13, y, line, w - 13)) hub.open(Tab.COMMANDS, line.contains("<") ? line.substring(0, line.indexOf('<')) : line);
        y += 12;
        if (k.explanation() != null && !k.explanation().isEmpty()) y += ui.para(k.explanation(), x + 13, y, w - 13, Theme.MUTED);
        return y;
    }

    /** Columns take what their words need; when that is too much, the widest give way first. */
    private int table(List<String> columns, List<List<String>> rows, String caption, int x, int y, int w) {
        int n = columns.size();
        for (List<String> r : rows) n = Math.max(n, r.size());
        if (n == 0) return y;
        int[] want = new int[n];
        for (int i = 0; i < n; i++) {
            if (i < columns.size()) want[i] = ui.width(columns.get(i));
            for (List<String> r : rows) if (i < r.size()) want[i] = Math.max(want[i], ui.width(r.get(i)));
        }
        int room = w - 10 * (n - 1), cap = widest(want, room);
        int[] at = new int[n], cw = new int[n];
        for (int i = 0, k = x; i < n; i++) { cw[i] = Math.min(want[i], cap); at[i] = k; k += cw[i] + 10; }
        if (caption != null && !caption.isEmpty()) y = heading(caption, x, y, w);
        int tall = Ui.LINE;
        for (int i = 0; i < columns.size(); i++) tall = Math.max(tall, ui.para(columns.get(i), at[i], y, cw[i], Theme.FAINT));
        y += tall + 1;
        ui.fill(x, y, Math.min(w, at[n - 1] + cw[n - 1] - x), 1, Theme.EDGE);
        y += 4;
        for (List<String> r : rows) {
            tall = Ui.LINE;
            for (int i = 0; i < r.size(); i++) tall = Math.max(tall, ui.para(r.get(i), at[i], y, cw[i], i == 0 ? Theme.INK : Theme.MUTED));
            y += tall + 3;
        }
        return y - 3;
    }

    /** The limit under which the columns fit into the room. */
    static int widest(int[] want, int room) {
        int lo = 20, hi = 20;
        for (int k : want) hi = Math.max(hi, k);
        while (lo < hi) {
            int m = (lo + hi + 1) / 2, sum = 0;
            for (int k : want) sum += Math.min(k, m);
            if (sum <= room) lo = m; else hi = m - 1;
        }
        return lo;
    }

    private int comparison(Article.Comparison k, int x, int y, int w) {
        if (k.title() != null && !k.title().isEmpty()) y = heading(k.title(), x, y, w);
        boolean beside = w >= 300;
        int half = beside ? (w - 14) / 2 : w;
        int a = half(Health.NORMAL, t("help.good"), k.normalText(), k.normalImage(), x, y, half);
        int b = half(Health.CRITICAL, t("help.bad"), k.problemText(), k.problemImage(), beside ? x + half + 14 : x, beside ? y : a + 8, half);
        return Math.max(a, b);
    }

    private int half(Health h, String name, String text, ImageRef image, int x, int y, int w) {
        ui.icon(Icon.of(h), x, y + 1, Theme.of(h));
        ui.text(name, x + 11, y, Theme.INK);
        y += 13;
        if (image != null) y = picture(image, x, y, w) + 4;
        return text == null ? y : y + ui.para(text, x, y, w, Theme.MUTED);
    }

    /** The author's example, not a measurement: the caption under it says so. */
    private int samples(Article.Telemetry k, int x, int y, int w) {
        List<double[]> v = k.samples();
        if (v.size() < 2) return y;
        double t0 = v.get(0)[0], t1 = v.get(v.size() - 1)[0], top = 0;
        for (double[] d : v) top = Math.max(top, d[1]);
        boolean budget = k.metricId() != null && k.metricId().endsWith("mspt");
        if (budget) top = Math.max(top, Hub.BUDGET * 1.2);
        if (top <= 0 || t1 <= t0) return y;
        String most = num.auto(top) + (k.unit() == null || k.unit().isEmpty() ? "" : " " + k.unit());
        int left = ui.width(most) + 6;
        Rect p = new Rect(x + left, y + 2, w - left, 64);
        ui.fill(p, Theme.WELL);
        ui.line(most, new Rect(x, p.y() - 1, left - 5, 10), Theme.FAINT, 2, false);
        ui.line("0", new Rect(x, p.bottom() - 9, left - 5, 10), Theme.FAINT, 2, false);
        int i = 0;
        for (int px = 0; px < p.w(); px++) {
            double at = t0 + (t1 - t0) * px / (p.w() - 1);
            while (i < v.size() - 2 && v.get(i + 1)[0] < at) i++;
            double[] a = v.get(i), b = v.get(i + 1);
            double d = b[0] <= a[0] ? b[1] : a[1] + (b[1] - a[1]) * Math.max(0, Math.min(1, (at - a[0]) / (b[0] - a[0])));
            int h = Math.max(1, (int) Math.round((p.h() - 2) * d / top));
            ui.fill(p.x() + px, p.bottom() - h, 1, 1, budget && d > Hub.BUDGET ? Theme.RED_TEXT : Theme.DATA);
            ui.fill(p.x() + px, p.bottom() - h + 1, 1, h - 1, Theme.alpha(budget && d > Hub.BUDGET ? Theme.RED_TEXT : Theme.DATA, 34));
        }
        if (budget) {
            int line = p.bottom() - (int) Math.round((p.h() - 2) * Hub.BUDGET / top);
            for (int px = p.x(); px < p.right(); px += 4) ui.fill(px, line, 2, 1, Theme.OFF);
            ui.text(num.mark(Hub.BUDGET, "ms", true), p.x() + 3, line - 9, Theme.FAINT);
        }
        ui.text(num.span(Math.round(t0)), p.x(), p.bottom() + 3, Theme.FAINT);
        ui.line(num.span(Math.round(t1)), new Rect(p.right() - 60, p.bottom() + 3, 60, 10), Theme.FAINT, 2, false);
        y = p.bottom() + 15;
        return k.caption().isEmpty() ? y : y + ui.para(k.caption(), x, y, w, Theme.FAINT);
    }

    // ------------------------------------------------------------------ how to read this panel

    private void self(Rect r) {
        Rect in = ui.beginScroll(r, page);
        int x = in.x(), y = in.y(), w = Math.min(in.w(), COLUMN);
        ui.bold(t("panel.title"), x, y, Theme.INK);
        y += 15;
        y += prose.draw(ui, t("panel.pulse"), x, y, w, Theme.INK) + 5;
        y = strip(x, y, w) + 10;
        y = heading(t("panel.marks"), x, y, w);
        for (Health h : new Health[] {Health.NORMAL, Health.WARNING, Health.CRITICAL, Health.UNKNOWN}) {
            ui.icon(Icon.of(h), x, y + 1, Theme.of(h));
            y += ui.para(t("panel.mark." + h.name()), x + 13, y, w - 13, Theme.INK) + 3;
        }
        ui.text("—", x, y, Theme.INK);
        y += ui.para(t("panel.mark.none"), x + 13, y, w - 13, Theme.INK) + 10;
        y = heading(t("panel.places"), x, y, w);
        for (Tab k : Tab.values()) {
            if (!hub.allowed(k) || k == Tab.HELP) continue;
            ui.icon(k.icon, x, y, Theme.FAINT);
            if (ui.link(x + 15, y, t(k.key()), 110)) hub.open(k);
            y += ui.para(t("panel." + k.key()), x + 120, y, w - 120, Theme.MUTED) + 4;
        }
        y = heading(t("panel.keys"), x, y + 6, w);
        String[][] keys = {{hub.host.key("open"), "open"}, {hub.host.key("overlay"), "overlay"}, {"1 … 0", "pages"}, {"F5", "refresh"}, {"Esc", "back"}, {"↑ ↓", "rows"}, {"Tab", "next"}};
        for (String[] k : keys) {
            if (k[0].isEmpty()) continue;
            ui.text(k[0], x, y, Theme.INK);
            y += ui.para(t("panel.key." + k[1]), x + 60, y, w - 60, Theme.MUTED) + 3;
        }
        if (!session().isDemo()) {
            y = heading(t("panel.try"), x, y + 6, w);
            y += ui.para(t("demo.open.more"), x, y, w, Theme.MUTED) + 6;
            String s = t("demo.open");
            if (ui.button(new Rect(x, y, ui.buttonWidth(s), Ui.BUTTON), s)) hub.openDemo();
            y += Ui.BUTTON;
        }
        ui.endScroll(y + 8);
    }

    /** A little pulse to look at while reading what it means. */
    private int strip(int x, int y, int w) {
        int[] v = {17, 18, 17, 19, 18, 22, 18, 17, 18, 44, 47, 18, 17, 19, 62, 71, 66, 58, 20, 18, 17, 18, 17, 18};
        int most = 75, h = 24, step = 6;
        Rect p = new Rect(x, y, v.length * step + 3, h + 2);
        ui.fill(p, Theme.WELL);
        for (int i = 0; i < v.length; i++) {
            int k = h * v[i] / most;
            ui.fill(x + 2 + i * step, p.bottom() - 1 - k, step - 1, k, v[i] > Hub.BUDGET ? Theme.RED : v[i] > 40 ? Theme.AMBER : Theme.MUTED);
        }
        int line = p.bottom() - 1 - (int) (h * Hub.BUDGET / most);
        for (int i = p.x(); i < p.right(); i += 4) ui.fill(i, line, 2, 1, Theme.OFF);
        ui.line(num.mark(Hub.BUDGET, "ms", true), new Rect(p.right() + 5, line - 5, w - p.w() - 5, 10), Theme.FAINT);
        return p.bottom();
    }
}
