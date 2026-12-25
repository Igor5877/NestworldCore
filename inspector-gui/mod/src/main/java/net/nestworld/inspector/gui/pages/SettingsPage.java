package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Page;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Said;
import net.nestworld.inspector.gui.logic.Values;
import net.nestworld.inspector.gui.ui.Field;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Table;
import net.nestworld.inspector.gui.ui.Table.Cell;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.model.SettingHistoryEntry;
import net.nestworld.inspector.sdk.model.SettingInfo;
import net.nestworld.inspector.sdk.model.SettingsSnapshot;
import net.nestworld.inspector.sdk.spi.Request;

/**
 * Settings of the core and of mods. New values are collected first and sent together after a look at all of them, so
 * that settings which depend on each other can be changed in one step.
 */
public final class SettingsPage extends Page {
    private enum Part { ALL, HISTORY }

    /** The server takes no more in one request. */
    private static final int BATCH = 16;
    private Part part = Part.ALL;
    private final Field search = new Field(80);
    private String section = "";
    private boolean changed, opened;
    private final Map<String, String> drafts = new LinkedHashMap<>(), bases = new HashMap<>();
    private final Map<String, Field> fields = new HashMap<>();
    private final Scroll detail = new Scroll();

    public SettingsPage(Hub hub) { super(hub); }

    @Override
    public void reset() {
        drafts.clear();
        bases.clear();
        fields.clear();
        opened = false;
        table.select(null);
        history.select(null);
    }

    /** @param target key of a setting, id of a section, or "history" */
    @Override
    public void show(Object target) {
        if (!(target instanceof String s)) return;
        part = s.equals("history") ? Part.HISTORY : Part.ALL;
        if (part == Part.HISTORY) return;
        search.set("");
        changed = false;
        section = "";
        wanted = s;
    }

    private String wanted;

    @Override
    public boolean back() {
        if (part == Part.ALL && opened) { opened = false; return true; }
        if (part == Part.ALL && !search.isEmpty()) { search.set(""); return true; }
        return false;
    }

    // ------------------------------------------------------------------ the page

    @Override
    public void draw(Rect r) {
        Flow f = Hub.controls(title(r, t("tab.settings")));
        part = Part.values()[ui.tabs(f, List.of(t("set.part.all"), t("set.part.history")), part.ordinal())];
        Rect body = r.dropTop(f.bottom() - r.y() + 7);
        Live<SettingsSnapshot> l = data().poll(new Request.SettingsList(null), 10_000);
        if (part == Part.HISTORY) { history(body, l.has() ? l.value().settings() : List.of()); return; }
        if (empty(body, l)) return;
        all(body, l.value());
        stale(new Rect(r.x(), r.y() + 2, r.w(), 12), l);
    }

    private void all(Rect r, SettingsSnapshot snap) {
        List<SettingInfo> all = snap.settings();
        if (wanted != null) {
            for (SettingInfo s : all) if (s.key().equals(wanted)) { table.select(s.key()); opened = true; detail.to(0); }
            for (SettingInfo s : all) if (s.section().equals(wanted)) section = wanted;
            wanted = null;
        }
        drafts.keySet().removeIf(k -> all.stream().noneMatch(s -> s.key().equals(k)));
        Flow f = new Flow(r.x(), r.y(), r.right(), Ui.BUTTON);
        ui.field(f.take(Math.max(130, Math.min(r.w() - 170, 240))), "set.search", search, t("set.search"));
        List<String> sections = new ArrayList<>();
        for (SettingInfo s : all) if (!sections.contains(s.section())) sections.add(s.section());
        sections.sort(Comparator.comparing(Values::order));
        sections.add(0, "");
        if (!sections.contains(section)) section = "";
        section = ui.select(f.take(150), t("set.section"), sections, section, s -> s.isEmpty() ? t("set.section.all") : Values.section(ui.say, s));
        String only = t("set.changed");
        changed = ui.toggle(f.take(ui.width(only) + 26), only, changed, true);

        Rect body = r.dropTop(f.bottom() - r.y() + 6);
        if (!drafts.isEmpty()) { review(body.foot(24), snap); body = body.dropFoot(30); }
        List<SettingInfo> rows = new ArrayList<>();
        String[] words = search.text().toLowerCase(Locale.ROOT).strip().split("\\s+");
        for (SettingInfo s : all) {
            if (!section.isEmpty() && !s.section().equals(section)) continue;
            if (changed && s.pending() == null && !drafts.containsKey(s.key()) && Values.same(s, s.value(), s.defaultValue())) continue;
            String text = (Values.name(ui.say, s) + ' ' + s.key() + ' ' + s.description() + ' ' + s.impact()).toLowerCase(Locale.ROOT);
            boolean fits = true;
            for (String w : words) fits &= text.contains(w);
            if (fits) rows.add(s);
        }
        Comparator<SettingInfo> by = Comparator.comparing(s -> Values.order(s.section()));                       // inside a section the server's order keeps relatives together
        rows.sort(by.thenComparing(SettingInfo::section));
        Two two = two(body, opened, 340);
        if (two.list() != null) {
            if (rows.isEmpty()) nothing(two.list(), t(changed && search.isEmpty() ? "set.none.changed" : "set.none"));
            else {
                SettingInfo hit = table.draw(ui, two.list(), "settings", rows);
                if (hit != null) { opened = true; detail.to(0); }
            }
        }
        if (two.detail() == null) return;
        Rect d = backTo(two, this::back);
        SettingInfo s = table.selected(all);
        if (s == null || !opened && !rows.isEmpty() && !rows.contains(s)) s = table.shown(rows);
        if (s != null) one(d, s, all, snap);
    }

