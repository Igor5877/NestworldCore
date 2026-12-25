package net.nestworld.inspector.gui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.gui.data.Pulse;
import net.nestworld.inspector.gui.data.Session;
import net.nestworld.inspector.gui.logic.Verdict;
import net.nestworld.inspector.gui.pages.*;
import net.nestworld.inspector.gui.ui.Canvas;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Keys;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.demo.DemoClock;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.model.AccessProfile;
import net.nestworld.inspector.sdk.model.ConnectionState;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.Profile;

/**
 * The panel: frame, rail, the tick pulse that is visible everywhere, and the page in the middle. It knows no Minecraft
 * class; the game draws it through {@link Canvas} and answers its questions through {@link Host}.
 */
public final class Hub implements AutoCloseable {
    /** What a tick may take before the server falls behind 20 TPS. */
    public static final double BUDGET = 50;
    private static final int HEAD = 28, STRIP = 20, WIDE = 700;

    public final Host host;
    public final Ui ui;
    private final Map<Tab, Page> pages = new EnumMap<>(Tab.class);
    private final ArrayDeque<Tab> trail = new ArrayDeque<>();
    private final List<Toast> toasts = new ArrayList<>();
    private final Session network;
    private Session demo;
    private Tab tab = Tab.OVERVIEW;
    private int epoch;
    private Dialog dialog;
    private Runnable leaving;

    private record Toast(String text, boolean good, long until) {}

    public Hub(Host host) {
        this.host = host;
        ui = new Ui(host);
        network = new Session(host.network(), null, host::now);
        epoch = network.epoch();
        try {
            tab = Tab.valueOf(host.pref("tab", Tab.OVERVIEW.name()));
        } catch (IllegalArgumentException e) {
            tab = Tab.OVERVIEW;
        }
    }

    public Session session() { return demo != null ? demo : network; }

    // ------------------------------------------------------------------ demo

    public void openDemo() { openDemo(new DemoProvider(42, DemoClock.system())); }

    public void openDemo(DemoProvider p) {
        leaveDemo();
        demo = new Session(Inspector.create(p, host.client()), p, host::now);
        epoch = demo.epoch();
        fresh();
    }

    public void leaveDemo() {
        if (demo == null) return;
        demo.close();
        demo = null;
        epoch = network.epoch();
        fresh();
    }

    private void fresh() {
        dialog = null;
        trail.clear();
        for (Page p : pages.values()) p.reset();
    }

    // ------------------------------------------------------------------ going places

    public Tab tab() { return tab; }

    public void open(Tab t) { open(t, null); }

    public void open(Tab t, Object target) {
        if (t != tab) {
            trail.push(tab);
            while (trail.size() > 20) trail.removeLast();
        }
        tab = t;
        host.keep("tab", t.name());
        if (target != null) page(t).show(target);
    }

    public Page page(Tab t) { return pages.computeIfAbsent(t, this::make); }

    private Page make(Tab t) {
        return switch (t) {
            case OVERVIEW -> new OverviewPage(this);
            case MAP -> new MapPageView(this);
            case REGIONS -> new RegionsPage(this);
            case MACHINES -> new MachinesPage(this);
            case TASKS -> new TasksPage(this);
            case HISTORY -> new HistoryPage(this);
            case DIAGNOSTICS -> new DiagnosticsPage(this);
            case COMMANDS -> new CommandsPage(this);
            case HELP -> new HelpPage(this);
            case SETTINGS -> new SettingsPage(this);
        };
    }

    public boolean allowed(Tab t) {
        if (t.need == null) return t == Tab.HELP || session().connection().status() != ConnectionState.Status.DISCONNECTED;      // no server, no commands
        return session().ready() && session().can(t.need);
    }

    // ------------------------------------------------------------------ actions, dialogs, notes

    /** Runs a typed action after its preview and the user's decision. */
    public void act(String title, String verb, String actionId, Map<String, String> parameters, Runnable after) {
        dialog = new ActionDialog(this, title, verb, actionId, parameters, null, after);
    }

    /** The same for a command line, sent as the player. */
    public void run(String line, Runnable after) {
        dialog = new ActionDialog(this, ui.say.t("cmd.run.title"), ui.say.t("cmd.run"), null, null, line, after);
    }

