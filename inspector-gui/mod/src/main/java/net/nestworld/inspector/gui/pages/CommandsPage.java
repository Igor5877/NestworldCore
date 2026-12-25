package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.nestworld.inspector.gui.Host;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Page;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Commands;
import net.nestworld.inspector.gui.logic.Commands.Group;
import net.nestworld.inspector.gui.logic.Syntax;
import net.nestworld.inspector.gui.ui.Field;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Table;
import net.nestworld.inspector.gui.ui.Table.Cell;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.commands.CommandCatalog;
import net.nestworld.inspector.sdk.commands.CommandDoc;
import net.nestworld.inspector.sdk.commands.CommandDocs;
import net.nestworld.inspector.sdk.commands.CommandForm;
import net.nestworld.inspector.sdk.commands.CommandLibrary;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.commands.FormField;
import net.nestworld.inspector.sdk.model.Article;
import net.nestworld.inspector.sdk.model.CommandEntry;
import net.nestworld.inspector.sdk.model.RiskClass;
import net.nestworld.inspector.sdk.model.Suggestion;
import net.nestworld.inspector.sdk.spi.Request;

/**
 * Every command the player may use on this server, found by words, filled in like a form and run after a look at what it
 * does. Whoever knows a command by heart types it into the same field with a slash.
 */
public final class CommandsPage extends Page {
    private enum Part { ALL, MINE }

    private static final int MOST = 5000, HISTORY = 40;
    private Part part = Part.ALL;
    private final Field search = new Field(256), templateName = new Field(40);
    private String category = "", key, syntax = "";
    private boolean opened, naming;
    private final Map<String, Field> values = new HashMap<>();
    private final Scroll detail = new Scroll(), mine = new Scroll();

    private String typed = "";
    private long typedAt;
    private String asked, wanted = "";
    private long wantedAt;
    private List<Suggestion> lastHints = List.of();
    private String lastInput = "";

    private long revision = Long.MIN_VALUE;
    private String shape = "";
    private List<Group> groups = List.of();
    private Map<String, Group> whole = Map.of();
    private int wholeOf = -1;

    private CommandLibrary real, demo;
    private CommandDocs docs;

    public CommandsPage(Hub hub) { super(hub); }

    @Override
    public void reset() {
        key = null;
        opened = naming = false;
        revision = Long.MIN_VALUE;
        shape = "";
        groups = List.of();
        whole = Map.of();
        wholeOf = -1;
        lastHints = List.of();
        values.clear();
        table.select(null);
    }

    /** @param target a command line to fill in ("/nestworld status"), or words to look for */
    @Override
    public void show(Object target) {
        if (!(target instanceof String s)) return;
        part = Part.ALL;
        search.set(s);
        asked = null;
        pending = s.startsWith("/") ? s : null;
    }

    private String pending;

    @Override
    public boolean back() {
        if (naming) { naming = false; return true; }
        if (opened) { opened = false; return true; }
        if (part == Part.ALL && !search.isEmpty()) { search.set(""); return true; }
        return false;
    }

    // ------------------------------------------------------------------ what is remembered on this computer

    private CommandLibrary library() {
        if (session().isDemo()) return demo != null ? demo : (demo = new CommandLibrary(null));          // a demo leaves nothing behind
        if (real == null) real = new CommandLibrary(new CommandLibrary.Storage() {
            @Override public String load() { return hub.host.pref("commands", ""); }
            @Override public void save(String json) { hub.host.keep("commands", json); }
        });
        return real;
    }

    private CommandDocs docs() { return docs != null ? docs : (docs = CommandDocs.bundledCore()); }

    private CommandTree tree() {
        Live<CommandTree> l = data().stream(new Request.Tree());
        return l.value();
    }

    // ------------------------------------------------------------------ the page