    private final Table<SettingInfo> table = new Table<SettingInfo>().by(SettingInfo::key).sections(s -> Values.section(ui.say, s.section()))
            .text("set.col.name", 130, 3, null, s -> {
                Cell c = Cell.of(Values.name(ui.say, s));
                return drafts.containsKey(s.key()) ? c.with(Icon.OK, Theme.AMBER) : s.pending() != null ? c.with(Icon.AGAIN, Theme.AMBER) : c.with(Icon.NONE, 0);
            })
            .text("set.col.value", 70, 2, null, s -> {
                String v = drafts.getOrDefault(s.key(), s.pending() != null ? s.pending() : s.value());
                return Cell.of(Values.said(ui.say, num, s, v), Values.same(s, v, s.defaultValue()) ? Theme.FAINT : Theme.INK);
            });

    /** What is not sent yet, always in sight. */
    private void review(Rect r, SettingsSnapshot snap) {
        ui.panel(r, Theme.RAISED, Theme.OFF);
        ui.icon(Icon.OK, r.x() + 8, r.y() + 9, Theme.AMBER);
        String go = t("set.review"), drop = t("set.drop");
        int gw = ui.buttonWidth(go), dw = ui.buttonWidth(drop), right = r.right() - 4;
        List<SettingsDialog.Change> l = new ArrayList<>();
        String wrong = null;
        for (SettingInfo s : snap.settings()) {
            String v = drafts.get(s.key());
            if (v == null) continue;
            l.add(new SettingsDialog.Change(s, Values.clean(s.type(), v)));
            if (Values.problem(s, v) != null) wrong = Values.name(ui.say, s);
        }
        Rect b = new Rect(right - gw, r.y() + 4, gw, Ui.BUTTON);
        if (ui.button(b, go, Ui.Look.PRIMARY, wrong == null && l.size() <= BATCH))
            hub.show(new SettingsDialog(hub, l, false, store(snap), () -> { drafts.clear(); bases.clear(); }));
        if (wrong != null) ui.tip(b, t("set.fix", wrong)); else if (l.size() > BATCH) ui.tip(b, t("set.error.too_many"));
        Rect k = new Rect(b.x() - 4 - dw, b.y(), dw, Ui.BUTTON);
        if (ui.button(k, drop, Ui.Look.QUIET, true)) { drafts.clear(); bases.clear(); }
        ui.line(n("set.drafts", l.size()), new Rect(r.x() + 20, r.y() + 7, k.x() - r.x() - 26, 10), Theme.INK);
    }

    private static String store(SettingsSnapshot s) { return s.storeAvailable() ? null : s.storeReason() == null ? "" : s.storeReason(); }

    // ------------------------------------------------------------------ one setting

