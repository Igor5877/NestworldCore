package net.nestworld.inspector.gui;

import net.nestworld.inspector.gui.data.Data;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.data.Session;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Num;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import java.util.List;
import net.nestworld.inspector.sdk.model.ActionDescriptor;
import net.nestworld.inspector.sdk.model.Availability;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.spi.Request;

/** One place of the panel. It is drawn every frame from what the data layer knows. */
public abstract class Page {
    protected final Hub hub;
    protected final Ui ui;
    protected final Num num;

    protected Page(Hub hub) {
        this.hub = hub;
        ui = hub.ui;
        num = ui.num;
    }

    public abstract void draw(Rect r);

    /** A new session: forget everything chosen from the old one. */
    public void reset() {}

    /** The panel was closed: values that would be old the next time are dropped, choices stay. */
    public void rest() {}

    /** Another page leads here; {@code target} says to what. */
    public void show(Object target) {}

    /** Escape inside the page (close a detail); false lets the panel close. */
    public boolean back() { return false; }

    protected Session session() { return hub.session(); }
    protected Data data() { return hub.session().data; }
    /** A sentence of the server: in the panel's words where it has them, otherwise marked as somebody else's. */
    protected String said(String s) { return net.nestworld.inspector.gui.logic.Said.of(ui.say, s); }

    protected boolean can(Permission p) { return hub.session().can(p); }

    protected String t(String key, Object... args) { return ui.say.t(key, args); }
    protected String n(String key, long n, Object... more) { return ui.say.n(key, n, more); }

    // ------------------------------------------------------------------ common pieces

    /** The page's name; returns what is left of the row for its controls. */
    protected Rect title(Rect r, String words) {
        int w = ui.bold(words, r.x(), r.y() + 4, Theme.INK);
        return new Rect(r.x() + w + 12, r.y(), Math.max(0, r.w() - w - 12), 16);
    }

    /** A small heading inside a page; returns the y below it. */
    protected int heading(String words, int x, int y, int w) {
        ui.line(words, new Rect(x, y, w, 10), Theme.MUTED);
        return y + 13;
    }

    /** Label at the left, value at the right, in one line of the given width; returns the y below it. */
    protected int pair(String label, String value, int x, int y, int w) { return pair(label, value, Theme.INK, x, y, w); }

    protected int pair(String label, String value, int colour, int x, int y, int w) {
        int vw = Math.min(ui.width(value), Math.max(w / 2, w - ui.width(label) - 8));
        ui.line(label, new Rect(x, y, w - vw - 8, 10), Theme.FAINT);
        ui.line(value, new Rect(x + w - vw, y, vw, 10), colour, 2, false);
        return y + 12;
    }

    /** When there is nothing to draw from {@code l}, says why in {@code r} and returns true. */
    protected boolean empty(Rect r, Live<?> l) {
        if (l.has()) return false;
        why(r, l);
        return true;
    }

    protected void why(Rect r, Live<?> l) { why(r, l, false); }

    /** @param over true when a picture lies below: the words then bring a ground of their own */
    protected void why(Rect r, Live<?> l, boolean over) {
        Why w = Why.of(ui.say, l.state(), l.error());
        int width = Math.min(r.w() - 8, 330);
        int h = 12 + ui.paraHeight(w.detail(), width) + (w.again() ? 22 : 0);
        int x = r.x() + (r.w() - width) / 2, y = r.y() + Math.max(2, (r.h() - h) / 2 - 6);
        if (over) {
            int most = ui.width(w.title()) + (l.waiting() ? 6 : 0);
            if (!l.waiting()) for (String s : ui.wrap(w.detail(), width)) most = Math.max(most, ui.width(s));
            ui.panel(new Rect(r.x() + (r.w() - most) / 2 - 8, y - 6, most + 16, (l.waiting() ? 8 : h) + 11), Theme.GROUND, Theme.EDGE);
        }
        if (l.waiting()) {
            // three quiet dots, only while something is really awaited
            String s = w.title() + "...".substring(0, (int) (ui.now() / 400 % 4));
            ui.text(s, r.x() + (r.w() - ui.width(w.title())) / 2, y, Theme.MUTED);
            return;
        }
        ui.line(w.title(), new Rect(x, y, width, 10), Theme.INK, 1, false);
        y += 13;
        for (String s : ui.wrap(w.detail(), width)) {
            ui.line(s, new Rect(x, y, width, 10), Theme.MUTED, 1, false);
            y += Ui.LINE;
        }
        if (w.again()) {
            String s = t("again");
            int bw = ui.buttonWidth(Icon.AGAIN, s);
            if (ui.button(new Rect(r.x() + (r.w() - bw) / 2, y + 5, bw, Ui.BUTTON), Icon.AGAIN, s, Ui.Look.PLAIN, true, false)) data().refreshAll();
        }
    }

