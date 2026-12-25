package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.List;
import net.nestworld.inspector.gui.Dialog;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Why;
import net.nestworld.inspector.gui.logic.Values;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.api.ActionsApi;
import net.nestworld.inspector.sdk.model.SettingChange;
import net.nestworld.inspector.sdk.model.SettingInfo;
import net.nestworld.inspector.sdk.model.SettingsResult;
import net.nestworld.inspector.sdk.spi.Request;

/** Old and new values side by side, how long they should last, the server's own check of them, and only then the button. */
final class SettingsDialog implements Dialog {
    /** @param value null: back to the default */
    record Change(SettingInfo setting, String value) {}

    private enum Step { CHECKING, DECIDE, RUNNING, DONE, FAILED }

    private static final String SESSION = "session", PERSISTENT = "persistent";
    private final Hub hub;
    private final Ui ui;
    private final List<Change> changes;
    private final boolean reset;
    private final String store;
    private final Runnable after;
    private final Scroll scroll = new Scroll();
    private Step step = Step.CHECKING;
    private String scope;
    private SettingsResult result;
    private Why why;
    private int asked;

    /** @param store why nothing can be written for good on this server; null when it can */
    SettingsDialog(Hub hub, List<Change> changes, boolean reset, String store, Runnable after) {
        this.hub = hub;
        ui = hub.ui;
        this.changes = List.copyOf(changes);
        this.reset = reset;
        this.store = store;
        this.after = after;
        scope = refused(PERSISTENT) == null || refused(SESSION) != null ? PERSISTENT : SESSION;
        check();
    }

    /** Why this scope cannot be chosen, or null. */
    private String refused(String how) {
        if (how.equals(PERSISTENT) && store != null) return ui.say.t("set.store.none", store);
        for (Change c : changes) if (!c.setting.modes().contains(how)) return ui.say.t("set.scope." + how + ".not", Values.name(ui.say, c.setting));
        return null;
    }

    private Request<SettingsResult> request(String operation) {
        List<SettingChange> l = new ArrayList<>();
        for (Change c : changes) l.add(new SettingChange(c.setting.key(), c.value, c.setting.revision()));
        return new Request.SettingsWrite(operation, scope, -1, l, ActionsApi.newRequestId());
    }

    private void check() {
        result = null;
        int mine = ++asked;
        if (reset) { step = Step.DECIDE; return; }                                       // nothing to check: the default is always allowed
        step = Step.CHECKING;
        hub.session().data.send(request("validate"), r -> {
            if (mine != asked) return;
            if (!r.availability().hasValue()) { why = Why.of(ui.say, r.availability(), r.error()); step = Step.FAILED; return; }
            result = r.value();
            step = Step.DECIDE;
        });
    }

    private void run() {
        step = Step.RUNNING;
        hub.session().data.send(request(reset ? "reset" : "apply"), r -> {
            if (!r.availability().hasValue()) { why = Why.of(ui.say, r.availability(), r.error()); step = Step.FAILED; return; }
            result = r.value();
            step = Step.DONE;
            hub.session().data.refreshAll();
            if (result.ok()) after.run();
        });
    }

    @Override
    public boolean cancel() { return step != Step.RUNNING; }

    @Override
    public boolean draw(Rect screen) {
        int w = Math.min(420, screen.w() - 16), text = w - 24, h = Math.min(24 + body(null, text) + 30, screen.h() - 16);
        Rect r = new Rect(screen.x() + (screen.w() - w) / 2, screen.y() + (screen.h() - h) / 2, w, h);
        ui.panel(new Rect(r.x() - 1, r.y() - 1, r.w() + 2, r.h() + 2), Theme.SHADOW, Theme.SHADOW);
        ui.panel(r, Theme.PANEL, Theme.OFF);
        ui.line(ui.say.t(reset ? "set.reset" : "set.apply.title"), new Rect(r.x() + 12, r.y() + 8, text, 10), Theme.INK, 0, true);
        Rect in = ui.beginScroll(new Rect(r.x() + 12, r.y() + 24, text, h - 54), scroll);
        ui.endScroll(in.y() + body(in, text - (scroll.needed() ? 6 : 0)));
        int y = r.bottom() - 24, right = r.right() - 12;
        boolean open = true, good = refused(scope) == null && (reset || result != null && result.ok());
        if (step == Step.DECIDE || step == Step.CHECKING) {
            String s = ui.say.t(reset ? "set.reset.go" : "set.apply");
            int bw = ui.buttonWidth(s);
            if (ui.button(new Rect(right - bw, y, bw, Ui.BUTTON), s, Ui.Look.PRIMARY, step == Step.DECIDE && good)) run();
            right -= bw + 6;
        }
        if (step == Step.FAILED || step == Step.DONE && !result.ok()) {
            String s = ui.say.t("again");
            int bw = ui.buttonWidth(s);
            if (ui.button(new Rect(right - bw, y, bw, Ui.BUTTON), s)) check();
            right -= bw + 6;
        }
        if (step != Step.RUNNING) {
            String s = ui.say.t(step == Step.DONE || step == Step.FAILED ? "act.close" : "act.cancel");
            int bw = ui.buttonWidth(s);
            if (ui.button(new Rect(right - bw, y, bw, Ui.BUTTON), s)) open = false;
        }
        return open;
    }