    @Override
    public void draw(Rect r) {
        Flow f = Hub.controls(title(r, t("tab.commands")));
        part = Part.values()[ui.tabs(f, List.of(t("cmd.part.all"), t("cmd.part.mine")), part.ordinal())];
        Rect body = r.dropTop(f.bottom() - r.y() + 7);
        CommandTree tree = tree();
        if (tree != null && tree.revision() != revision) {
            if (revision != Long.MIN_VALUE) data().refreshAll();                                          // commands came or went
            revision = tree.revision();
        }
        Live<List<CommandEntry>> all = data().once(new Request.CommandSearch("", ui.say.locale(), MOST));
        if (empty(body, all)) return;
        if (wholeOf != all.changes()) {
            wholeOf = all.changes();
            whole = new HashMap<>();
            for (Group g : Commands.groups(all.value())) whole.put(g.key(), g);
            shape = "";
        }
        if (pending != null && tree != null) { String s = pending; pending = null; fill(s); }
        if (part == Part.ALL) all(body, all.value(), tree); else mine(body, tree);
    }

    private void all(Rect r, List<CommandEntry> all, CommandTree tree) {
        Flow f = new Flow(r.x(), r.y(), r.right(), Ui.BUTTON);
        Rect box = f.take(Math.max(150, Math.min(r.w() - 150, 320)));
        boolean sent = ui.field(box, "cmd.search", search, t("cmd.search"));
        boolean line = search.text().startsWith("/");
        if (line) hints(box, "cmd.search", search, 1, "");
        List<String> cats = new ArrayList<>();
        Map<String, String> named = new TreeMap<>(Comparator.comparing((String s) -> s.toLowerCase(java.util.Locale.ROOT)));
        for (Group g : whole.values()) named.put(Commands.category(ui.say, g.category()), g.category());
        cats.add("");
        cats.addAll(named.values());
        if (!cats.contains(category)) category = "";
        if (!line) category = ui.select(f.take(140), t("cmd.category"), cats, category, s -> s.isEmpty() ? t("cmd.category.all") : Commands.category(ui.say, s));

        CommandCatalog.Parse parse = line && tree != null ? CommandCatalog.parse(tree, search.text()) : null;
        find(all, parse);
        ui.line(n("cmd.count", groups.size()), f.rest(60), Theme.FAINT);
        Rect body = r.dropTop(f.bottom() - r.y() + 6);
        Two t = two(body, opened, 360);
        Group chosen = null;
        if (parse != null && parse.complete() && parse.executable()) for (Group g : groups) if (g.entry(parse.canonical()) != null) { chosen = g; table.select(g.key()); syntax = parse.canonical(); }
        if (chosen == null) chosen = table.shown(groups);
        if (t.list() != null) {
            if (groups.isEmpty()) nothing(t.list(), t("cmd.none"));
            else {
                Group hit = table.draw(ui, t.list(), "commands", groups);
                if (hit != null) { chosen = hit; choose(hit); }
            }
        }
        if (sent && line) run(search.text());
        if (t.detail() != null) {
            Rect d = backTo(t, this::back);
            if (chosen != null) command(d, chosen, parse, tree);
        }
    }

    private void choose(Group g) {
        key = g.key();
        syntax = "";
        opened = true;
        naming = false;
        detail.to(0);
    }

    private final Table<Group> table = new Table<Group>().by(Group::key).sorted("name", false)
            .text("cmd.col.name", 120, 3, "name", g -> {
                RiskClass k = g.risk();
                boolean hard = k == RiskClass.DISRUPTIVE || k == RiskClass.DESTRUCTIVE;
                Cell c = Cell.of(Commands.title(ui.say, g));
                return hard ? c.with(Icon.of(k), Theme.of(k)) : favourite(g) ? c.with(Icon.STAR, Theme.AMBER) : c.with(Icon.NONE, 0);
            })
            .textFrom(330, "cmd.col.syntax", 110, 2, "syntax", g -> Cell.quiet("/" + (g.entries().size() == 1 ? g.entries().get(0).syntax() : common(g))));

    private static boolean plain(Group g) { return g.doc() == null; }

