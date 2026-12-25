package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Page;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.Why;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Said;
import net.nestworld.inspector.gui.logic.Plain;
import net.nestworld.inspector.gui.logic.Series;
import net.nestworld.inspector.gui.ui.Chart;
import net.nestworld.inspector.gui.ui.Field;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Table;
import net.nestworld.inspector.gui.ui.Table.Cell;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.Article;
import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.IncidentList;
import net.nestworld.inspector.sdk.model.IncidentPart;
import net.nestworld.inspector.sdk.model.Issue;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.model.RegionId;
import net.nestworld.inspector.sdk.model.StateExplanation;
import net.nestworld.inspector.sdk.spi.Request;

/** What the server's own checks found, on what grounds, and the records it kept of bad moments. */
public final class DiagnosticsPage extends Page {
    private enum Part { CHECKS, INCIDENTS }

    /** One rule with its verdict; {@code issue} is there when it found something. */
    private record Check(String id, String title, String component, Health level, String verdict, Issue.Confidence confidence, List<String> evidence, Issue issue) {
        boolean found() { return verdict.equals("MATCH"); }
        int order() { return found() ? level == Health.CRITICAL ? 0 : level == Health.WARNING ? 1 : 2 : verdict.equals("NO_DATA") ? 3 : 4; }
    }

    private static final int WINDOW = 60;
    private Part part = Part.CHECKS;
    private String checkId, incidentId, piece = "summary";
    private final Field note = new Field(120);
    private final Scroll detail = new Scroll();

    public DiagnosticsPage(Hub hub) { super(hub); }

    @Override
    public void reset() {
        checkId = incidentId = null;
        checks.select(null);
        incidents.select(null);
    }

    /** @param target the id of a finding, or "incidents" */
    @Override
    public void show(Object target) {
        if (!(target instanceof String s)) return;
        if (s.equals("incidents")) { part = Part.INCIDENTS; return; }
        part = Part.CHECKS;
        checkId = s;
        checks.select(s);
        detail.to(0);
    }

    @Override
    public boolean back() {
        if (part == Part.CHECKS && checkId != null) { checkId = null; return true; }
        if (part == Part.INCIDENTS && incidentId != null) { incidentId = null; return true; }
        return false;
    }

    @Override
    public void draw(Rect r) {
        Flow f = Hub.controls(title(r, t("tab.diagnostics")));
        part = Part.values()[ui.tabs(f, List.of(t("diag.part.checks"), t("diag.part.incidents")), part.ordinal())];
        Rect body = r.dropTop(f.bottom() - r.y() + 7);
        if (part == Part.CHECKS) checks(body); else incidents(body);
    }

    // ------------------------------------------------------------------ checks

    private final Table<Check> checks = new Table<Check>().by(Check::id)
            .text("diag.col.check", 120, 3, null, k -> Cell.of(k.title(), k.found() ? Theme.INK : Theme.MUTED)
                    .with(k.found() ? Icon.of(k.level()) : k.verdict().equals("NO_DATA") ? Icon.NONE : Icon.OK, k.found() ? Theme.of(k.level()) : k.verdict().equals("NO_DATA") ? Theme.FAINT : Theme.MINT))
            .textFrom(430, "diag.col.where", 80, 1, null, k -> Cell.quiet(k.found() ? Names.component(ui.say, k.component()) : ""))
            .number("diag.col.since", 74, null, k -> k.found() ? Cell.of(k.issue() == null || k.issue().sinceMillis() <= 0 ? "" : since(k.issue()))
                    : Cell.quiet(t("diag.verdict." + k.verdict())));

    private String since(Issue i) { return num.span(Math.max(0, (session().sourceNow() - i.sinceMillis()) / 1000)); }