    public void show(Dialog d) { dialog = d; }

    public void toast(String text, boolean good) {
        toasts.removeIf(t -> t.text.equals(text));
        toasts.add(new Toast(text, good, host.now() + 4500));
        while (toasts.size() > 3) toasts.remove(0);
    }

    public void copy(String text) {
        host.copy(text);
        toast(ui.say.t("copied", ui.fit(text, 180)), true);
    }

    // ------------------------------------------------------------------ frame

    public void draw(Canvas c, int w, int h, double mouseX, double mouseY) {
        Session s = session();
        network.tick();
        if (demo != null) demo.tick();
        if (epoch != s.epoch()) {
            epoch = s.epoch();
            fresh();
        }
        ui.begin(c, w, h, mouseX, mouseY, dialog != null);
        Dialog shown = dialog;
        ui.fill(new Rect(0, 0, w, h), Theme.BACKDROP);
        int fw = Math.min(w - 8, 1120), fh = Math.min(h - 8, 680);
        Rect frame = new Rect((w - fw) / 2, (h - fh) / 2, fw, fh);
        ui.panel(new Rect(frame.x() - 1, frame.y() - 1, frame.w() + 2, frame.h() + 2), Theme.GROUND, Theme.EDGE);
        head(frame.top(HEAD));
        Rect rest = frame.dropTop(HEAD);
        if (demo != null) {
            strip(rest.top(STRIP));
            rest = rest.dropTop(STRIP);
        }
        boolean wide = frame.w() >= WIDE;
        Rect rail = rest.left(wide ? 108 : 26);
        Rect body = rest.dropLeft(rail.w()).inset(10, 8);
        rail(rail, wide);
        if (allowed(tab)) page(tab).draw(body);
        else closed(body);
        toasts(frame);
        if (shown != null) {
            ui.fill(frame, 0xA0060609);
            ui.front(1);
            if (!shown.draw(frame) && dialog == shown) dialog = null;
            ui.front(0);
        }
        shortcuts();
        ui.end();
        Runnable r = leaving;
        leaving = null;
        if (r != null) r.run();
    }

    /** For what closes the panel or opens another screen: done when the frame is finished, so that no page draws on without its data. */
    public void leave(Runnable r) { leaving = r; }

    private void shortcuts() {
        if (dialog != null || ui.typing() || ui.listOpen()) return;
        List<Tab> l = tabs();
        for (int i = 0; i < l.size() && i < 10; i++) if (ui.key('0' + (i + 1) % 10)) open(l.get(i));
        if (ui.key(Keys.F5)) {
            session().data.refreshAll();
            toast(ui.say.t("refreshed"), true);
        }
        if (ui.pressed(ui.screen(), 3) && !trail.isEmpty()) tab = trail.pop();
    }

    private List<Tab> tabs() {
        List<Tab> l = new ArrayList<>();
        for (Tab t : Tab.values()) if (allowed(t)) l.add(t);
        return l;
    }

    // ------------------------------------------------------------------ head: the pulse

