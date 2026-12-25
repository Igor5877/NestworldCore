package net.nestworld.inspector.gui.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.nestworld.inspector.gui.Host;
import net.nestworld.inspector.sdk.model.Health;

/**
 * The panel's widgets. They are drawn and asked in one call ({@code if (ui.button(...)) ...}), so a page is one method
 * and nothing has to be kept in step with what is on the screen. Input is collected between two frames and handed out
 * while drawing; a layer in front (dialog, open list) takes it away from everything behind.
 */
public final class Ui {
    public enum Look { PLAIN, PRIMARY, QUIET, DANGER }

    public static final int LINE = 10, ROW = 14, BUTTON = 16, GAP = 6;
    private static final int POPUP = 9;

    public final Host host;
    public final Say say;
    public final Num num;
    private Canvas c;
    private Rect screen = Rect.EMPTY;
    private long now;

    private double mx = -1, my = -1, px, py, wheel;
    private int press = -1;
    private boolean twice, held, released;
    private long pressAt;
    private Object grab;
    private final List<int[]> keys = new ArrayList<>();
    private final StringBuilder typed = new StringBuilder();

    private int layer, top;
    private boolean modal;
    private final ArrayList<Rect> clips = new ArrayList<>();
    private final ArrayList<Open> scrolls = new ArrayList<>();

    private String focus, wanted;
    private boolean ring, reveal, typing;
    private final List<String> order = new ArrayList<>();
    private final Map<String, Integer> seen = new HashMap<>();

    private Popup popup;
    private String chosenId;
    private int chosen;
    private Popup hints;
    private boolean hinting;
    private String hintFor, hintsOff;
    private int hint;
    /** Where the suggestions stand: what lies behind them must not be hit. */
    private Rect shield;
    private String tip;
    private Rect tipAt;
    private boolean pointing;