    /** One of its forms begins with exactly these words. */
    private static boolean starts(Group g, String canonical) {
        for (CommandEntry e : g.entries()) if ((e.syntax() + " ").startsWith(canonical + " ")) return true;
        return false;
    }

    private boolean favourite(Group g) {
        for (CommandEntry e : g.entries()) if (stars.contains(e.syntax())) return true;
        return false;
    }

    private Set<String> stars = Set.of();
    private boolean fits;

    /** The words that all forms of a command start with. */
    private static String common(Group g) {
        List<String> a = Syntax.of(g.entries().get(0).syntax()).tokens();
        int n = a.size();
        for (CommandEntry e : g.entries()) {
            List<String> b = Syntax.of(e.syntax()).tokens();
            int k = 0;
            while (k < n && k < b.size() && a.get(k).equals(b.get(k))) k++;
            n = k;
        }
        return (n > 1 || g.doc() == null ? String.join(" ", a.subList(0, Math.max(1, n))) : g.entries().get(0).syntax()) + " …";
    }

    /** Works the list out anew when the words, the category, the order or the stars changed. */
    private void find(List<CommandEntry> all, CommandCatalog.Parse parse) {
        String text = search.text().trim();
        if (!text.equals(typed)) { typed = text; typedAt = ui.now(); }
        stars = new HashSet<>(library().favourites());
        List<CommandEntry> found = all;
        int answer = 0;
        if (parse == null && !text.isEmpty()) {
            if (asked == null || !asked.equals(text) && ui.now() - typedAt >= 140) asked = text;
            Live<List<CommandEntry>> l = data().once(new Request.CommandSearch(asked, ui.say.locale(), MOST));
            if (!l.has()) return;                                                                        // the list before stays until the answer
            found = l.value();
            answer = l.changes();
        } else asked = "";
        String now = asked + '|' + answer + '|' + (parse == null ? "" : search.text()) + '|' + category + '|' + table.sort() + table.descending() + '|' + wholeOf + '|' + stars;
        if (now.equals(shape)) return;
        shape = now;
        if (parse != null) {
            String s = search.text().substring(1), rest = parse.complete() ? "" : s.substring(Math.min(s.length(), parse.errorAt())).trim(), done = parse.canonical();
            if (parse.complete() && !s.isEmpty() && !s.endsWith(" ")) {                                   // the last word may go on: pin, pins, pinmod
                List<String> k = Syntax.of(done).tokens();
                done = String.join(" ", k.subList(0, k.size() - 1));
                rest = parse.tokens().get(parse.tokens().size() - 1);
            }
            List<CommandEntry> fit = new ArrayList<>();
            for (CommandEntry e : all) if (Syntax.of(e.syntax()).continues(done, rest)) fit.add(e);
            found = fit;
        }
        List<Group> l = Commands.groups(found);
        if (parse == null && !category.isEmpty()) l.removeIf(g -> !g.category().equals(category));
        Map<String, String> names = new HashMap<>();
        for (Group g : l) names.put(g.key(), "syntax".equals(table.sort()) ? g.entries().get(0).syntax() : Commands.title(ui.say, g).toLowerCase(java.util.Locale.ROOT));
        java.text.Collator order = java.text.Collator.getInstance(java.util.Locale.forLanguageTag(ui.say.uk() ? "uk" : "en"));
        Comparator<Group> by = Comparator.comparing((Group g) -> names.get(g.key()), order);
        if (table.descending()) by = by.reversed();
        boolean browse = text.isEmpty() && "name".equals(table.sort()) && !table.descending() && category.isEmpty();
        table.sections(browse ? g -> favourite(g) ? t("cmd.part.mine") : Commands.category(ui.say, g.category()) : null);
        Comparator<Group> first = Comparator.comparing((Group g) -> !favourite(g));
        if (browse) first = first.thenComparing(g -> Commands.order(g.category())).thenComparing(g -> Commands.category(ui.say, g.category()), order);
        else if (parse == null && !text.isEmpty()) first = first.thenComparing(g -> Commands.distance(text, Commands.title(ui.say, g), g));
        else if (parse != null) first = Comparator.comparing((Group g) -> !starts(g, parse.canonical())).thenComparing(first);
        else first = first.thenComparing(CommandsPage::plain);
        l.sort(first.thenComparing(by));
        fits = !l.isEmpty();
        groups = l;
        if (table.selected(l) == null) { table.select(null); table.top(); }
    }