    /** Measures when {@code r} is null, draws otherwise; both ways returns the height. */
    private int body(Rect r, int w) {
        boolean on = r != null;
        int x = on ? r.x() : 0, top = on ? r.y() : 0, y = 0;
        if (step == Step.FAILED) {
            if (on) { ui.icon(Icon.BAD, x, top + 1, Theme.RED_TEXT); ui.para(why.title(), x + 12, top, w - 12, Theme.INK); }
            y += ui.paraHeight(why.title(), w - 12) + 3;
            return y + (on ? ui.para(why.detail(), x + 12, top + y, w - 12, Theme.MUTED) : ui.paraHeight(why.detail(), w - 12)) + 4;
        }
        if (step == Step.DONE || step == Step.RUNNING) {
            boolean ok = step == Step.RUNNING || result.ok();
            String s = ui.say.t(step == Step.RUNNING ? "act.running" : ok ? "set.done." + scope : "set.refused");
            if (on && step == Step.DONE) ui.icon(ok ? Icon.CHECK : Icon.BAD, x, top + y + 1, ok ? Theme.MINT : Theme.RED_TEXT);
            y += (on ? ui.para(s, x + 12, top + y, w - 12, Theme.INK) : ui.paraHeight(s, w - 12)) + 6;
        } else {
            for (String how : new String[] {SESSION, PERSISTENT}) {
                String no = refused(how), more = no != null ? no : ui.say.t("set.scope." + how + ".more");
                Rect b = new Rect(x, top + y - 2, w, 12 + ui.paraHeight(more, w - 14) + 4);
                boolean chosen = how.equals(scope);
                if (on) {
                    if (no == null && !chosen && ui.hot(b)) ui.fill(b, Theme.RAISED);
                    ui.icon(chosen ? Icon.OK : Icon.NONE, x + 2, top + y + 1, no != null ? Theme.OFF : chosen ? Theme.INK : Theme.MUTED);
                    ui.text(ui.say.t("set.scope." + how), x + 14, top + y, no != null ? Theme.OFF : Theme.INK);
                    ui.para(more, x + 14, top + y + 11, w - 14, Theme.FAINT);
                    if (no == null && ui.area("scope:" + how, b) && !chosen) { scope = how; check(); }
                }
                y += b.h() + 1;
            }
            y += 6;
        }
        if (result != null && !result.ok() && ("dependency".equals(result.errorCode()) || "too_many".equals(result.errorCode()) || result.items().isEmpty()))
            y += wrong(on, error(result.errorCode(), result.detail(), null), x, top + y, w) + 4;
        for (Change c : changes) {
            SettingInfo s = c.setting;
            SettingsResult.Item item = null;
            if (result != null) for (SettingsResult.Item k : result.items()) if (k.key().equals(s.key())) item = k;
            String old = Values.said(ui.say, ui.num, s, s.pending() != null ? s.pending() : s.value()), now = Values.said(ui.say, ui.num, s, reset ? s.defaultValue() : c.value);
            if (on) {
                ui.line(Values.name(ui.say, s), new Rect(x, top + y, w, 10), Theme.INK);
                int k = x + 10 + ui.text(ui.fit(old, w / 2 - 20), x + 10, top + y + 11, Theme.FAINT);
                ui.icon(Icon.OPEN, k + 6, top + y + 12, Theme.FAINT);
                ui.line(now, new Rect(k + 16, top + y + 11, x + w - k - 16, 10), Theme.INK);
            }
            y += 23;
            if (item != null && item.errorCode() != null && !"batch_refused".equals(item.errorCode()))
                y += wrong(on, error(item.errorCode(), item.detail(), s), x + 10, top + y, w - 10);
            else if (s.restartOnly()) {
                String t = ui.say.t("set.restart");
                if (on) ui.icon(Icon.AGAIN, x + 10, top + y, Theme.AMBER);
                y += on ? ui.para(t, x + 21, top + y, w - 21, Theme.MUTED) : ui.paraHeight(t, w - 21);
            }
            y += 5;
        }
        if (step == Step.CHECKING) { if (on) ui.text(ui.say.t("set.checking"), x, top + y, Theme.FAINT); y += 12; }
        return y + 2;
    }

    private int wrong(boolean on, String s, int x, int y, int w) {
        if (!on) return ui.paraHeight(s, w - 11);
        ui.icon(Icon.BAD, x, y + 1, Theme.RED_TEXT);
        return ui.para(s, x + 11, y, w - 11, Theme.RED_TEXT);
    }

    private String error(String code, String detail, SettingInfo s) {
        if ("out_of_range".equals(code) && s != null) return ui.say.t("set.bad.range", s.min(), s.max());
        if ("scope_unsupported".equals(code)) code += "." + scope;
        String known = ui.say.or("set.error." + code, "");
        if (known.isEmpty()) return code + (detail == null || detail.isEmpty() ? "" : ": " + detail);
        return detail == null || detail.isEmpty() || "conflict".equals(code) ? known : known + " " + net.nestworld.inspector.gui.logic.Said.of(ui.say, detail);
    }
}