    private void one(Rect r, SettingInfo s, List<SettingInfo> all, SettingsSnapshot snap) {
        Rect in = ui.beginScroll(r, detail);
        int x = in.x(), y = in.y(), w = in.w();
        String name = Values.name(ui.say, s);
        for (String k : ui.wrap(name, w * 9 / 10)) { ui.bold(k, x, y, Theme.INK); y += 11; }
        if (!name.equals(s.key())) { ui.line(s.key(), new Rect(x, y, w, 10), Theme.FAINT); y += 12; }
        y += 2;
        String about = Said.known(ui.say, s.description());
        if (!about.isEmpty()) y += ui.para(about, x, y, w, Theme.MUTED) + 6;

        Permission need = s.requiredPermission() == null ? Permission.CHANGE_SETTINGS : s.requiredPermission();
        boolean may = can(need) && !s.readOnly() && !s.modes().isEmpty();
        String base = s.pending() != null ? s.pending() : s.value(), v = drafts.getOrDefault(s.key(), base);
        if (may) y = editor(s, v, base, x, y, w); else {
            ui.panel(new Rect(x, y, w, 20), Theme.WELL, Theme.EDGE);
            ui.line(Values.said(ui.say, num, s, s.value()), new Rect(x + 8, y, w - 16, 20), Theme.INK);
            y += 25;
            String why = !can(need) ? t("why.denied.for", ui.say.or("perm." + need.name(), need.name())) : reason(s);
            y += ui.para(why, x, y, w, Theme.FAINT) + 4;
        }
        y += 4;
        if (drafts.containsKey(s.key()) || s.pending() != null) y = pair(t("set.now"), Values.said(ui.say, num, s, s.value()), x, y, w);
        if (s.pending() != null) y = pair(t("set.pending"), Values.said(ui.say, num, s, s.pending()), Theme.AMBER, x, y, w);
        String def = s.defaultValue() == null || s.defaultValue().isEmpty() ? t("set.computed") : Values.said(ui.say, num, s, s.defaultValue());
        y = pair(t("set.default"), def, x, y, w);
        y = pair(t("set.source"), ui.say.or("set.source." + s.source(), s.source()), x, y, w);
        if (!"core".equals(s.provider())) y = pair(t("set.provider"), s.provider(), x, y, w);
        y += 4;
        ui.icon(s.restartOnly() ? Icon.AGAIN : Icon.CHECK, x, y + 1, s.restartOnly() ? Theme.AMBER : Theme.FAINT);
        y += ui.para(t(s.restartOnly() ? "set.restart" : "set.live"), x + 12, y, w - 12, Theme.MUTED) + 4;
        if ("jvm".equals(s.source())) y += ui.para(t("set.error.overridden_by_jvm"), x, y, w, Theme.MUTED) + 4;
        if (!s.dependsOn().isEmpty()) {
            y = heading(t("set.depends"), x, y + 6, w);
            for (String k : s.dependsOn()) {
                SettingInfo o = null;
                for (SettingInfo i : all) if (i.key().equals(k)) o = i;
                if (o == null) { ui.line(k, new Rect(x, y, w, 10), Theme.INK); y += 12; continue; }
                String text = Values.name(ui.say, o), at = Values.said(ui.say, num, o, drafts.getOrDefault(k, o.pending() != null ? o.pending() : o.value()));
                if (ui.link(x, y, text, w - ui.width(at) - 12)) { table.select(k); detail.to(0); }
                ui.line(at, new Rect(x + w / 2, y, w - w / 2, 10), Theme.MUTED, 2, false);
                y += 13;
            }
        }
        if (!s.impact().isEmpty()) {
            y = heading(t("set.impact"), x, y + 6, w);
            y += ui.para(s.impact(), x, y, w, Theme.INK);
        }
        y = points(t("set.risks"), s.risks(), x, y, w);
        y = points(t("set.against"), s.incompatible(), x, y, w);
        String note = s.note() == null || s.note().equals(s.description()) ? "" : Said.known(ui.say, s.note());
        if (!note.isEmpty()) y += ui.para(note, x, y + 6, w, Theme.FAINT) + 6;
        if (may && !Values.same(s, base, s.defaultValue())) {
            String b = t("set.reset");
            if (ui.button(new Rect(x, y + 8, ui.buttonWidth(b), Ui.BUTTON), b)) hub.show(new SettingsDialog(hub, List.of(new SettingsDialog.Change(s, null)), true, store(snap), () -> forget(s.key())));
            y += 28;
        }
        ui.endScroll(y + 4);
    }

    private int points(String title, List<String> l, int x, int y, int w) {
        if (l.isEmpty()) return y;
        y = heading(title, x, y + 6, w);
        for (String s : l) {
            ui.fill(x + 1, y + 3, 2, 2, Theme.FAINT);
            y += ui.para(s, x + 8, y, w - 8, Theme.INK) + 2;
        }
        return y;
    }

    private String reason(SettingInfo s) {
        for (String code : s.unavailable().values()) return ui.say.or("set.error." + code, code);
        return t("set.readonly");
    }

    private void forget(String key) {
        drafts.remove(key);
        bases.remove(key);
    }

    private void draft(SettingInfo s, String v, String base) { if (Values.same(s, v, base)) drafts.remove(s.key()); else drafts.put(s.key(), v); }

