package net.nestworld.inspector.gui.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Rows of the same kind. Columns say how narrow they may get and from which table width they are shown at all, so one
 * definition serves a small window and a large one. Only visible rows are drawn.
 */
public final class Table<T> {
    /** @param bar 0..1 drawn as a thin bar under the text, NaN for none */
    public record Cell(String text, int colour, Icon icon, int iconColour, double bar) {
        public static Cell of(String s) { return new Cell(s, Theme.INK, null, 0, Double.NaN); }
        public static Cell of(String s, int colour) { return new Cell(s, colour, null, 0, Double.NaN); }
        public static Cell quiet(String s) { return new Cell(s, Theme.MUTED, null, 0, Double.NaN); }
        public Cell with(Icon i, int col) { return new Cell(text, colour, i, col, bar); }
        public Cell with(net.nestworld.inspector.sdk.model.Health h) { return with(Icon.of(h), Theme.of(h)); }
        public Cell with(double share) { return new Cell(text, colour, icon, iconColour, share); }
    }

    /** Draws a cell by itself. */
    public interface Painter<T> { void paint(Ui ui, Rect cell, T row); }

    private record Column<T>(String key, int min, int weight, boolean right, int from, Object sort, Function<T, Cell> cell, Painter<T> painter) {}

    private static final int ROW_HEAD = 18;
    private final List<Column<T>> columns = new ArrayList<>();
    private final Scroll scroll = new Scroll();
    private Object sort;
    private boolean down = true;
    private int selected = -1;
    private Object selectedKey;
    private Function<T, Object> identity = t -> t;
    private Function<T, String> section;

    /** Text column that takes what is left. */
    public Table<T> text(String key, int min, int weight, Object sort, Function<T, Cell> cell) {
        columns.add(new Column<>(key, min, weight, false, 0, sort, cell, null));
        return this;
    }

    public Table<T> number(String key, int width, Object sort, Function<T, Cell> cell) { return number(key, width, 0, sort, cell); }

    /** @param from table width from which the column is shown */
    public Table<T> number(String key, int width, int from, Object sort, Function<T, Cell> cell) {
        columns.add(new Column<>(key, width, 0, true, from, sort, cell, null));
        return this;
    }

    public Table<T> textFrom(int from, String key, int min, int weight, Object sort, Function<T, Cell> cell) {
        columns.add(new Column<>(key, min, weight, false, from, sort, cell, null));
        return this;
    }

    public Table<T> drawn(int from, String key, int min, int weight, Painter<T> painter) {
        columns.add(new Column<>(key, min, weight, false, from, null, null, painter));
        return this;
    }

    /** What makes a row the same row after an update. */
    public Table<T> by(Function<T, Object> id) { identity = id; return this; }

    /** Rows with the same words here stand under one heading; the rows must come in that order. Null: no headings. */
    public Table<T> sections(Function<T, String> words) { section = words; return this; }

    public Table<T> sorted(Object by, boolean descending) { sort = by; down = descending; return this; }

    public Object sort() { return sort; }
    public boolean descending() { return down; }
    public Object selectedKey() { return selectedKey; }
    public void select(Object key) { selectedKey = key; }
    public void top() { scroll.to(0); }

    public T selected(List<T> rows) {
        if (selectedKey == null) return null;
        for (T t : rows) if (selectedKey.equals(identity.apply(t))) return t;
        return null;
    }

    /** The chosen row; when there is none yet, the first one, so that the details beside a list are never empty. */
    public T shown(List<T> rows) {
        T t = selected(rows);
        if (t == null && !rows.isEmpty()) { t = rows.get(0); selectedKey = identity.apply(t); }
        return t;
    }