    private void head(Rect r) {
        ui.fill(r.x(), r.bottom() - 1, r.w(), 1, Theme.EDGE);
        ui.icon(Icon.LOGO, r.x() + 10, r.y() + 10, Theme.RED);
        int x = r.x() + 23;
        if (r.w() >= WIDE) x += ui.bold("NestWorld", x, r.y() + 10, Theme.INK) + 5;
        else x += 2;
        int right = r.right() - 6;
        Rect b = new Rect(right - 18, r.y() + 5, 18, 18);
        if (ui.iconButton(b, Icon.CLOSE, ui.say.t("close"), true)) leave(host::close);
        b = new Rect(b.x() - 18, b.y(), 18, 18);
        if (ui.iconButton(b, Icon.PLUS, ui.say.t("larger"), true) && !host.zoom(1)) toast(ui.say.t("larger.end"), false);
        b = new Rect(b.x() - 18, b.y(), 18, 18);
        if (ui.iconButton(b, Icon.MINUS, ui.say.t("smaller"), true) && !host.zoom(-1)) toast(ui.say.t("smaller.end"), false);
        right = b.x() - 8;
        Session s = session();
        if (!s.ready() || s.who() == null) {
            ConnectionState.Status st = s.connection().status();
            String d = ui.say.t("demo.open");
            int bw = ui.buttonWidth(d);
            // a page without a server's data is open, so the way into the demo is up here
            boolean offer = demo == null && !s.ready() && st != ConnectionState.Status.CONNECTING && allowed(tab) && right - x > bw + 90;
            if (offer && ui.button(new Rect(right - bw, r.y() + 6, bw, Ui.BUTTON), d)) openDemo();
            ui.line(ui.say.t("conn." + st.name()), new Rect(x + 8, r.y() + 8, Math.max(0, right - (offer ? bw + 8 : 0) - x - 8), 12), Theme.MUTED);
            return;
        }
        Measure tps = Measure.unknown("tps"), mspt = Measure.unknown("ms");
        long age = 0;
        if (s.staff()) {
            var o = s.overview();
            if (o.has()) { tps = o.value().tps(); mspt = o.value().msptMean(); age = o.age(host.now(), s.sourceNow()); }
        } else {
            var p = s.publicStatus();
            if (p.has()) { tps = p.value().tps(); mspt = p.value().mspt(); age = p.age(host.now(), s.sourceNow()); }
        }
        boolean old = age > Verdict.SILENT;
        String a = ui.num.tps(tps), m = ui.num.ms(mspt);
        int wide = Math.max(ui.width(a, true) + ui.width(" TPS"), 46) + 10 + Math.max(ui.width(m, true), 46);
        int tx = right - wide;
        int w1 = ui.bold(a, tx, r.y() + 10, old ? Theme.OFF : tps.isKnown() && tps.value() < 18 ? Theme.RED_TEXT : Theme.INK);
        if (old) ui.tip(new Rect(tx, r.y(), wide, r.h()), ui.say.t("verdict.silent", ui.num.span(age / 1000)));
        ui.text(" TPS", tx + w1, r.y() + 10, Theme.FAINT);
        ui.line(m, new Rect(right - 70, r.y() + 9, 70, 10), old ? Theme.OFF : mspt.isKnown() && mspt.value() > BUDGET ? Theme.RED_TEXT : Theme.INK, 2, true);
        pulse(new Rect(x + 8, r.y() + 4, tx - 12 - x - 8, r.h() - 9), s.pulse);
    }

    /**
     * One thin column per second: solid for the mean tick, faint up to the longest one. The line is the 50 ms budget;
     * only what crosses it gets a colour.
     */
    private void pulse(Rect r, Pulse p) {
        if (r.w() < 40) return;
        ui.fill(r, Theme.WELL);
        long end = p.newest();
        int step = Math.max(2, Math.min(5, r.w() / Pulse.SECONDS)), n = Math.min(Pulse.SECONDS, r.w() / step), base = r.bottom() - 1, bw = step - 1;
        double most = 0;
        for (int i = 0; i < n; i++) if (p.has(end - i)) most = Math.max(most, p.mean(end - i));
        double top = Math.max(BUDGET * 1.5, Math.min(BUDGET * 5, most * 1.2));      // a slow server still shows its shape
        int line = base - (int) Math.round((r.h() - 2) * BUDGET / top);
        for (int i = 0; i < n; i++) {
            long sec = end - i;
            double mean = p.mean(sec), max = p.max(sec);
            if (Double.isNaN(mean)) continue;
            int x = r.right() - bw - i * step;
            int hm = Math.max(1, (int) Math.round((r.h() - 2) * Math.min(1, mean / top))), hx = (int) Math.round((r.h() - 2) * Math.min(1, max / top));
            if (hx > hm) ui.fill(x, base - hx, bw, hx - hm, max > BUDGET ? 0xFF7E4A2E : Theme.EDGE);
            ui.fill(x, base - hm, bw, hm, mean > BUDGET ? Theme.RED : mean > 40 ? Theme.AMBER : Theme.MUTED);
        }
        for (int x = r.x(); x < r.right(); x += 4) ui.fill(x, line, 2, 1, Theme.OFF);
        if (ui.hot(r)) {
            int i = Math.min(n - 1, Math.max(0, (int) (r.right() - 1 - ui.mouseX()) / step));
            long sec = end - i;
            if (p.has(sec)) {
                ui.fill(r.right() - bw - i * step, r.y(), bw, r.h(), Theme.alpha(Theme.INK, 60));
                ui.tip(r, ui.say.t("pulse.tip", ui.num.clock(sec * 1000), ui.num.ms(p.mean(sec)), ui.num.ms(p.max(sec))));
            } else {
                ui.tip(r, ui.say.t("pulse.what"));
            }
        }
    }