    private int editor(SettingInfo s, String v, String base, int x, int y, int w) {
        String id = "set:" + s.key();
        if ("bool".equals(s.type())) {
            boolean was = "true".equals(v), now = ui.toggle(new Rect(x, y, Math.min(w, 160), 14), t(was ? "set.value.on" : "set.value.off"), was, true);
            if (now != was) draft(s, String.valueOf(now), base);
            return y + 20;
        }
        if ("enum".equals(s.type())) {
            String now = ui.select(new Rect(x, y, Math.min(w, 200), Ui.BUTTON), id, s.enumValues(), v, k -> ui.say.or("set.choice." + k, k));
            if (!now.equals(v)) draft(s, now, base);
            return y + 22;
        }
        Field f = fields.computeIfAbsent(s.key(), k -> new Field(256));
        if (!base.equals(bases.get(s.key())) && !drafts.containsKey(s.key())) { f.set(base); bases.put(s.key(), base); }
        boolean wide = "string".equals(s.type()) || "list".equals(s.type());
        String unit = s.unit() == null || s.unit().isEmpty() ? "percentage".equals(s.type()) ? "%" : "" : num.unit(s.unit());
        int fw = wide ? w : Math.min(140, w - 40);
        String before = f.text();
        ui.field(new Rect(x, y, fw, Ui.BUTTON), id, f, ui.say.or("set.hint." + s.type(), ""));
        if (!wide && Values.number(s.type()) && !unit.isEmpty()) ui.text(unit, x + fw + 6, y + 4, Theme.MUTED);
        if (!f.text().equals(before)) draft(s, f.text(), base);
        y += 20;
        String wrong = Values.problem(s, f.text());
        if (wrong != null) {
            ui.icon(Icon.BAD, x, y + 1, Theme.RED_TEXT);
            y += ui.para(wrong.equals("range") ? range(s) : t("set.bad." + wrong), x + 12, y, w - 12, Theme.RED_TEXT) + 3;
        } else if (Values.number(s.type()) && (s.min() != null || s.max() != null)) {
            y += ui.para(range(s), x, y, w, Theme.FAINT) + 3;
        } else if (ui.say.has("set.hint." + s.type() + ".more")) {
            y += ui.para(t("set.hint." + s.type() + ".more"), x, y, w, Theme.FAINT) + 3;
        }
        return y + 2;
    }

    private String range(SettingInfo s) {
        return s.min() != null && s.max() != null ? t("set.bad.range", Values.said(ui.say, num, s, s.min()), Values.said(ui.say, num, s, s.max()))
                : s.min() != null ? t("set.bad.least", Values.said(ui.say, num, s, s.min())) : t("set.bad.most", Values.said(ui.say, num, s, s.max()));
    }

    // ------------------------------------------------------------------ who changed what

    private void history(Rect r, List<SettingInfo> known) {
        Live<List<SettingHistoryEntry>> l = data().poll(new Request.SettingsHistory(100), 10_000);
        if (empty(r, l)) return;
        if (l.value().isEmpty()) { nothing(r, t("set.history.none")); return; }
        infos = new HashMap<>();
        for (SettingInfo s : known) infos.put(s.key(), s);
        List<SettingHistoryEntry> rows = new ArrayList<>(l.value());
        rows.sort(Comparator.comparingLong(SettingHistoryEntry::timeMillis).reversed());
        SettingHistoryEntry hit = history.draw(ui, r, "settings.history", rows);
        if (hit != null && ui.doublePressed()) { show(hit.key()); history.select(null); }
    }

    private Map<String, SettingInfo> infos = Map.of();

    private String value(SettingHistoryEntry e, String v) {
        SettingInfo s = infos.get(e.key());
        return s == null ? v == null ? "—" : v : Values.said(ui.say, num, s, v);
    }

    private final Table<SettingHistoryEntry> history = new Table<SettingHistoryEntry>().by(e -> e.timeMillis() + e.key() + e.requestId())
            .text("set.col.when", 62, 0, null, e -> Cell.quiet(num.when(e.timeMillis(), session().sourceNow())))
            .textFrom(420, "set.col.who", 70, 1, null, e -> Cell.quiet(e.actor()))
            .text("set.col.name", 100, 3, null, e -> Cell.of(infos.containsKey(e.key()) ? Values.name(ui.say, infos.get(e.key())) : Values.name(ui.say, e.key(), null)))
            .text("set.col.was", 50, 1, null, e -> Cell.quiet(value(e, e.oldValue())))
            .text("set.col.became", 50, 1, null, e -> Cell.of(value(e, e.newValue())))
            .textFrom(500, "set.col.how", 70, 1, null, e -> Cell.quiet("reset".equals(e.operation()) ? t("set.how.reset") : ui.say.or("set.how." + e.scope(), e.scope())));
}