    private List<Check> rows(List<Issue> issues, StateExplanation e) {
        List<Check> l = new ArrayList<>();
        Set<String> known = new HashSet<>();
        if (issues != null) for (Issue i : issues) {
            if (!known.add(i.id())) continue;
            known.add(Names.rule(i.id()));
            l.add(new Check(i.id(), Names.issue(ui.say, i), i.component(), i.level(), "MATCH", i.confidence(), i.evidence(), i));
        }
        if (e != null) for (StateExplanation.Verdict v : e.verdicts()) {
            if (known.contains(v.ruleId())) continue;
            Issue i = null;
            for (Issue x : e.active()) if (x.id().equals(v.ruleId())) i = x;
            l.add(new Check(v.ruleId(), Names.rule(ui.say, v.ruleId(), v.title()), v.component(), v.level(), v.verdict(), v.confidence(), v.evidence(), i));
        }
        l.sort(Comparator.comparingInt(Check::order).thenComparing(Check::title));
        return l;
    }

    private void checks(Rect r) {
        Live<List<Issue>> li = data().stream(new Request.ActiveIssues());
        Live<StateExplanation> le = data().poll(new Request.ExplainState(WINDOW), 5000);
        if (!li.has() && !le.has()) { why(r, li); return; }
        List<Check> rows = rows(li.value(), le.value());
        int bad = 0, none = 0, fine = 0;
        Health worst = Health.NORMAL;
        for (Check k : rows) {
            if (!k.found()) { if (k.verdict().equals("NO_DATA")) none++; else fine++; continue; }
            if (k.level() == Health.NORMAL) continue;
            bad++;
            worst = worst == Health.NORMAL ? k.level() : worst.worst(k.level());                    // unknown is worse than fine
        }
        Two t = two(r, checkId != null, 330);
        Check chosen = checks.shown(rows);
        if (t.list() != null) {
            Rect list = t.list();
            ui.mark(worst, list.x(), list.y() + 1);
            int w = ui.bold(bad == 0 ? t(le.has() ? "diag.calm" : "diag.calm.alerts") : n("diag.found", bad), list.x() + 13, list.y(), Theme.INK);
            String rest = le.has() ? t("diag.rest", num.whole(fine), num.whole(none), num.span(le.value().windowSeconds() > 0 ? le.value().windowSeconds() : WINDOW))
                    : le.waiting() ? "" : t("diag.old", Why.of(ui.say, le.state(), le.error()).title());
            boolean beside = w + ui.width(rest) + 30 <= list.w();
            if (beside) ui.text(rest, list.x() + 13 + w + 10, list.y(), Theme.FAINT);
            int y = 12 + (beside || rest.isEmpty() ? 0 : ui.para(rest, list.x() + 13, list.y() + 12, list.w() - 13, Theme.FAINT) + 2) + 4;
            list = list.dropTop(y);
            if (rows.isEmpty()) nothing(list, t("diag.none"));
            else {
                Check hit = checks.draw(ui, list, "checks", rows);
                if (hit != null) { checkId = hit.id(); chosen = hit; detail.to(0); }
            }
            stale(t.list().top(12), li);
        }
        if (t.detail() != null) {
            Rect d = backTo(t, this::back);
            if (chosen != null) check(d, chosen);
        }
    }