    // ------------------------------------------------------------------ one command

    private Field value(String syntax, int i) { return values.computeIfAbsent(syntax + '#' + i, k -> new Field(256)); }

    private void command(Rect r, Group found, CommandCatalog.Parse parse, CommandTree tree) {
        Group g = whole.getOrDefault(found.key(), found);
        if (!g.key().equals(key)) { key = g.key(); if (g.entry(syntax) == null) syntax = ""; }
        CommandEntry e = g.entry(syntax);
        if (e == null) { e = found.entries().get(0); syntax = e.syntax(); }
        CommandDoc.Text d = g.doc() == null ? null : g.doc().text(ui.say.locale());
        Rect in = ui.beginScroll(r, detail);
        int x = in.x(), y = in.y(), w = in.w();
        boolean star = stars.contains(e.syntax());
        if (ui.iconButton(new Rect(x + w - 14, y - 3, 14, 14), star ? Icon.STAR : Icon.STAR_OFF, t(star ? "cmd.unstar" : "cmd.star"), true))
            library().favourite(e.syntax(), !star, session().sourceNow());
        for (String s : ui.wrap(Commands.title(ui.say, g), w - 18)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        y += 2;
        if (d != null && d.shortDescription() != null) y += ui.para(d.shortDescription(), x, y, w, Theme.MUTED) + 4;
        else y += ui.para(t(g.category().equals("minecraft") ? "cmd.vanilla" : "cmd.undocumented"), x, y, w, Theme.FAINT) + 4;
        RiskClass k = e.risk();
        ui.icon(Icon.of(k), x, y + 1, Theme.of(k));
        Rect risk = new Rect(x + 12, y - 1, w - 12, 10);
        ui.line(t("risk." + k.name()), risk, Theme.INK);
        ui.tip(risk, t("risk." + k.name() + ".more"));
        y += 16;
        if (g.entries().size() > 1) {
            List<String> forms = new ArrayList<>();
            for (CommandEntry o : g.entries()) forms.add(o.syntax());
            String s = ui.select(new Rect(x, y, w, Ui.BUTTON), n("cmd.forms", forms.size()), forms, e.syntax(), o -> "/" + o);
            if (!s.equals(e.syntax())) { syntax = s; naming = false; e = g.entry(s); if (parse != null) search.set(""); }
            y += 21;
        }
        y = parse != null ? typed(parse, x, y, w) : form(g, e, tree, x, y, w);
        y = about(g, d, x, y + 4, w);
        ui.endScroll(y + 4);
    }

    /** The command was typed by hand: says whether it is whole. */
    private int typed(CommandCatalog.Parse p, int x, int y, int w) {
        boolean whole = p.complete() && p.executable();
        String line = search.text().trim();
        y = code(line, whole ? null : "…", x, y, w);
        if (!whole) {
            boolean open = p.complete() || fits;                       // the last word may still become the right one
            y += ui.para(open || line.length() < 2 ? t("cmd.typing") : t("cmd.wrong", line.substring(Math.min(line.length(), p.errorAt() + 1)), p.error()), x, y, w, open ? Theme.FAINT : Theme.AMBER) + 4;
        }
        return buttons(line, whole, t("cmd.typing"), x, y, w);
    }

    private int code(String line, String more, int x, int y, int w) {
        String s = more == null ? line : line + " " + more;
        List<String> l = ui.wrap(s, w - 12);
        Rect box = new Rect(x, y, w, l.size() * Ui.LINE + 7);
        ui.panel(box, Theme.WELL, Theme.EDGE);
        for (int i = 0; i < l.size(); i++) ui.text(l.get(i), x + 6, y + 4 + i * Ui.LINE, Theme.INK);
        return box.bottom() + 5;
    }

    private int form(Group g, CommandEntry e, CommandTree tree, int x, int y, int w) {
        Syntax s = Syntax.of(e.syntax());
        CommandDoc.Text d = g.doc() == null ? null : g.doc().text(ui.say.locale());
        boolean go = false;
        for (int i = 0; i < s.tokens().size(); i++) {
            if (!s.argument(i)) continue;
            String name = s.name(i), id = "arg:" + i;
            Live<CommandForm> l = data().once(new Request.Form(s.tokens().subList(0, i)));
            FormField f = null;
            if (l.has()) for (FormField o : l.value().nextFields()) if (o.name().equals(name)) f = o;
            Field v = value(e.syntax(), i);
            String range = f == null ? "" : range(f);
            String own = ui.say.or("cmd.arg." + name, "");
            if (!own.isEmpty()) ui.text(own, x, y, Theme.MUTED);
            int from = own.isEmpty() ? 0 : ui.width(own) + 8;
            ui.line("<" + name + ">" + (range.isEmpty() ? "" : "  " + range), new Rect(x + from, y, w - from, 10), own.isEmpty() ? Theme.MUTED : Theme.FAINT);
            y += 12;
            if (f != null && !f.choices().isEmpty()) {
                List<String> o = new ArrayList<>(f.choices());
                v.set(ui.select(new Rect(x, y, Math.min(w, 200), Ui.BUTTON), "", o, o.contains(v.text()) ? v.text() : null, c -> c));
            } else {
                String here = f == null ? null : here(f);
                Rect box = new Rect(x, y, w - (here == null ? 0 : 20), Ui.BUTTON);
                go |= ui.field(box, id, v, f == null ? t("cmd.kind.text") : hint(f));
                String before = s.line(i, k -> value(e.syntax(), k).text());
                int at = i;
                if (s.missing(k -> k < at ? value(e.syntax(), k).text() : "x") < 0) hints(box, id, v, 0, before + " ");
                if (here != null && ui.iconButton(new Rect(x + w - 16, y, 16, 16), Icon.TARGET, t("cmd.here"), true)) v.set(here);
            }
            y += 19;
            String about = d == null ? null : d.arguments().get(name);
            if (about == null && f != null && f.documentation() != null && !f.documentation().isEmpty() && !f.documentation().equals(CommandForm.NO_DOCUMENTATION)) about = f.documentation();
            if (about != null) y += ui.para(about, x, y, w, Theme.FAINT) + 3;
            if (g.doc() != null && g.doc().secretArguments().contains(name)) y += ui.para(t("cmd.secret"), x, y, w, Theme.FAINT) + 3;
            y += 3;
        }
        int missing = s.missing(k -> value(e.syntax(), k).text());
        String line = "/" + s.line(s.tokens().size(), k -> value(e.syntax(), k).text());
        y = code(line, missing < 0 ? null : "<" + s.name(missing) + ">", x, y, w);
        if (go && missing < 0) run(line);
        return buttons(line, missing < 0, missing < 0 ? "" : t("cmd.fill", s.name(missing)), x, y, w);
    }

    private int buttons(String line, boolean whole, String why, int x, int y, int w) {
        Flow f = new Flow(x, y, x + w, Ui.BUTTON);
        String s = t("cmd.run");
        Rect b = f.take(ui.buttonWidth(s));
        if (ui.button(b, s, Ui.Look.PRIMARY, whole)) run(line);
        if (!whole) ui.tip(b, why);
        s = t("cmd.copy");
        if (ui.button(f.take(ui.buttonWidth(s)), s)) hub.copy(line);
        if (whole) {
            s = t("cmd.template");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) { naming = !naming; if (naming) { templateName.set(""); ui.focusField("cmd.name"); } }
        }
        if (!search.text().startsWith("/")) {
            s = t("cmd.edit");
            if (ui.button(f.take(ui.buttonWidth(s)), s, Ui.Look.QUIET, true)) { search.set(line + (whole ? "" : " ")); ui.focusField("cmd.search"); }
        }
        y = f.bottom() + 6;
        if (naming && whole) {
            s = t("cmd.save");
            int bw = ui.buttonWidth(s);
            boolean sent = ui.field(new Rect(x, y, w - bw - 4, Ui.BUTTON), "cmd.name", templateName, t("cmd.name"));
            if ((ui.button(new Rect(x + w - bw, y, bw, Ui.BUTTON), s, Ui.Look.PLAIN, !templateName.text().isBlank()) || sent) && !templateName.text().isBlank()) {
                CommandLibrary.Template t = library().template(templateName.text(), line, tree(), docs());
                hub.toast(t("cmd.saved", t.name()), true);
                naming = false;
            }
            y += 22;
        }
        return y;
    }