    // ------------------------------------------------------------------ demo strip

    private void strip(Rect r) {
        ui.fill(r, 0xFF2B2114);
        ui.fill(r.x(), r.bottom() - 1, r.w(), 1, 0xFF5A4322);
        String mark = ui.say.t("demo.mark");
        int w = ui.width(mark, true) + 10;
        ui.fill(r.x(), r.y(), w, r.h() - 1, Theme.AMBER);
        ui.bold(mark, r.x() + 5, r.y() + 6, 0xFF1A1206);
        int x = r.x() + w + 8, right = r.right() - 4;
        String leave = ui.say.t("demo.leave");
        int lw = ui.buttonWidth(leave);
        boolean go = ui.button(new Rect(right - lw, r.y() + 2, lw, 15), leave);
        right -= lw + 6;
        DemoProvider p = demo.demo;
        List<Profile> who = List.of(Profile.values());
        int pw = 0;
        for (Profile k : who) pw = Math.max(pw, ui.width(ui.say.t("profile." + k.name())) + 24);
        Profile now = demo.who() == null ? Profile.ADMINISTRATOR : demo.who().profile();
        Profile k = ui.select(new Rect(right - pw, r.y() + 2, pw, 15), ui.say.t("demo.profile"), who, now, v -> ui.say.t("profile." + v.name()));
        if (k != now) p.controls().profile(k);
        right -= pw + 6;
        int sw = Math.min(190, Math.max(90, right - x - 8));
        DemoScenario d = ui.select(new Rect(right - sw, r.y() + 2, sw, 15), ui.say.t("demo.scenario"), List.of(DemoScenario.values()),
                p.controls().scenario(), v -> ui.say.t("scenario." + v.name()));
        if (d != p.controls().scenario()) p.controls().scenario(d);
        right -= sw + 8;
        for (String key : new String[] {"demo.what", "demo.what.short"}) {
            String s = ui.say.t(key);
            if (ui.width(s) > right - x) continue;
            ui.text(s, x, r.y() + 6, Theme.AMBER);
            break;
        }
        if (go) leaveDemo();
    }

    // ------------------------------------------------------------------ rail

    private void rail(Rect r, boolean wide) {
        ui.fill(r.right() - 1, r.y(), 1, r.h(), Theme.EDGE);
        int y = r.y() + 6, step = Math.min(20, Math.max(15, (r.h() - 40) / Math.max(1, Tab.values().length)));
        int n = 0;
        for (Tab t : tabs()) {
            n++;
            Rect b = new Rect(r.x() + 3, y, r.w() - 7, step - 1);
            boolean on = t == tab, hot = ui.hot(b);
            String name = ui.say.t(t.key());
            if (on) { ui.box(b, Theme.RED_DEEP); ui.fill(b.x(), b.y() + 1, 2, b.h() - 2, Theme.RED); }
            else if (hot) ui.box(b, Theme.RAISED);
            int ink = on ? Theme.INK : hot ? Theme.INK : Theme.MUTED;
            ui.icon(t.icon, b.x() + 6, b.y() + (b.h() - 9) / 2, on ? Theme.RED_TEXT : ink);
            if (wide) ui.line(name, new Rect(b.x() + 21, b.y(), b.w() - 22, b.h()), ink);
            else ui.tip(b, name);
            if (ui.area(name, b)) open(t);
            y += step;
        }
        AccessProfile who = session().who();
        ConnectionState.Status st = session().connection().status();
        Rect f = r.foot(wide ? 32 : 16);
        boolean good = st == ConnectionState.Status.READY;
        ui.fill(f.x() + 9, f.bottom() - 12, 4, 4, good ? demo != null ? Theme.AMBER : Theme.MINT : Theme.FAINT);
        String role = who == null ? "" : ui.say.t("profile." + who.profile().name());
        String conn = ui.say.t(demo != null ? "conn.DEMO" : "conn." + st.name());
        if (wide) {
            if (who != null) ui.line(role, new Rect(f.x() + 9, f.y() + 6, f.w() - 14, 10), Theme.MUTED);
            ui.line(conn, new Rect(f.x() + 17, f.bottom() - 15, f.w() - 20, 10), Theme.FAINT);
        }
        ui.tip(f, who == null ? conn : ui.say.t("who.tip", who.playerName(), role) + "\n" + conn);
    }

