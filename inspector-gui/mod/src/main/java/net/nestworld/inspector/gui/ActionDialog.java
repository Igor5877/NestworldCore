package net.nestworld.inspector.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Said;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.api.ActionsApi;
import net.nestworld.inspector.sdk.model.ActionPreview;
import net.nestworld.inspector.sdk.model.ActionResult;
import net.nestworld.inspector.sdk.model.Confirmation;
import net.nestworld.inspector.sdk.model.Result;
import net.nestworld.inspector.sdk.model.RiskClass;
import net.nestworld.inspector.sdk.spi.Request;

/**
 * Everything that changes something goes through here: the source says what would happen, the user decides, and the
 * outcome is told as the source reported it. Only what the source calls harmless (reading, checking) runs without a
 * second question.
 */
final class ActionDialog implements Dialog {
    private enum Step { ASKING, DECIDE, RUNNING, DONE, FAILED }

    private final Hub hub;
    private final Ui ui;
    private final String title, verb, actionId, line;
    private final Map<String, String> parameters;
    private final Runnable after;
    private final Scroll scroll = new Scroll();
    private Step step = Step.ASKING;
    private ActionPreview preview;
    private ActionResult result;
    private Why why;
    private boolean understood;
    private int asked;
    private long sentAt;

    /** @param line a command line (then {@code actionId} is null) */
    ActionDialog(Hub hub, String title, String verb, String actionId, Map<String, String> parameters, String line, Runnable after) {
        this.hub = hub;
        ui = hub.ui;
        this.title = title;
        this.verb = verb;
        this.actionId = actionId;
        this.parameters = parameters == null ? Map.of() : new TreeMap<>(parameters);
        this.line = line;
        this.after = after;
        ask();
    }

    private void ask() {
        step = Step.ASKING;
        preview = null;
        int mine = ++asked;
        Request<ActionPreview> r = line != null ? new Request.CommandPreview(line) : new Request.ActionPreviewOf(actionId, parameters);
        hub.session().data.send(r, x -> { if (mine == asked) previewed(x); });
    }

    private void previewed(Result<ActionPreview> r) {
        if (!r.availability().hasValue()) { fail(r); return; }
        preview = r.value();
        step = Step.DECIDE;
        RiskClass k = preview.risk();
        if (preview.allowed() && preview.confirmationToken() == null && (k == RiskClass.READ || k == RiskClass.DIAGNOSTIC)) run();
    }

    /** What the game wrote after the command; null when this is not a command or its result is known. */
    private List<String> answer() {
        return line == null || step != Step.DONE || result.outcome() != ActionResult.Outcome.SENT_RESULT_UNKNOWN ? null : hub.host.chat(sentAt);
    }

    private void fail(Result<?> r) {
        why = Why.of(ui.say, r.availability(), r.error());
        step = Step.FAILED;
    }

    private void run() {
        step = Step.RUNNING;
        sentAt = hub.host.now();
        Confirmation c = preview.confirmationToken() == null ? Confirmation.none() : Confirmation.of(preview);
        Request<ActionResult> r = line != null ? new Request.CommandRun(line, c)
                : new Request.ActionRun(actionId, parameters, c, ActionsApi.newRequestId());
        hub.session().data.send(r, x -> {
            if (!x.availability().hasValue()) { fail(x); return; }
            result = x.value();
            step = Step.DONE;
            hub.session().data.refreshAll();
            if (after != null && result.ok()) after.run();
        });
    }

    @Override
    public boolean cancel() { return step != Step.RUNNING; }

