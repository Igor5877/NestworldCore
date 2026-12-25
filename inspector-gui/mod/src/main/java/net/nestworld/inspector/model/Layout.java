package net.nestworld.inspector.model;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/** Pure layout of the inspector screen (tabs, content box), so it is tested at every GUI scale without rendering. */
public final class Layout {
    private Layout() {}

    public record Rect(int x, int y, int w, int h) {
        public boolean contains(double px, double py) { return px >= x && px < x + w && py >= y && py < y + h; }
        public int right() { return x + w; }
        public int bottom() { return y + h; }
    }

    public static final int MARGIN = 6, TAB_H = 20, TAB_GAP = 2, TAB_PAD = 8;

    /** Tab buttons left to right, wrapping to a new row when the screen is too narrow. */
    public static List<Rect> tabs(List<String> labels, int screenW, ToIntFunction<String> textWidth) {
        List<Rect> out = new ArrayList<>();
        int x = MARGIN, y = MARGIN, maxW = Math.max(40, screenW - 2 * MARGIN);
        for (String l : labels) {
            int w = Math.min(maxW, textWidth.applyAsInt(l) + 2 * TAB_PAD);
            if (x > MARGIN && x + w > MARGIN + maxW) {
                x = MARGIN;
                y += TAB_H + TAB_GAP;
            }
            out.add(new Rect(x, y, w, TAB_H));
            x += w + TAB_GAP;
        }
        return out;
    }

    /** Content area below the tabs, above a one-line status bar. */
    public static Rect content(List<Rect> tabs, int screenW, int screenH, int lineH) {
        int top = MARGIN;
        for (Rect r : tabs) top = Math.max(top, r.bottom());
        top += 4;
        int bottom = screenH - MARGIN - lineH - 2;
        return new Rect(MARGIN, top, Math.max(10, screenW - 2 * MARGIN), Math.max(10, bottom - top));
    }

    /** Splits {@code r} into {@code n} columns with {@code gap} pixels between them. */
    public static List<Rect> columns(Rect r, int n, int gap) {
        List<Rect> out = new ArrayList<>();
        int w = (r.w() - gap * (n - 1)) / Math.max(1, n);
        for (int i = 0; i < n; i++) out.add(new Rect(r.x() + i * (w + gap), r.y(), w, r.h()));
        return out;
    }

    /** First row index visible after scrolling, clamped so the last page stays full. */
    public static int clampScroll(int scroll, int rows, int visibleRows) {
        return Math.max(0, Math.min(scroll, Math.max(0, rows - visibleRows)));
    }
}