    // ------------------------------------------------------------------ nothing to show here

    private void closed(Rect r) {
        Session s = session();
        ConnectionState.Status st = s.connection().status();
        String title, more;
        if (s.ready() && s.who() == null) {
            title = ui.say.t("why.loading");
            more = "";
        } else if (s.ready()) {
            List<Tab> l = tabs();
            if (!l.isEmpty()) tab = l.get(0);                        // the right to this page is gone
            return;
        } else {
            title = ui.say.t("conn." + st.name());
            more = ui.say.t("conn." + st.name() + ".more");
        }
        int w = Math.min(360, r.w() - 10), x = r.x() + (r.w() - w) / 2;
        int y = r.y() + Math.max(4, r.h() / 2 - 60);
        for (String k : ui.wrap(title, w)) {
            ui.line(k, new Rect(x, y, w, 10), Theme.INK, 1, true);
            y += 12;
        }
        y += 2;
        for (String k : ui.wrap(more, w)) {
            ui.line(k, new Rect(x, y, w, 10), Theme.MUTED, 1, false);
            y += Ui.LINE;
        }
        if (st == ConnectionState.Status.CONNECTING || s.ready() || demo != null) return;
        y += 10;
        String d = ui.say.t("demo.open");
        int dw = ui.buttonWidth(d);
        if (ui.button(new Rect(r.x() + (r.w() - dw) / 2, y, dw, Ui.BUTTON), d, Ui.Look.PRIMARY, true)) openDemo();
        y += 24;
        for (String k : ui.wrap(ui.say.t("demo.open.more"), w)) {
            ui.line(k, new Rect(x, y, w, 10), Theme.FAINT, 1, false);
            y += Ui.LINE;
        }
    }

    private void toasts(Rect r) {
        long now = host.now();
        toasts.removeIf(t -> t.until < now);
        int y = r.bottom() - 8;
        for (int i = toasts.size() - 1; i >= 0; i--) {
            Toast t = toasts.get(i);
            List<String> l = ui.wrap(t.text, 240);
            int w = 0;
            for (String s : l) w = Math.max(w, ui.width(s));
            int h = l.size() * Ui.LINE + 9;
            y -= h + 4;
            Rect b = new Rect(r.right() - w - 34, y, w + 26, h);
            ui.panel(b, Theme.RAISED, t.good ? Theme.OFF : Theme.RED);
            ui.icon(t.good ? Icon.CHECK : Icon.BAD, b.x() + 7, b.y() + 5, t.good ? Theme.MINT : Theme.RED_TEXT);
            for (int k = 0; k < l.size(); k++) ui.text(l.get(k), b.x() + 19, b.y() + 5 + k * Ui.LINE, Theme.INK);
        }
    }

    // ------------------------------------------------------------------ input that is not a widget's

    /** @return false when the panel should close */
    public boolean escape() {
        if (ui.escape()) return true;
        if (dialog != null) {
            if (dialog.cancel()) dialog = null;
            return true;
        }
        return allowed(tab) && page(tab).back();
    }

    public boolean dialogOpen() { return dialog != null; }

    /** The screen was closed: nothing goes on in the background, but every page keeps what was chosen on it. The demo ends. */
    public void rest() {
        leaveDemo();
        network.rest();
        dialog = null;
        leaving = null;
        toasts.clear();
        for (Page p : pages.values()) p.rest();
        ui.rest();
    }

    @Override
    public void close() {
        if (demo != null) demo.close();
        network.close();
    }

    /** For a row of controls at the right of a page title. */
    public static Flow controls(Rect r) { return new Flow(r.x(), r.y(), r.right(), Ui.BUTTON); }
}