    @Override
    public boolean draw(Rect screen) {
        List<String> said = answer();
        int w = Math.min(said == null || said.isEmpty() ? 380 : 540, screen.w() - 16), text = w - 24;
        List<String> effects = new ArrayList<>();
        if (preview != null) for (String s : preview.effects()) { String own = effect(s); if (!own.isEmpty()) effects.add(own); }
        int h = 24 + body(null, text, effects, said) + 30;
        h = Math.min(h, screen.h() - 16);
        Rect r = new Rect(screen.x() + (screen.w() - w) / 2, screen.y() + (screen.h() - h) / 2, w, h);
        ui.panel(new Rect(r.x() - 1, r.y() - 1, r.w() + 2, r.h() + 2), Theme.SHADOW, Theme.SHADOW);
        ui.panel(r, Theme.PANEL, Theme.OFF);
        ui.line(title, new Rect(r.x() + 12, r.y() + 8, text, 10), Theme.INK, 0, true);
        Rect view = new Rect(r.x() + 12, r.y() + 24, text, h - 54);
        Rect in = ui.beginScroll(view, scroll);
        ui.endScroll(in.y() + body(in, text - (scroll.needed() ? 6 : 0), effects, said));

        int y = r.bottom() - 24, right = r.right() - 12;
        boolean open = true;
        if (step == Step.DECIDE && preview.allowed()) {
            boolean expired = preview.expiresAtMillis() > 0 && hub.session().sourceNow() > preview.expiresAtMillis();
            RiskClass k = preview.risk();
            if (expired) {
                int bw = ui.buttonWidth(ui.say.t("act.again"));
                if (ui.button(new Rect(right - bw, y, bw, Ui.BUTTON), ui.say.t("act.again"), Ui.Look.PRIMARY, true)) ask();
                right -= bw + 6;
            } else {
                boolean hard = k == RiskClass.DESTRUCTIVE || k == RiskClass.DISRUPTIVE;
                int bw = ui.buttonWidth(verb);
                if (ui.button(new Rect(right - bw, y, bw, Ui.BUTTON), verb, hard ? Ui.Look.DANGER : Ui.Look.PRIMARY,
                        k != RiskClass.DESTRUCTIVE || understood)) run();
                right -= bw + 6;
            }
        }
        if (step == Step.FAILED && why.again() || step == Step.FAILED && preview == null) {
            int bw = ui.buttonWidth(ui.say.t("again"));
            if (ui.button(new Rect(right - bw, y, bw, Ui.BUTTON), ui.say.t("again"), Ui.Look.PLAIN, true)) ask();
            right -= bw + 6;
        }
        if (step != Step.RUNNING) {
            String s = ui.say.t(step == Step.DECIDE && preview.allowed() || step == Step.ASKING ? "act.cancel" : "act.close");
            int bw = ui.buttonWidth(s);
            if (ui.button(new Rect(right - bw, y, bw, Ui.BUTTON), s)) open = false;
        }
        if (said != null && !said.isEmpty()) {
            String s = ui.say.t("cmd.answer.copy");
            if (ui.button(new Rect(r.x() + 12, y, ui.buttonWidth(s), Ui.BUTTON), s, Ui.Look.QUIET, true)) hub.copy(String.join("\n", said));
        }
        return open;
    }

    /** Measures when {@code r} is null, draws otherwise; both ways returns the height. */
    private int body(Rect r, int w, List<String> effects, List<String> said) {
        int y = 0, x = r == null ? 0 : r.x(), top = r == null ? 0 : r.y();
        boolean on = r != null;
        switch (step) {
            case ASKING -> { if (on) ui.text(ui.say.t("act.asking"), x, top, Theme.MUTED); y += 12; }
            case RUNNING -> { if (on) ui.text(ui.say.t("act.running"), x, top, Theme.MUTED); y += 12; }
            case DECIDE -> {
                y = parameters(on, x, top, w);
                if (!preview.allowed()) {
                    String s = ui.say.t("act.refused");
                    if (on) { ui.icon(Icon.BAD, x, top + y + 1, Theme.RED_TEXT); ui.text(s, x + 11, top + y, Theme.INK); }
                    y += 13;
                    String why = ui.say.or("refusal." + preview.refusal(), preview.refusal() == null ? ui.say.t("why.silent") : preview.refusal());
                    y += on ? ui.para(why, x, top + y, w, Theme.MUTED) : ui.paraHeight(why, w);
                    break;
                }
                RiskClass k = preview.risk();
                if (on) {
                    ui.icon(Icon.of(k), x, top + y + 1, Theme.of(k));
                    ui.text(ui.say.t("risk." + k.name()), x + 12, top + y, Theme.INK);
                }
                y += 12;
                String more = ui.say.t("risk." + k.name() + ".more");
                y += (on ? ui.para(more, x + 12, top + y, w - 12, Theme.MUTED) : ui.paraHeight(more, w - 12)) + 6;
                if (!effects.isEmpty()) {
                    if (on) ui.text(ui.say.t("act.effects"), x, top + y, Theme.FAINT);
                    y += 12;
                    for (String s : effects) {
                        if (on) ui.fill(x + 2, top + y + 3, 2, 2, Theme.MUTED);
                        y += (on ? ui.para(s, x + 12, top + y, w - 12, Theme.INK) : ui.paraHeight(s, w - 12)) + 2;
                    }
                }
                if (k == RiskClass.DESTRUCTIVE) {
                    y += 4;
                    if (on) understood = ui.toggle(new Rect(x, top + y, w, 12), ui.say.t("act.understood"), understood, true);
                    y += 14;
                }
                if (preview.expiresAtMillis() > 0) {
                    long left = (preview.expiresAtMillis() - hub.session().sourceNow()) / 1000;
                    y += 4;
                    if (on) ui.line(left > 0 ? ui.say.t("act.expires", ui.num.span(left)) : ui.say.t("act.expired"), new Rect(x, top + y, w, 10), Theme.FAINT);
                    y += 12;
                }
            }
            case DONE -> {
                if (line != null) y = parameters(on, x, top, w);
                ActionResult.Outcome o = result.outcome();
                boolean good = result.ok() && o != ActionResult.Outcome.REFUSED;
                boolean harmless = preview != null && (preview.risk() == RiskClass.READ || preview.risk() == RiskClass.DIAGNOSTIC);
                String s = ui.say.t(said != null && !said.isEmpty() ? "cmd.answer" : !good ? "outcome.REFUSED"
                        : "outcome." + (o == ActionResult.Outcome.CONFIRMED && harmless ? ActionResult.Outcome.FINISHED : o).name());        // nothing was changed
                if (on) {
                    ui.icon(good ? Icon.CHECK : Icon.BAD, x, top + y + 1, good ? Theme.MINT : Theme.RED_TEXT);
                    y += ui.para(s, x + 12, top + y, w - 12, Theme.INK);
                } else y += ui.paraHeight(s, w - 12);
                y += 4;
                String reason = result.reason();
                if (said != null && !said.isEmpty()) {
                    int h = 6;
                    for (String l : said) h += ui.paraHeight(l, w - 12);
                    if (on) ui.panel(new Rect(x, top + y, w, h), Theme.WELL, Theme.EDGE);
                    int at = top + y + 4;
                    if (on) for (String l : said) at += ui.para(l, x + 6, at, w - 12, Theme.INK);
                    y += h + 2;
                }
                if (reason != null && !reason.isEmpty() && !reason.equals("ok") && o != ActionResult.Outcome.SENT_RESULT_UNKNOWN) {
                    String t = ui.say.or("result." + reason, Said.known(ui.say, reason));
                    y += (on ? ui.para(t, x + 12, top + y, w - 12, Theme.MUTED) : ui.paraHeight(t, w - 12)) + 2;
                }
                for (String[] p : new String[][] {{"act.before", result.oldState()}, {"act.now", result.newState()}}) {
                    if (p[1] == null || p[1].isEmpty()) continue;
                    if (on) {
                        ui.line(ui.say.t(p[0]), new Rect(x + 12, top + y, 60, 10), Theme.FAINT);
                        ui.line(state(p[1]), new Rect(x + 76, top + y, w - 76, 10), Theme.INK);
                    }
                    y += 12;
                }
            }
            case FAILED -> {
                if (on) { ui.icon(Icon.BAD, x, top + y + 1, Theme.RED_TEXT); y += ui.para(why.title(), x + 12, top + y, w - 12, Theme.INK); }
                else y += ui.paraHeight(why.title(), w - 12);
                y += 3;
                y += on ? ui.para(why.detail(), x + 12, top + y, w - 12, Theme.MUTED) : ui.paraHeight(why.detail(), w - 12);
            }
        }
        return y + 4;
    }