    private void run(String line) {
        CommandTree tree = tree();
        hub.run(line, () -> library().record(line, tree, docs(), session().sourceNow()));
    }

    private static final String[] PARTS = {"when", "more", "result", "effects", "load", "undo", "normal", "problem"};

    /** "none" is not worth a heading. */
    private static boolean says(String s) {
        if (s == null || s.isBlank()) return false;
        String k = s.trim().toLowerCase(java.util.Locale.ROOT);
        return !(k.equals("немає") || k.equals("none") || k.startsWith("немає (") || k.startsWith("none ("));
    }

    private int about(Group g, CommandDoc.Text d, int x, int y, int w) {
        if (d == null) return y;
        if (!d.examples().isEmpty()) {
            y = heading(t("cmd.examples"), x, y + 4, w);
            for (CommandDoc.Example e : d.examples()) {
                if (ui.link(x, y, e.command(), w)) fill(e.command());
                y += 12;
                if (e.explanation() != null) y += ui.para(e.explanation(), x, y, w, Theme.FAINT) + 3;
            }
        }
        String[] text = {d.whenToUse(), d.longDescription(), d.result(), d.sideEffects(), d.performance(), d.recovery(), d.normalValues(), d.problemValues()};
        for (int i = 0; i < text.length; i++) {
            if (!says(text[i])) continue;
            y = heading(t("cmd.about." + PARTS[i]), x, y + 6, w);
            y += ui.para(text[i], x, y, w, Theme.INK);
        }
        if (d.errors().stream().anyMatch(CommandsPage::says)) {
            y = heading(t("cmd.about.errors"), x, y + 6, w);
            for (String s : d.errors()) {
                ui.fill(x + 1, y + 3, 2, 2, Theme.FAINT);
                y += ui.para(s, x + 8, y, w - 8, Theme.INK) + 2;
            }
        }
        if (g.doc().testOnly() || !g.doc().gate().isEmpty()) y += ui.para(t("cmd.testonly", g.doc().gate()), x, y + 6, w, Theme.AMBER) + 6;
        String op = g.doc().permission();
        if (op != null && op.startsWith("op")) y += ui.para(t("cmd.op", op.substring(2)), x, y + 6, w, Theme.FAINT) + 6;
        if (!g.doc().articles().isEmpty()) {
            y = heading(t("diag.read"), x, y + 6, w);
            for (String id : g.doc().articles()) {
                Live<Article> a = data().once(new Request.ArticleOf(id, ui.say.locale()));
                if (a.has() && ui.link(x, y, a.value().title(), w)) hub.open(Tab.HELP, id);
                if (a.has()) y += 13;
            }
        }
        return y;
    }