    /** @return the row that was chosen in this frame, or null */
    public T draw(Ui ui, Rect r, String name, List<T> rows) {
        List<Column<T>> shown = new ArrayList<>();
        int fixed = 0, weights = 0;
        for (Column<T> k : columns) if (r.w() >= k.from) { shown.add(k); fixed += k.min; weights += k.weight; }
        while (fixed + 8 * shown.size() > r.w()) {                               // too narrow: what is needed least goes first
            Column<T> least = null;
            for (Column<T> k : shown) if (k.from > 0 && (least == null || k.from >= least.from)) least = k;
            if (least == null) break;
            shown.remove(least);
            fixed -= least.min;
            weights -= least.weight;
        }
        int free = Math.max(0, r.w() - 8 - fixed - 8 * (shown.size() - 1)), n = shown.size();
        int[] x = new int[n], w = new int[n];
        int at = r.x() + 4;
        for (int i = 0; i < n; i++) {
            Column<T> k = shown.get(i);
            w[i] = k.min + (weights == 0 ? 0 : free * k.weight / weights);
            x[i] = at;
            at += w[i] + 8;
        }
        for (int i = 0; i < n; i++) {
            Column<T> k = shown.get(i);
            Rect h = new Rect(x[i], r.y(), w[i], 12);
            boolean on = k.sort != null && k.sort.equals(sort);
            String s = ui.say.t(k.key);
            if (k.sort != null) {
                boolean hot = ui.hot(h);
                int col = on || hot ? Theme.INK : Theme.FAINT, tw = Math.min(w[i] - (on ? 9 : 0), ui.width(s));
                Rect words = k.right ? new Rect(h.right() - tw, h.y(), tw, h.h()) : new Rect(h.x(), h.y(), tw, h.h());
                ui.line(s, words, col);
                if (on) ui.icon(down ? Icon.DOWN : Icon.UP, k.right ? words.x() - 9 : words.right() + 2, h.y() + 5, Theme.RED);
                if (ui.pressed(h)) {
                    if (on) down = !down; else { sort = k.sort; down = k.right; }          // names from A, numbers from the largest
                    scroll.to(0);
                    ui.host.click();
                }
            } else {
                ui.line(s, h, Theme.FAINT, k.right ? 2 : 0, false);
            }
        }
        ui.fill(r.x(), r.y() + 13, r.w(), 1, Theme.EDGE);
        Rect body = r.dropTop(14);
        boolean keys = ui.focused(name, body);
        T chosen = null;
        int[] top = new int[rows.size()];                                        // where each row stands
        String[] head = section == null ? null : new String[rows.size()];
        int tall = 0;
        String last = null;
        for (int i = 0; i < top.length; i++) {
            if (head != null) {
                String s = section.apply(rows.get(i));
                if (!s.equals(last)) { head[i] = last = s; tall += i == 0 ? ROW_HEAD - 4 : ROW_HEAD; }
            }
            top[i] = tall;
            tall += Ui.ROW;
        }
        selected = -1;
        for (int i = 0; i < rows.size(); i++) if (selectedKey != null && selectedKey.equals(identity.apply(rows.get(i)))) { selected = i; break; }
        if (keys && !rows.isEmpty()) {
            int to = selected;
            if (ui.key(Keys.DOWN)) to = Math.min(rows.size() - 1, selected + 1);
            if (ui.key(Keys.UP)) to = Math.max(0, selected - 1);
            if (to != selected) {
                selected = to;
                chosen = rows.get(to);
                selectedKey = identity.apply(chosen);
                scroll.reveal(top[to] - (head != null && head[to] != null ? ROW_HEAD : 0), top[to] + Ui.ROW);
            }
        }
        Rect in = ui.beginScroll(body, scroll);
        for (int i = 0; i < rows.size(); i++) {
            int y = in.y() + top[i];
            if (!ui.visible(y - ROW_HEAD, Ui.ROW + ROW_HEAD)) continue;
            T t = rows.get(i);
            if (head != null && head[i] != null) ui.line(head[i], new Rect(r.x() + 4, y - 12, in.w() - 8, 10), Theme.FAINT);
            Rect line = new Rect(r.x(), y, in.w(), Ui.ROW);
            boolean hot = ui.hot(line);
            if (i == selected) { ui.fill(line, Theme.RED_DEEP); ui.fill(line.x(), y, 2, Ui.ROW, Theme.RED); }
            else if (hot) ui.fill(line, Theme.RAISED);
            for (int c = 0; c < n; c++) {
                Rect cell = new Rect(x[c], y, Math.min(w[c], in.right() - x[c] - 2), Ui.ROW);
                if (shown.get(c).painter != null) { shown.get(c).painter.paint(ui, cell, t); continue; }
                Cell v = shown.get(c).cell.apply(t);
                if (v == null) continue;
                if (v.icon != null) {
                    ui.icon(v.icon, cell.x(), y + (Ui.ROW - v.icon.h()) / 2, v.iconColour);
                    cell = cell.dropLeft(v.icon.w() + 4);
                }
                ui.line(v.text, cell, v.colour, shown.get(c).right ? 2 : 0, false);
                if (!Double.isNaN(v.bar)) ui.bar(new Rect(cell.x(), y + Ui.ROW - 2, cell.w(), 1), v.bar, Theme.MUTED);
            }
            if (ui.pressed(line)) {
                selected = i;
                selectedKey = identity.apply(t);
                chosen = t;
                ui.host.click();
            }
        }
        ui.endScroll(in.y() + tall);
        return chosen;
    }
}