    /** A sign that the numbers shown are older than the last failed attempt. */
    protected void stale(Rect r, Live<?> l) {
        boolean old = l.state() == Availability.STALE;
        if (!l.has() || !l.failed() && !old) return;
        Why w = old ? new Why(t("verdict.silent.more"), "", false) : Why.of(ui.say, l.state(), l.error());
        String s = t("stale", num.ago(ui.now() - l.age(ui.now(), session().sourceNow()), ui.now()));
        Rect k = new Rect(Math.max(r.x(), r.right() - ui.width(s) - 12), r.y(), Math.min(r.w(), ui.width(s) + 12), 12);
        ui.icon(Icon.WARN, k.x(), k.y() + 2, Theme.AMBER);
        ui.line(s, k.dropLeft(11), Theme.AMBER);
        ui.tip(k, w.detail().isEmpty() ? w.title() : w.title() + "\n" + w.detail());
    }

    // ------------------------------------------------------------------ list and detail

    /** A list with the chosen thing beside it; in a narrow window one of the two. */
    protected record Two(Rect list, Rect detail) {}

    protected Two two(Rect r, boolean chosen, int detail) {
        if (r.w() >= 520) {
            int d = Math.min(detail, r.w() * 45 / 100);
            Rect k = r.tail(d);
            ui.fill(k.x() - 8, k.y(), 1, k.h(), Theme.EDGE);
            return new Two(r.dropTail(d + 16), k);
        }
        return chosen ? new Two(null, r) : new Two(r, null);
    }

    /** The way back to the list where the detail took its place; returns the rest of the area. */
    protected Rect backTo(Two t, Runnable back) {
        if (t.list() != null) return t.detail();
        String s = t("back");
        int w = ui.buttonWidth(Icon.BACK, s);
        if (ui.button(new Rect(t.detail().x(), t.detail().y(), w, Ui.BUTTON), Icon.BACK, s, Ui.Look.QUIET, true, false)) back.run();
        return t.detail().dropTop(20);
    }

    // ------------------------------------------------------------------ typed actions

    /** The action as the server offers it to this user, or null when it does not exist there. */
    protected ActionDescriptor action(String id) {
        Live<List<ActionDescriptor>> l = data().once(new Request.Actions());
        if (l.has()) for (ActionDescriptor a : l.value()) if (a.id().equals(id)) return a;
        return null;
    }

    /** Can the button be pressed? When not, the reason becomes its tooltip. */
    protected boolean offered(Rect r, ActionDescriptor a) {
        if (a == null) { ui.tip(r, t("act.missing")); return false; }
        if (a.available() && can(a.permission())) return true;
        String why = a.unavailableReason();
        ui.tip(r, !can(a.permission()) ? t("why.denied.for", ui.say.or("perm." + a.permission().name(), a.permission().name()))
                : why == null || why.isEmpty() ? t("act.missing") : said(why));
        return false;
    }

    protected void nothing(Rect r, String words) {
        int w = Math.min(r.w() - 8, 330), y = r.y() + Math.max(2, r.h() / 2 - 10);
        for (String s : ui.wrap(words, w)) {
            ui.line(s, new Rect(r.x() + (r.w() - w) / 2, y, w, 10), Theme.MUTED, 1, false);
            y += Ui.LINE;
        }
    }
}