    private final Map<String, Integer> widths = new HashMap<>();
    private final Map<String, List<String>> wraps = new LinkedHashMap<>(256, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<String>> e) { return size() > 1200; }
    };

    private record Open(Rect view, Scroll scroll, int top) {}

    private static final class Popup {
        String id;
        Rect anchor;
        List<String> names;
        int mark;
        final Scroll scroll = new Scroll();
        boolean fresh = true;
    }

    public Ui(Host host) {
        this.host = host;
        say = new Say(host);
        num = new Num(say);
    }

    // ------------------------------------------------------------------ frame

    /** @param dialog true while a dialog is drawn in front: the page behind gets no input */
    public void begin(Canvas canvas, int w, int h, double mouseX, double mouseY, boolean dialog) {
        c = canvas;
        screen = new Rect(0, 0, w, h);
        now = host.now();
        mx = mouseX;
        my = mouseY;
        modal = dialog;
        layer = 0;
        top = popup != null ? POPUP : modal ? 1 : 0;
        clips.clear();
        scrolls.clear();
        order.clear();
        seen.clear();
        tip = null;
        typing = false;
        pointing = false;
        hinting = false;
        if (widths.size() > 6000) widths.clear();
    }

    /** Draws what belongs in front of everything and forgets the input of this frame. */
    public void end() {
        if (popup != null) {
            layer = POPUP;
            drawPopup();
        }
        shield = null;
        if (hinting && popup == null) drawHints(); else hints = null;
        if (top == 0 || top == 1) {
            boolean back = key(Keys.TAB, true);
            if (back || key(Keys.TAB, false)) moveFocus(back ? -1 : 1);
        }
        if (tip != null && grab == null) drawTip();
        if (press >= 0) { focus = null; ring = false; }
        press = -1;
        if (released) { grab = null; held = false; released = false; }
        wheel = 0;
        keys.clear();
        typed.setLength(0);
    }

    private void moveFocus(int by) {
        if (order.isEmpty()) return;
        int i = order.indexOf(focus);
        focus = order.get(i < 0 ? (by > 0 ? 0 : order.size() - 1) : Math.floorMod(i + by, order.size()));
        ring = true;
        reveal = true;
    }

    /** Between two openings of the panel: no list stays open, no key waits, and the font may be another one. */
    public void rest() {
        popup = hints = null;
        focus = wanted = null;
        ring = reveal = held = released = false;
        press = -1;
        wheel = 0;
        grab = null;
        keys.clear();
        typed.setLength(0);
        widths.clear();
        wraps.clear();
    }

    /** Everything drawn until {@link #front} with 0 belongs to this layer. */
    public void front(int n) { layer = n; }

    public Canvas canvas() { return c; }
    public Rect screen() { return screen; }
    public long now() { return now; }
    public double mouseX() { return mx; }
    public double mouseY() { return my; }

    // ------------------------------------------------------------------ input from the game

    public void mouseDown(double x, double y, int button) {
        px = x;
        py = y;
        press = button;
        long t = host.now();
        twice = button == 0 && t - pressAt < 350;
        pressAt = t;
        if (button == 0) { held = true; released = false; }
    }

    public void mouseUp(int button) { if (button == 0) released = true; }
    public void wheel(double by) { wheel += by; }
    public void keyDown(int key, int mods) { if (keys.size() < 64) keys.add(new int[] {key, mods}); }
    public void type(char ch) { if (typed.length() < 256) typed.append(ch); }

    /** True while a text field has the caret: letters then belong to it. */
    public boolean typing() { return focus != null && focus.startsWith("f:"); }

    /** Closes the front-most small thing; false when there was none. */
    public boolean escape() {
        if (popup != null) { popup = null; return true; }
        if (hints != null) { hintsOff = hints.id + hints.names; hints = null; return true; }
        if (focus != null) { boolean text = typing(); focus = null; ring = false; return text; }
        return false;
    }

    // ------------------------------------------------------------------ asking about input

    private boolean inClip(double x, double y) { return clips.isEmpty() || clips.get(clips.size() - 1).contains(x, y); }

    public boolean hot(Rect r) { return layer == top && grab == null && r.contains(mx, my) && inClip(mx, my) && (shield == null || !shield.contains(mx, my)); }

    /** A left press inside {@code r}; handed out once. */
    public boolean pressed(Rect r) { return pressed(r, 0); }

    public boolean pressed(Rect r, int button) {
        if (press != button || layer != top || !r.contains(px, py) || !inClip(px, py) || shield != null && shield.contains(px, py)) return false;
        press = -1;
        return true;
    }

    public boolean doublePressed() { return twice; }

    /** Starts a drag when pressed inside {@code r}, then stays true until the button is released. */
    public boolean dragging(Object owner, Rect r) {
        if (grab == null && pressed(r)) grab = owner;
        return owner.equals(grab) && held;
    }

    /** True in the frame in which this owner's drag ends. */
    public boolean dropped(Object owner) { return owner.equals(grab) && released; }

    public double wheelIn(Rect r) {
        if (wheel == 0 || layer != top || !r.contains(mx, my) || !inClip(mx, my) || shield != null && shield.contains(mx, my)) return 0;
        double w = wheel;
        wheel = 0;
        return w;
    }

    public boolean key(int code) { return key(code, false); }

    public boolean key(int code, boolean shift) {
        for (int i = 0; i < keys.size(); i++) {
            int[] k = keys.get(i);
            if (k[0] == code && Keys.shift(k[1]) == shift && !Keys.control(k[1])) { keys.remove(i); return true; }
        }
        return false;
    }

    public boolean control(int code) {
        for (int i = 0; i < keys.size(); i++) {
            int[] k = keys.get(i);
            if (k[0] == code && Keys.control(k[1])) { keys.remove(i); return true; }
        }
        return false;
    }

    private String id(String base) {
        int n = seen.merge(base, 1, Integer::sum);
        return n == 1 ? base : base + "#" + n;
    }

    private boolean focusable(String id, Rect r) {
        if (layer != top) return false;
        order.add(id);
        if (id.equals(wanted)) { focus = id; wanted = null; }
        boolean f = id.equals(focus);
        if (f && reveal) {
            reveal = false;
            if (!scrolls.isEmpty()) {
                Open o = scrolls.get(scrolls.size() - 1);
                o.scroll.reveal(r.y() - o.top - 4, r.bottom() - o.top + 4);
            }
        }
        return f;
    }

    private boolean enter() { return key(Keys.ENTER) || key(Keys.KP_ENTER) || key(Keys.SPACE); }

    private void ring(boolean focused, Rect r) {
        if (focused && ring) outline(new Rect(r.x() - 1, r.y() - 1, r.w() + 2, r.h() + 2), Theme.INK);
    }

    /** Lets a page or a self-drawn row take part in keyboard control; true when it was chosen. */
    public boolean area(String name, Rect r) {
        String id = id("a:" + name);
        boolean f = focusable(id, r);
        if (hot(r)) pointing = true;
        boolean go = pressed(r) || f && enter();
        ring(f, r);
        if (go) { focus = id; host.click(); }
        return go;
    }

    /** Keyboard focus of a list or a map, without a click sound. */
    public boolean focused(String name, Rect r) {
        String id = id("a:" + name);
        boolean f = focusable(id, r);
        if (layer == top && press == 0 && r.contains(px, py) && inClip(px, py) && (shield == null || !shield.contains(px, py))) { focus = id; f = true; }
        ring(f, r);
        return f;
    }

    // ------------------------------------------------------------------ shapes and text

    public void fill(int x, int y, int w, int h, int col) { if (w > 0 && h > 0) c.fill(x, y, w, h, col); }
    public void fill(Rect r, int col) { fill(r.x(), r.y(), r.w(), r.h(), col); }

    /** A filled shape with the corner pixels cut, the mod's one shape. */
    public void box(Rect r, int col) {
        if (r.w() < 3 || r.h() < 3) { fill(r, col); return; }
        c.fill(r.x() + 1, r.y(), r.w() - 2, r.h(), col);
        c.fill(r.x(), r.y() + 1, 1, r.h() - 2, col);
        c.fill(r.right() - 1, r.y() + 1, 1, r.h() - 2, col);
    }

    public void panel(Rect r, int fill, int edge) {
        box(r, edge);
        box(r.inset(1), fill);
    }

    public void outline(Rect r, int col) {
        if (r.w() < 3 || r.h() < 3) return;
        fill(r.x() + 1, r.y(), r.w() - 2, 1, col);
        fill(r.x() + 1, r.bottom() - 1, r.w() - 2, 1, col);
        fill(r.x(), r.y() + 1, 1, r.h() - 2, col);
        fill(r.right() - 1, r.y() + 1, 1, r.h() - 2, col);
    }

    public void icon(Icon i, int x, int y, int col) { i.draw(c, x, y, col); }

    public void clip(Rect r) {
        Rect k = clips.isEmpty() ? r.intersect(screen) : r.intersect(clips.get(clips.size() - 1));
        clips.add(k);
        c.clip(k);
    }

    public void unclip() {
        clips.remove(clips.size() - 1);
        c.unclip();
    }

    public int width(String s) { return width(s, false); }

    public int width(String s, boolean bold) {
        if (s == null || s.isEmpty()) return 0;
        return widths.computeIfAbsent(bold ? "\u0001" + s : s, k -> c.width(s, bold));
    }

    public int text(String s, int x, int y, int col) {
        if (s == null || s.isEmpty()) return 0;
        c.text(s, x, y, col, 1, false);
        return width(s);
    }

    public int bold(String s, int x, int y, int col) {
        if (s == null || s.isEmpty()) return 0;
        c.text(s, x, y, col, 1, true);
        return width(s, true);
    }

    /** One line inside {@code r}, vertically centred, shortened when it does not fit (the tooltip then has all of it). */
    public void line(String s, Rect r, int col) { line(s, r, col, 0, false); }
    public void lineRight(String s, Rect r, int col) { line(s, r, col, 2, false); }

    /** @param align 0 left, 1 middle, 2 right */
    public void line(String s, Rect r, int col, int align, boolean bold) {
        if (s == null || s.isEmpty() || r.w() <= 0) return;
        int w = width(s, bold);
        String shown = s;
        if (w > r.w()) {
            shown = fit(s, r.w(), bold);
            w = width(shown, bold);
            tip(r, s);
        }
        int x = align == 0 ? r.x() : align == 1 ? r.x() + (r.w() - w) / 2 : r.right() - w;
        c.text(shown, x, r.y() + (r.h() - Canvas.GLYPH + 1) / 2, col, 1, bold);
    }

    public String fit(String s, int w) { return fit(s, w, false); }

    public String fit(String s, int w, boolean bold) {
        if (width(s, bold) <= w) return s;
        int dots = width("…", bold), lo = 0, hi = s.length();
        if (dots > w) return "";
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (c.width(s.substring(0, mid), bold) + dots <= w) lo = mid; else hi = mid - 1;
        }
        return s.substring(0, lo).stripTrailing() + "…";
    }

    public List<String> wrap(String s, int w) {
        if (s == null || s.isEmpty()) return List.of();
        int width = Math.max(20, w);
        return wraps.computeIfAbsent(width + "|" + s, k -> split(s, width));
    }

    private List<String> split(String s, int w) {
        List<String> out = new ArrayList<>();
        for (String para : s.split("\n", -1)) {
            StringBuilder line = new StringBuilder();
            int used = 0, space = width(" ");
            for (String word : para.split(" ")) {
                int ww = width(word);
                while (ww > w) {                                     // an id or a path longer than the line
                    if (line.length() > 0) { out.add(line.toString()); line.setLength(0); used = 0; }
                    int n = word.length();
                    while (n > 1 && c.width(word.substring(0, n), false) > w) n--;
                    out.add(word.substring(0, n));
                    word = word.substring(n);
                    ww = width(word);
                }
                if (line.length() > 0 && used + space + ww > w) { out.add(line.toString()); line.setLength(0); used = 0; }
                if (line.length() > 0) { line.append(' '); used += space; }
                line.append(word);
                used += ww;
            }
            out.add(line.toString());
        }
        return List.copyOf(out);
    }

    /** Wrapped text; returns the height it took. */
    public int para(String s, int x, int y, int w, int col) {
        int i = 0;
        for (String l : wrap(s, w)) {
            if (!l.isEmpty()) c.text(l, x, y + i * LINE, col, 1, false);
            i++;
        }
        return i * LINE;
    }

    public int paraHeight(String s, int w) { return wrap(s, w).size() * LINE; }

    /** Large text; returns its width. */
    public int large(String s, int x, int y, int col, float scale, boolean bold) {
        float k = c.crisp(scale);
        c.text(s, x, y, col, k, bold);
        return Math.round(width(s, bold) * k);
    }

    public int largeWidth(String s, float scale, boolean bold) { return Math.round(width(s, bold) * c.crisp(scale)); }
    public int largeHeight(float scale) { return Math.round(Canvas.GLYPH * c.crisp(scale)); }

    // ------------------------------------------------------------------ tooltip

    public void tip(Rect r, String s) {
        if (s != null && !s.isEmpty() && hot(r)) { tip = s; tipAt = r; }
    }

    private void drawTip() {
        int max = Math.min(260, screen.w() - 20);
        List<String> l = wrap(tip, max);
        int w = 0;
        for (String s : l) w = Math.max(w, width(s));
        int h = l.size() * LINE + 7, x = (int) mx + 8, y = (int) my + 12;
        if (x + w + 10 > screen.w() - 2) x = Math.max(2, screen.w() - w - 12);
        if (y + h > screen.h() - 2) y = Math.max(2, Math.min((int) my, tipAt.y()) - h - 3);
        Rect r = new Rect(x, y, w + 10, h);
        panel(r, Theme.RAISED, Theme.OFF);
        for (int i = 0; i < l.size(); i++) text(l.get(i), x + 5, y + 4 + i * LINE, Theme.INK);
    }

    // ------------------------------------------------------------------ buttons

    public int buttonWidth(String label) { return width(label) + 14; }
    public int buttonWidth(Icon i, String label) { return width(label) + 14 + i.w() + (label.isEmpty() ? 0 : 4); }

    public boolean button(Rect r, String label) { return button(r, null, label, Look.PLAIN, true, false); }
    public boolean button(Rect r, String label, Look look, boolean enabled) { return button(r, null, label, look, enabled, false); }

    public boolean button(Rect r, Icon icon, String label, Look look, boolean enabled, boolean selected) {
        String id = id("b:" + (icon == null ? "" : icon.name()) + label);
        boolean f = enabled && focusable(id, r), hot = enabled && hot(r);
        int fill, ink = enabled ? Theme.INK : Theme.OFF, edge = Theme.EDGE;
        switch (look) {
            case PRIMARY -> { fill = !enabled ? Theme.RED_DEEP : hot ? Theme.RED_HOVER : 0xFFD93036; edge = fill; }
            case DANGER -> { fill = hot ? 0xFF5A2229 : Theme.RED_DEEP; edge = enabled ? Theme.RED : Theme.EDGE; }
            case QUIET -> { fill = hot ? Theme.HOVER : 0; edge = 0; ink = !enabled ? Theme.OFF : hot || selected ? Theme.INK : Theme.MUTED; }
            default -> { fill = hot ? Theme.HOVER : Theme.RAISED; edge = hot ? Theme.OFF : Theme.EDGE; }
        }
        if (selected) { fill = Theme.RED_DEEP; edge = Theme.RED; }
        if ((edge >>> 24) != 0) box(r, edge);
        if ((fill >>> 24) != 0) box((edge >>> 24) != 0 ? r.inset(1) : r, fill);
        int iw = icon == null ? 0 : icon.w() + (label.isEmpty() ? 0 : 4), room = r.w() - 6 - iw;
        String shown = fit(label, room);
        if (shown.length() < label.length()) tip(r, label);
        int w = iw + width(shown), x = r.x() + (r.w() - w + 1) / 2;
        if (icon != null) icon(icon, x, r.y() + (r.h() - icon.h()) / 2, ink);
        if (!shown.isEmpty()) c.text(shown, x + iw, r.y() + (r.h() - Canvas.GLYPH + 1) / 2, ink, 1, false);
        ring(f, r);
        if (hot) pointing = true;
        boolean go = enabled && (pressed(r) || f && enter());
        if (go) { focus = id; host.click(); }
        return go;
    }

    /** A small square button that is only an icon; the words are its tooltip. */
    public boolean iconButton(Rect r, Icon icon, String words, boolean enabled) {
        boolean go = button(r, icon, "", Look.QUIET, enabled, false);
        tip(r, words);
        return go;
    }

    /** A switch with its label at the right; returns the new state. */
    public boolean toggle(Rect r, String label, boolean on, boolean enabled) {
        String id = id("t:" + label);
        boolean f = enabled && focusable(id, r), hot = enabled && hot(r);
        Rect k = new Rect(r.x(), r.y() + (r.h() - 9) / 2, 17, 9);
        box(k, on ? enabled ? Theme.RED : Theme.RED_DEEP : hot ? Theme.OFF : Theme.EDGE);
        box(new Rect(on ? k.right() - 8 : k.x() + 1, k.y() + 1, 7, 7), enabled ? Theme.INK : Theme.OFF);
        line(label, r.dropLeft(22), !enabled ? Theme.OFF : hot ? Theme.INK : Theme.MUTED);
        ring(f, r);
        if (hot) pointing = true;
        if (enabled && (pressed(r) || f && enter())) { focus = id; host.click(); return !on; }
        return on;
    }

    /** Words that lead somewhere: underlined, brighter under the mouse. */
    public boolean link(int x, int y, String s, int maxWidth) {
        String shown = fit(s, maxWidth);
        Rect r = new Rect(x, y - 1, width(shown), LINE + 1);
        String id = id("l:" + s);
        boolean f = focusable(id, r), hot = hot(r);
        text(shown, x, y, hot ? Theme.INK : Theme.MUTED);
        fill(x, y + 9, r.w(), 1, hot ? Theme.RED : Theme.OFF);
        if (shown.length() < s.length()) tip(r, s);
        ring(f, r);
        if (hot) pointing = true;
        boolean go = pressed(r) || f && enter();
        if (go) { focus = id; host.click(); }
        return go;
    }

    /** One of a few choices, side by side; returns the chosen index. */
    public int tabs(Flow f, List<String> labels, int current) {
        int out = current;
        for (int i = 0; i < labels.size(); i++) {
            Rect r = f.take(buttonWidth(labels.get(i)));
            if (button(r, null, labels.get(i), Look.QUIET, true, i == current)) out = i;
        }
        return out;
    }

    // ------------------------------------------------------------------ list of choices

    /** A closed list showing the current choice; opens a list in front of the page. */
    public <T> T select(Rect r, String name, List<T> options, T current, Function<T, String> words) {
        String id = id("s:" + name);
        boolean f = focusable(id, r), hot = hot(r), open = popup != null && popup.id.equals(id);
        box(r, hot || open ? Theme.OFF : Theme.EDGE);
        box(r.inset(1), hot || open ? Theme.HOVER : Theme.RAISED);
        line(current == null ? Num.NONE : words.apply(current), new Rect(r.x() + 6, r.y(), r.w() - 20, r.h()), Theme.INK);
        icon(Icon.DOWN, r.right() - 12, r.y() + (r.h() - 3) / 2, Theme.MUTED);
        ring(f, r);
        if (hot) { pointing = true; if (!name.isEmpty()) tip(r, name); }
        if (!options.isEmpty() && (pressed(r) || f && (enter() || key(Keys.DOWN)))) {
            focus = id;
            host.click();
            popup = new Popup();
            popup.id = id;
            popup.anchor = r;
            popup.names = new ArrayList<>();
            for (T o : options) popup.names.add(words.apply(o));
            popup.mark = Math.max(0, options.indexOf(current));
        }
        if (id.equals(chosenId)) {
            int i = chosen;
            chosenId = null;
            if (i >= 0 && i < options.size()) return options.get(i);
        }
        return current;
    }

    /** Is any list open in front of the page? */
    public boolean listOpen() { return popup != null; }

    private void drawPopup() {
        Popup p = popup;
        int w = p.anchor.w();
        for (String s : p.names) w = Math.max(w, width(s) + 18);
        w = Math.min(w, screen.w() - 8);
        int below = screen.h() - p.anchor.bottom() - 4, above = p.anchor.y() - 4, want = p.names.size() * ROW + 4;
        boolean up = want > below && above > below;
        int h = Math.min(want, Math.max(ROW * 2 + 4, up ? above : below));
        int x = Math.max(4, Math.min(p.anchor.x(), screen.w() - w - 4));
        Rect r = new Rect(x, up ? p.anchor.y() - h - 1 : p.anchor.bottom() + 1, w, h);
        panel(r, Theme.RAISED, Theme.OFF);
        if (key(Keys.DOWN)) { p.mark = Math.min(p.names.size() - 1, p.mark + 1); p.scroll.reveal(p.mark * ROW, p.mark * ROW + ROW); }
        if (key(Keys.UP)) { p.mark = Math.max(0, p.mark - 1); p.scroll.reveal(p.mark * ROW, p.mark * ROW + ROW); }
        Rect in = beginScroll(r.inset(2), p.scroll);
        if (p.fresh) {
            p.fresh = false;
            p.scroll.fit(p.names.size() * ROW, r.h() - 4);
            p.scroll.reveal(p.mark * ROW - ROW, p.mark * ROW + 2 * ROW);
        }
        int hit = -1;
        for (int i = 0; i < p.names.size(); i++) {
            Rect o = new Rect(in.x(), in.y() + i * ROW, in.w(), ROW);
            boolean hot = hot(o);
            if (hot && Math.abs(wheel) == 0) p.mark = i;
            if (i == p.mark) fill(o, hot ? Theme.HOVER : Theme.EDGE);
            line(p.names.get(i), o.inset(5, 0), i == p.mark ? Theme.INK : Theme.MUTED);
            if (pressed(o)) hit = i;
        }
        endScroll(in.y() + p.names.size() * ROW);
        if (enter()) hit = p.mark;
        if (hit >= 0) {
            chosenId = p.id;
            chosen = hit;
            popup = null;
            host.click();
        } else if (press >= 0) {
            popup = null;                                            // pressed beside the list
            press = -1;
        }
    }

    // ------------------------------------------------------------------ text field

    /** Puts the caret into the field with this name when it is drawn next. */
    public void focusField(String name) { wanted = "f:" + name; }

    public boolean fieldFocused(String name) { return ("f:" + name).equals(focus); }

    /** @return true when Enter was pressed in the field */
    public boolean field(Rect r, String name, Field t, String hint) {
        String id = id("f:" + name);
        boolean f = focusable(id, r), hot = hot(r), sent = false;
        box(r, f ? Theme.MUTED : hot ? Theme.OFF : Theme.EDGE);
        box(r.inset(1), Theme.WELL);
        Rect in = r.inset(5, 1);
        String s = t.text();
        if (pressed(r)) {
            focus = id;
            f = true;
            ring = false;
            t.caret(at(t, in, px), false);
            grab = id;
        } else if (id.equals(grab) && held) {
            t.caret(at(t, in, mx), true);
        }
        if (f && layer == top) {
            typing = true;
            boolean choosing = hints != null && hints.id.equals(id) && hints.mark >= 0;          // Enter then takes the suggestion
            if (!choosing && (key(Keys.ENTER) || key(Keys.KP_ENTER))) sent = true;
            for (int i = 0; i < keys.size(); ) {
                int[] k = keys.get(i);
                if (t.key(k[0], k[1], host::paste, host::copy)) keys.remove(i); else i++;
            }
            if (typed.length() > 0) { t.insert(typed.toString()); typed.setLength(0); }
            s = t.text();
        }
        // keep the caret inside the visible part
        t.from = Math.min(t.from, t.caret());
        while (t.from < t.caret() && width(s.substring(t.from, t.caret())) > in.w() - 3) t.from++;
        clip(in);
        int y = in.y() + (in.h() - Canvas.GLYPH + 1) / 2;
        if (s.isEmpty() && hint != null) c.text(fit(hint, in.w()), in.x(), y, Theme.FAINT, 1, false);
        if (f && t.selectionStart() != t.selectionEnd()) {
            int from = Math.max(t.from, t.selectionStart());
            fill(in.x() + width(s.substring(t.from, from)), y - 1, width(s.substring(from, Math.max(from, t.selectionEnd()))), 10, 0xFF4A3038);
        }
        if (!s.isEmpty()) c.text(s.substring(t.from), in.x(), y, Theme.INK, 1, false);
        if (f && (now / 500) % 2 == 0) fill(in.x() + width(s.substring(t.from, t.caret())), y - 1, 1, 10, Theme.INK);
        unclip();
        if (f && ring) ring(true, r);
        return sent;
    }

    /**
     * Suggestions under the field that has the caret; call it after {@link #field} with the same place and name. The
     * field keeps the keyboard: arrows choose, Tab takes the first one, Enter the chosen one.
     *
     * @return index of the suggestion taken, or -1
     */
    public int suggest(Rect r, String name, List<String> names) {
        String id = "f:" + name;
        if (id.equals(hintFor)) {
            hintFor = null;
            if (hint < names.size()) return hint;
        }
        if (layer != top || !id.equals(focus) || names.isEmpty() || (id + names).equals(hintsOff)) return -1;
        if (hints == null || !hints.id.equals(id) || !hints.names.equals(names)) {
            hints = new Popup();
            hints.id = id;
            hints.names = names;
            hints.mark = -1;
        }
        hints.anchor = r;
        hinting = true;
        return -1;
    }

    private void drawHints() {
        Popup p = hints;
        int w = Math.min(p.anchor.w(), 60), rows = Math.min(7, p.names.size());
        for (String s : p.names.subList(0, Math.min(60, p.names.size()))) w = Math.max(w, width(s) + 18);
        w = Math.min(w, Math.min(300, screen.w() - 8));
        boolean up = p.anchor.bottom() + rows * ROW + 6 > screen.h();
        int h = rows * ROW + 4, x = Math.max(4, Math.min(p.anchor.x(), screen.w() - w - 4));
        Rect r = new Rect(x, up ? p.anchor.y() - h - 1 : p.anchor.bottom() + 1, w, h);
        panel(r, Theme.RAISED, Theme.OFF);
        int last = p.names.size() - 1;
        if (key(Keys.DOWN)) p.mark = p.mark >= last ? 0 : p.mark + 1; else if (key(Keys.UP)) p.mark = p.mark <= 0 ? last : p.mark - 1; else rows = 0;
        if (rows > 0) p.scroll.reveal(p.mark * ROW, p.mark * ROW + ROW);
        int hit = -1;
        Rect in = beginScroll(r.inset(2), p.scroll);
        for (int i = 0; i <= last; i++) {
            Rect o = new Rect(in.x(), in.y() + i * ROW, in.w(), ROW);
            if (!visible(o.y(), ROW)) continue;
            boolean hot = hot(o);
            if (hot) pointing = true;
            if (hot || i == p.mark) fill(o, hot ? Theme.HOVER : Theme.EDGE);
            line(p.names.get(i), o.inset(5, 0), hot || i == p.mark ? Theme.INK : Theme.MUTED);
            if (pressed(o)) hit = i;
        }
        endScroll(in.y() + p.names.size() * ROW);
        if (key(Keys.TAB, false)) hit = Math.max(0, p.mark);
        else if (p.mark >= 0 && (key(Keys.ENTER) || key(Keys.KP_ENTER))) hit = p.mark;
        if (hit >= 0) { hintFor = p.id; hint = hit; host.click(); }
        if (press >= 0 && r.contains(px, py)) press = -1;
        shield = r;
    }

    private int at(Field t, Rect in, double x) {
        String s = t.text();
        int i = Math.min(t.from, s.length());
        double left = x - in.x();
        while (i < s.length() && width(s.substring(t.from, i + 1)) - width(s.substring(i, i + 1)) / 2.0 < left) i++;
        return i;
    }

    // ------------------------------------------------------------------ scrolling

    /** Starts a scrolled area; draw into the returned rectangle (it starts above the view when scrolled). */
    public Rect beginScroll(Rect view, Scroll s) {
        clip(view);
        int top = view.y() - s.offset();
        scrolls.add(new Open(view, s, top));
        return new Rect(view.x(), top, view.w() - (s.needed() ? 6 : 0), view.h());
    }

    /** @param bottom where the content ended */
    public void endScroll(int bottom) {
        Open o = scrolls.remove(scrolls.size() - 1);
        Scroll s = o.scroll;
        unclip();
        s.fit(bottom - o.top, o.view.h());
        if (!s.needed()) return;
        double w = wheelIn(o.view);
        if (w != 0) s.by((int) Math.round(-w * 28));
        if (layer == top && !typing() && hot(o.view)) {
            if (key(Keys.PAGE_DOWN)) s.by(o.view.h() - 20);
            if (key(Keys.PAGE_UP)) s.by(20 - o.view.h());
        }
        Rect bar = new Rect(o.view.right() - 4, o.view.y(), 4, o.view.h());
        boolean drag = dragging(s, bar);
        if (drag) s.toThumb((int) my - o.view.y() - s.thumb(bar.h()) / 2, bar.h());
        fill(bar.x() + 1, bar.y(), 2, bar.h(), Theme.GRID);
        fill(bar.x() + 1, bar.y() + s.thumbAt(bar.h()), 2, s.thumb(bar.h()), drag || hot(bar) ? Theme.MUTED : Theme.OFF);
    }

    /** Is any of this height inside the visible part? Rows far away need not be drawn. */
    public boolean visible(int y, int h) {
        Rect k = clips.isEmpty() ? screen : clips.get(clips.size() - 1);
        return y < k.bottom() && y + h > k.y();
    }

    // ------------------------------------------------------------------ small signs

    /** State as a shape and a colour. */
    public void mark(Health h, int x, int y) {
        icon(Icon.of(h), x, y, Theme.of(h));
    }

    /** A thin bar of a share 0..1; an unknown share is an empty track. */
    public void bar(Rect r, double share, int col) {
        fill(r, Theme.GRID);
        if (!Double.isNaN(share)) fill(r.x(), r.y(), Math.max(share > 0 ? 1 : 0, (int) Math.round(r.w() * Math.max(0, Math.min(1, share)))), r.h(), col);
    }

    public boolean pointing() { return pointing; }
}