    // ------------------------------------------------------------------ help while typing

    private String hint(FormField f) {
        String k = "cmd.kind." + f.kind().name();
        return ui.say.has(k) ? t(k) : ui.say.or("cmd.kind." + f.fieldHint(), t("cmd.kind.text"));
    }

    private String range(FormField f) {
        boolean a = bound(f.min()), b = bound(f.max());
        return a && b ? t("cmd.range", f.min(), f.max()) : a ? t("cmd.from", f.min()) : b ? t("cmd.to", f.max()) : "";
    }

    /** The parser's own extremes are no limits worth saying. */
    private static boolean bound(String s) {
        if (s == null || s.isEmpty()) return false;
        try {
            double d = Double.parseDouble(s);
            return Math.abs(d) < 2e9;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Where the player stands, in the form this argument takes; null when it takes no place. */
    private String here(FormField f) {
        Host.Here h = hub.host.here();
        if (h == null) return null;
        long x = (long) Math.floor(h.x()), y = (long) Math.floor(h.y()), z = (long) Math.floor(h.z());
        return switch (f.kind()) {
            case BLOCK_POS, VEC3 -> x + " " + y + " " + z;
            case COLUMN_POS, VEC2 -> x + " " + z;
            case DIMENSION -> h.dimension();
            default -> null;
        };
    }

    /** @param skip characters of the field that are not part of the command (the slash); before: what stands in front of the field */
    private void hints(Rect box, String name, Field v, int skip, String before) {
        if (!ui.fieldFocused(name)) return;
        String own = v.text().substring(Math.min(skip, v.text().length()), Math.max(skip, v.caret())), input = before + own;
        if (!input.equals(wanted)) { wanted = input; wantedAt = ui.now(); }
        Request.Suggestions q = new Request.Suggestions(input, input.length());
        Live<List<Suggestion>> l = ui.now() - wantedAt >= 110 ? data().poll(q, 12_000) : data().peek(q);
        if (l != null && l.has()) { lastHints = l.value(); lastInput = input; }
        List<Suggestion> shown = new ArrayList<>();
        for (Suggestion s : lastHints) {
            int from = s.start();
            if (from > input.length() || from > lastInput.length() || !input.startsWith(lastInput.substring(0, from))) continue;
            String part = input.substring(from).toLowerCase(java.util.Locale.ROOT);
            // an answer to an older text still helps as long as it fits
            if (!input.equals(lastInput) && !s.text().toLowerCase(java.util.Locale.ROOT).contains(part)) continue;
            if (!s.text().equals(input.substring(from))) shown.add(s);
        }
        List<String> names = new ArrayList<>();
        for (Suggestion s : shown) names.add(s.text());
        int k = ui.suggest(box, name, names);
        if (k < 0) return;
        Suggestion s = shown.get(k);
        v.replace(Math.max(skip, s.start() - before.length() + skip), v.caret(), s.text() + (skip > 0 ? " " : ""));
        wantedAt = 0;
    }

    // ------------------------------------------------------------------ lines from elsewhere

    /** Puts a whole line into the form of its command, or into the typing field when it has none. */
    private void fill(String line) {
        CommandTree tree = tree();
        CommandCatalog.Parse p = tree == null ? null : CommandCatalog.parse(tree, line);
        part = Part.ALL;
        opened = true;
        naming = false;
        detail.to(0);
        if (p != null && p.complete() && p.executable()) for (Group g : whole.values()) {
            CommandEntry e = g.entry(p.canonical());
            if (e == null) continue;
            Syntax s = Syntax.of(e.syntax());
            if (s.tokens().size() != p.tokens().size()) break;
            for (int i = 0; i < s.tokens().size(); i++) if (s.argument(i)) value(e.syntax(), i).set(p.tokens().get(i));
            key = g.key();
            syntax = e.syntax();
            if (!category.isEmpty() && !category.equals(g.category())) category = "";
            if (table.selected(groups) == null || search.text().startsWith("/")) search.set("");
            table.select(g.key());
            return;
        }
        search.set(line.startsWith("/") ? line : "/" + line);
        ui.focusField("cmd.search");
    }

    // ------------------------------------------------------------------ the player's own

    private void mine(Rect r, CommandTree tree) {
        CommandLibrary lib = library();
        stars = new HashSet<>(lib.favourites());
        Rect in = ui.beginScroll(r, mine);
        int x = in.x(), y = in.y(), w = Math.min(in.w(), 560);
        y = heading(t("cmd.mine.stars"), x, y, w);
        if (lib.favourites().isEmpty()) y += ui.para(t("cmd.mine.stars.none"), x, y, w, Theme.FAINT) + 2;
        for (String s : lib.favourites()) {
            Group g = null;
            for (Group o : whole.values()) if (o.entry(s) != null) g = o;
            Rect row = new Rect(x, y - 2, w, Ui.ROW);
            if (remove(row, t("cmd.unstar"))) lib.favourite(s, false, 0);
            else if (own(row, Icon.STAR, Theme.AMBER, "/" + s, g == null ? t("cmd.mine.gone") : Commands.title(ui.say, g), g != null)) {
                part = Part.ALL;
                search.set("");
                category = "";
                key = g.key();
                syntax = s;
                table.select(key);
                opened = true;
            }
            y += Ui.ROW;
        }
        y = heading(t("cmd.mine.templates"), x, y + 10, w);
        if (lib.templates().isEmpty()) y += ui.para(t("cmd.mine.templates.none"), x, y, w, Theme.FAINT) + 2;
        for (CommandLibrary.Template k : lib.templates()) {
            Rect row = new Rect(x, y - 2, w, Ui.ROW);
            if (remove(row, t("cmd.mine.delete"))) lib.removeTemplate(k.name());
            else if (own(row, Icon.PROMPT, Theme.MUTED, k.name(), "/" + k.line(), true)) fill("/" + k.line());
            y += Ui.ROW;
        }
        y = heading(t("cmd.mine.history"), x, y + 10, w);
        List<CommandLibrary.Entry> h = new ArrayList<>(lib.history());
        Collections.reverse(h);
        Set<String> seen = new HashSet<>();
        int n = 0;
        for (CommandLibrary.Entry e : h) {
            if (!seen.add(e.line()) || ++n > HISTORY) continue;
            Rect row = new Rect(x, y - 2, w, Ui.ROW);
            if (own(row, Icon.CLOCK, Theme.FAINT, "/" + e.line(), num.when(e.atMillis(), session().sourceNow()), !e.redacted())) fill("/" + e.line());
            if (e.redacted()) ui.tip(row, t("cmd.mine.redacted"));
            y += Ui.ROW;
        }
        if (n == 0) y += ui.para(t("cmd.mine.history.none"), x, y, w, Theme.FAINT) + 2;
        else {
            if (ui.link(x, y + 4, t("cmd.mine.clear"), w)) lib.clearHistory();
            y += 18;
        }
        Rect box = new Rect(x, y + 8, Math.min(w, ui.width(t("cmd.mine.full")) + 26), 12);
        boolean full = ui.toggle(box, t("cmd.mine.full"), lib.storesFullInputOfUnknownCommands(), true);
        ui.tip(box, t("cmd.mine.full.tip"));
        if (full != lib.storesFullInputOfUnknownCommands()) lib.setStoreFullInputOfUnknownCommands(full);
        y += 24;
        y += ui.para(t("cmd.mine.local"), x, y, w, Theme.FAINT);
        ui.endScroll(y + 4);
    }

    private boolean own(Rect row, Icon icon, int colour, String name, String more, boolean usable) {
        if (usable && ui.hot(row)) ui.fill(row, Theme.RAISED);
        ui.icon(icon, row.x() + 2, row.y() + (row.h() - icon.h()) / 2, colour);
        int half = (row.w() - 36) * 3 / 5;
        ui.line(name, new Rect(row.x() + 15, row.y(), half, row.h()), usable ? Theme.INK : Theme.FAINT);
        ui.line(more, new Rect(row.x() + 23 + half, row.y(), row.w() - half - 40, row.h()), Theme.FAINT);
        return usable && ui.area("own:" + name + more, row);
    }

    private boolean remove(Rect row, String words) {
        return ui.iconButton(new Rect(row.right() - 13, row.y() + 1, 12, 12), Icon.CLOSE, words, true);
    }
}