    /** What was and what is now. For a pin the server names the places it comes from: "none", "session", "world+session". */
    private String state(String code) {
        if (actionId == null || !actionId.startsWith("core.pin.")) return ui.say.or("state." + code, code);
        StringBuilder b = new StringBuilder();
        for (String k : code.split("[^a-zA-Z_]+")) {
            if (!ui.say.has("act.pin." + k)) return code;
            b.append(b.length() == 0 ? "" : ", ").append(ui.say.t("act.pin." + k));
        }
        return b.toString();
    }

    private int parameters(boolean on, int x, int top, int w) {
        int y = 0;
        for (Map.Entry<String, String> e : shownParameters().entrySet()) {
            if (e.getKey().equals("op")) continue;                               // add or remove: the title and the button say it in words
            if (on) {
                ui.line(ui.say.or("param." + e.getKey(), e.getKey()), new Rect(x, top + y, w / 3, 10), Theme.FAINT);
                ui.line(e.getValue(), new Rect(x + w / 3 + 6, top + y, w - w / 3 - 6, 10), Theme.INK);
            }
            y += 12;
        }
        return y == 0 ? 0 : y + 4;
    }

    /** The server describes a pin with one sentence, whether it is set or removed; removing does the opposite. */
    private String effect(String english) {
        String own = Said.known(ui.say, english);
        if (actionId == null || !actionId.startsWith("core.pin.") || !"remove".equals(parameters.get("op"))) return own;
        String gone = ui.say.t("act.unpin.effect");
        return own.replace(ui.say.t("said.pin.mod"), gone).replace(ui.say.t("said.pin.one"), gone);          // the demo puts its mark in front
    }

    private Map<String, String> shownParameters() { return line != null ? Map.of("command", "/" + (line.startsWith("/") ? line.substring(1) : line)) : parameters; }

    static List<String> risks() {
        List<String> l = new ArrayList<>();
        for (RiskClass k : RiskClass.values()) { l.add("risk." + k.name()); l.add("risk." + k.name() + ".more"); }
        return l;
    }
}