    private void check(Rect r, Check k) {
        Rect in = ui.beginScroll(r, detail);
        int x = in.x(), y = in.y(), w = in.w();
        Issue i = k.issue();
        for (String s : ui.wrap(k.title(), w)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        y += 2;
        Health h = k.found() ? k.level() : k.verdict().equals("NO_DATA") ? Health.UNKNOWN : Health.NORMAL;
        ui.mark(h, x, y + 1);
        String state = k.found() ? t("health." + k.level().name()) : t("diag.verdict." + k.verdict());
        if (i != null && i.sinceMillis() > 0) state = t("diag.lasts", state, since(i));
        ui.line(state, new Rect(x + 13, y - 1, w - 13, 10), Theme.of(h));
        y += 15;
        String what = "rule." + Names.rule(k.id()) + ".what";
        if (ui.say.has(what)) y += ui.para(t(what), x, y, w, Theme.MUTED) + 6;
        if (!k.component().isEmpty()) y = pair(t("diag.where"), Names.component(ui.say, k.component()), x, y, w);
        if (i != null) {
            List<Map.Entry<String, Measure>> m = new ArrayList<>(i.measurements().entrySet());
            m.sort(Map.Entry.comparingByKey());
            for (Map.Entry<String, Measure> e : m) y = pair(ui.say.or("measure." + e.getKey(), e.getKey()), num.measure(e.getValue()), x, y, w);
            if (!i.expected().isEmpty() && !i.expected().equals("—")) y = pair(t("diag.norm"), Said.known(ui.say, i.expected()), x, y, w);
        }
        if (!k.evidence().isEmpty()) {
            y = heading(t("diag.evidence"), x, y + 7, w);
            y = sentences(k.evidence().stream().map(s -> Said.known(ui.say, s)).toList(), x, y, w);
        }
        if (k.found()) y += ui.para(t("diag.confidence." + k.confidence().name()), x, y + 2, w, Theme.FAINT) + 4;
        if (i != null) {
            List<String> causes = Names.said(ui.say, i.id(), "cause", i.causes()), advice = Names.said(ui.say, i.id(), "advice", i.advice());
            if (!causes.isEmpty()) { y = heading(t("diag.causes"), x, y + 7, w); y = sentences(causes, x, y, w); }
            if (!advice.isEmpty()) { y = heading(t("diag.advice"), x, y + 7, w); y = sentences(advice, x, y, w); }
        }
        y = ways(k, x, y + 6, w);
        if (i != null && !i.articles().isEmpty()) {
            y = heading(t("diag.read"), x, y + 7, w);
            for (String id : i.articles()) {
                Live<Article> a = data().once(new Request.ArticleOf(id, ui.say.locale()));
                if (a.has()) { if (ui.link(x, y, a.value().title(), w)) hub.open(Tab.HELP, id); }
                else ui.line(id, new Rect(x, y - 1, w, 10), Theme.FAINT);
                y += 13;
            }
        }
        ui.endScroll(y + 4);
    }

    private int sentences(List<String> l, int x, int y, int w) {
        for (String s : l) {
            ui.fill(x + 1, y + 3, 2, 2, Theme.FAINT);
            y += ui.para(s, x + 8, y, w - 8, Theme.INK) + 2;
        }
        return y;
    }

    // ------------------------------------------------------------------ where a finding leads

    private record Way(String words, Tab tab, Object target) {}

    private int ways(Check k, int x, int y, int w) {
        if (!k.found()) return y;
        List<Way> l = new ArrayList<>();
        RegionId region = region(k.component());
        String rule = Names.rule(k.id());
        if (region != null) l.add(new Way("diag.go.region", Tab.REGIONS, region));
        switch (rule) {
            case "diag.main.overload", "alert.lowTps", "demo.lowTps" -> { l.add(new Way("diag.go.cost", Tab.MACHINES, "cost")); l.add(new Way("diag.go.threads", Tab.TASKS, "threads")); }
            case "diag.main.waits", "diag.main.stall", "diag.backpressure", "diag.queue.backlog" -> l.add(new Way("diag.go.threads", Tab.TASKS, "threads"));
            case "diag.maindeps.sequential", "diag.maindeps.returns", "demo.maindeps" -> l.add(new Way("diag.go.maindeps", Tab.TASKS, "maindeps"));
            case "diag.jvm.gc", "demo.memory", "alert.heapGrowth", "alert.heapTrend", "alert.fullGc", "alert.containerPressure" ->
                    l.add(new Way("diag.go.memory", Tab.HISTORY, "heapUsedMb,heapAfterGcMb,gcPauseMs"));
            case "diag.mods.failures", "demo.quarantine" -> l.add(new Way("diag.go.quarantine", Tab.MACHINES, "quarantine"));
            case "diag.sleep.redundant" -> l.add(new Way("diag.go.sleep", Tab.MACHINES, "sleep"));
            case "diag.generation" -> l.add(new Way("diag.go.chunks", Tab.HISTORY, "mspt,chunks"));
            case "alert.dimSlow" -> l.add(new Way("diag.go.regions", Tab.REGIONS, Names.issueDimension(k.id())));
            case "alert.autoPin" -> l.add(new Way("diag.go.pins", Tab.MACHINES, "pins"));
            default -> { }
        }
        if (k.issue() != null) for (String a : k.issue().actions())
            if (a.startsWith("core.pin.")) l.add(new Way("diag.go.pins", Tab.MACHINES, "pins"));
        Flow f = new Flow(x, y, x + w, Ui.BUTTON);
        Set<String> done = new HashSet<>();
        for (Way g : l) {
            if (!hub.allowed(g.tab()) || !done.add(g.words())) continue;
            String s = t(g.words());
            if (ui.button(f.take(ui.buttonWidth(s)), s)) hub.open(g.tab(), g.target());
        }
        if (k.issue() != null && k.issue().actions().contains("core.region.split") && region != null) {
            String s = t("reg.split");
            Rect b = f.take(ui.buttonWidth(s));
            if (ui.button(b, s, Ui.Look.PLAIN, offered(b, action("core.region.split"))))
                hub.act(t("reg.split.title", num.whole(region.id()), Names.dim(region.dimension())), t("reg.split"), "core.region.split",
                        Map.of("dimension", region.dimension(), "id", String.valueOf(region.id())), null);
            done.add("split");
        }
        return done.isEmpty() ? y - 6 : f.bottom() + 2;
    }

    private static RegionId region(String component) {
        if (component == null || !component.startsWith("region:")) return null;
        int h = component.lastIndexOf('#');
        try {
            return h < 0 ? null : new RegionId(component.substring(7, h), Integer.parseInt(component.substring(h + 1)));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ incidents

    private static final List<String> PIECES = List.of("summary", "triggers", "before", "after", "rounds", "machines", "gcSaveGeneration", "diagnostics", "raw");

    private final Table<IncidentList.Summary> incidents = new Table<IncidentList.Summary>().by(IncidentList.Summary::id)
            .text("inc.col.what", 110, 3, null, i -> Cell.of(kind(i.kind())).with(i.open() ? Icon.WARN : i.complete() ? Icon.NONE : Icon.BAD, i.open() ? Theme.AMBER : i.complete() ? Theme.FAINT : Theme.RED_TEXT))
            .text("inc.col.when", 76, 1, null, i -> Cell.quiet(num.when(i.openedMillis(), session().sourceNow())))
            .number("inc.col.lasted", 62, null, i -> Cell.quiet(lasted(i)));

    private String kind(String k) { return ui.say.or("inc.kind." + k, k); }

    private String lasted(IncidentList.Summary i) {
        if (i.open()) return num.span(Math.max(0, (session().sourceNow() - i.openedMillis()) / 1000));
        return i.closedMillis() <= 0 ? net.nestworld.inspector.gui.ui.Num.NONE : num.span(Math.max(0, (i.closedMillis() - i.openedMillis()) / 1000));
    }

    private void incidents(Rect r) {
        Live<IncidentList> l = data().poll(new Request.Incidents(), 5000);
        if (empty(r, l)) return;
        List<IncidentList.Summary> rows = new ArrayList<>(l.value().incidents());
        rows.sort(Comparator.comparingLong(IncidentList.Summary::openedMillis).reversed());
        Two t = two(r, incidentId != null, 380);
        IncidentList.Summary chosen = incidents.shown(rows);
        if (t.list() != null) {
            Rect list = t.list();
            Flow f = new Flow(list.x(), list.y(), list.right(), Ui.BUTTON);
            String s = t("inc.record");
            int bw = ui.buttonWidth(s);
            ui.field(f.take(Math.max(80, Math.min(200, list.w() - bw - 6))), "inc.note", note, t("inc.note"));
            Rect b = f.take(bw);
            if (ui.button(b, s, Ui.Look.PLAIN, offered(b, action("core.incident.record")))) {
                String words = note.text().trim();
                hub.act(t("inc.record.title"), s, "core.incident.record", words.isEmpty() ? Map.of() : Map.of("note", words), () -> note.set(""));
            }
            list = list.dropTop(f.bottom() - list.y() + 6);
            String how = recorder(l.value().status());
            int h = how.isEmpty() ? 0 : ui.paraHeight(how, list.w()) + 4;
            if (h > 0) ui.para(how, list.x(), list.bottom() - h + 4, list.w(), Theme.FAINT);
            list = list.dropFoot(h);
            if (rows.isEmpty()) nothing(list, t("inc.none"));
            else {
                IncidentList.Summary hit = incidents.draw(ui, list, "incidents", rows);
                if (hit != null) { incidentId = hit.id(); chosen = hit; detail.to(0); }
            }
            stale(t.list().top(12), l);
        }
        if (t.detail() != null) {
            Rect d = backTo(t, this::back);
            if (chosen != null) incident(d, chosen);
        }
    }

    /** What the recorder does by itself, as far as the server tells. */
    private String recorder(Map<String, Object> s) {
        if (!(s.get("auto") instanceof Number a)) return "";
        if (a.intValue() == 0) return t("inc.auto.off");
        return s.get("beforeS") instanceof Number b && s.get("afterS") instanceof Number c
                ? t("inc.auto.on", num.span(b.longValue()), num.span(c.longValue())) : t("inc.auto.plain");
    }

    private void incident(Rect r, IncidentList.Summary i) {
        Rect in = ui.beginScroll(r, detail);
        int x = in.x(), y = in.y(), w = in.w();
        for (String s : ui.wrap(kind(i.kind()), w)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        y += 2;
        if (!i.headline().isEmpty()) y += ui.para(said(i.headline()), x, y, w, Theme.MUTED) + 4;
        y = pair(t("inc.when"), num.when(i.openedMillis(), session().sourceNow()), x, y, w);
        y = pair(t("inc.lasted"), lasted(i), x, y, w);
        y = pair(t("object.state"), t(i.open() ? "inc.state.open" : i.complete() ? "inc.state.closed" : "inc.state.cut"), i.open() ? Theme.AMBER : i.complete() ? Theme.INK : Theme.RED_TEXT, x, y, w);
        if (!i.complete() && !i.open() && !i.incompleteReason().isEmpty()) y += ui.para(said(i.incompleteReason()), x, y, w, Theme.FAINT) + 3;
        if (i.repeats() > 0) y = pair(t("inc.repeats"), num.whole(i.repeats()), x, y, w);
        if (i.suppressedBefore() > 0) y = pair(t("inc.suppressed"), num.whole(i.suppressedBefore()), x, y, w);
        List<String> pieces = new ArrayList<>(PIECES);
        if (!can(Permission.VIEW_ADMIN_LOGS)) pieces.remove("raw");
        if (!pieces.contains(piece)) piece = "summary";
        String p = ui.select(new Rect(x, y + 5, Math.min(w, 190), Ui.BUTTON), t("inc.piece"), pieces, piece, k -> t("inc.piece." + k));
        if (!p.equals(piece)) { piece = p; }
        y += 27;
        Request.IncidentPartOf q = new Request.IncidentPartOf(i.id(), piece);
        Live<IncidentPart> l = i.open() ? data().poll(q, 10_000) : data().once(q);
        if (!l.has()) {
            Rect box = new Rect(x, y, w, Math.max(60, r.bottom() - y - 4));
            why(box, l);
            y = box.bottom();
        } else y = part(i, l.value().data(), x, y, w);
        ui.endScroll(y + 4);
    }

    /** The words of the panel for what a record of any version is likely to hold; the rest stays as it is. */
    private Map<String, Object> worded(Map<?, ?> m) {
        Map<String, Object> out = new java.util.TreeMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            String key = String.valueOf(e.getKey());
            Object v = e.getValue();
            out.put(key, key.equals("kind") && v instanceof String s ? kind(s) : key.equals("parts") && v instanceof List<?> l
                    ? l.stream().map(p -> ui.say.or("inc.piece." + p, String.valueOf(p))).toList() : word(v));
        }
        return out;
    }

    private Object word(Object v) {
        if (v instanceof Boolean b) return t(b ? "yes" : "no");
        if (v instanceof String s) return s.equals("true") || s.equals("false") ? t(s.equals("true") ? "yes" : "no") : Said.known(ui.say, s);
        if (v instanceof List<?> l && !l.isEmpty() && !(l.get(0) instanceof Number)) return l.stream().map(this::word).toList();
        if (!(v instanceof Map<?, ?> m)) return v;
        if (!(m.get("kind") instanceof String k) || !(m.get("text") instanceof String s)) return worded(m);
        Object when = m.containsKey("timeMillis") ? m.get("timeMillis") : m.get("t");
        String at = when instanceof Number n && n.longValue() > 1_000_000_000_000L ? num.clock(n.longValue()) + "  " : "";
        String name = ui.say.or("event." + k, kind(k)), more = Said.known(ui.say, s);
        return at + name + (more.isEmpty() ? "" : ": " + more);
    }

    /** Curves first, then everything else the record holds, line by line. */
    private int part(IncidentList.Summary i, Map<String, Object> d, int x, int y, int w) {
        Map<String, Object> rest = new java.util.TreeMap<>(d);
        if (d.get("history") instanceof Map<?, ?> h && h.get("series") instanceof Map<?, ?> all && h.get("stepS") instanceof Number step) {
            Map<String, Object> left = new java.util.TreeMap<>();
            List<String> names = new ArrayList<>();
            for (Map.Entry<?, ?> e : all.entrySet()) {
                String name = String.valueOf(e.getKey());
                if (Plain.measured(e.getValue()) && names.size() < 4) names.add(name); else left.put(name, e.getValue());
            }
            long end = piece.equals("after") && i.closedMillis() > 0 ? i.closedMillis() : i.openedMillis();
            for (String s : Series.sorted(names)) {
                ui.text(ui.say.or("series." + s, s), x, y, Theme.MUTED);
                Chart c = new Chart(Series.unit(s), end, Math.max(1, step.longValue()) * 1000).line(ui.say.or("series." + s, s), Theme.DATA, Plain.numbers(all.get(s)));
                if (s.equals("mspt")) c.limit(Hub.BUDGET, t("budget.limit"), true);
                c.draw(ui, new Rect(x, y + 11, w, 74));
                y += 92;
            }
            if (!names.isEmpty()) { if (left.isEmpty()) rest.remove("history"); else rest.put("history", left); }
        }
        List<Plain.Row> rows = Plain.rows(worded(rest), 400);
        if (rows.isEmpty() && rest.size() == d.size()) return y + ui.para(t("inc.empty"), x, y, w, Theme.FAINT);
        for (Plain.Row k : rows) {
            int at = x + Math.min(6, k.depth()) * 8, room = w - (at - x);
            String name = ui.say.or("record." + k.key(), k.key());
            if (k.series() != null) {
                if (ui.visible(y, 12)) {
                    ui.line(name, new Rect(at, y - 1, room / 2, 10), Theme.FAINT);
                    HistoryPage.spark(ui, k.series(), new Rect(at + room / 2, y - 1, room / 2, 9));
                }
                y += 12;
            } else if (k.value().isEmpty()) {
                ui.line(name, new Rect(at, y - 1, room, 10), Theme.MUTED);
                y += 12;
            } else if (k.key().isEmpty()) {
                y += (ui.visible(y, 40) ? ui.para(k.value(), at, y, room, Theme.INK) : ui.paraHeight(k.value(), room)) + 2;
            } else if (ui.width(name) + ui.width(k.value()) + 10 <= room) {
                if (ui.visible(y, 12)) pair(name, k.value(), at, y - 1, room);
                y += 12;
            } else {
                ui.line(name, new Rect(at, y - 1, room, 10), Theme.FAINT);
                y += 11 + ui.para(k.value(), at + 8, y + 11, room - 8, Theme.INK) + 2;
            }
        }
        if (rows.size() >= 400) y += ui.para(t("inc.cut"), x, y, w, Theme.FAINT);
        return y;
    }
}
