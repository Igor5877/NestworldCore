package net.nestworld.inspector.gui.ui;

/** Integer rectangle in canvas pixels. {@code top/foot/left/tail} cut a strip off, {@code drop…} return what remains. */
public record Rect(int x, int y, int w, int h) {
    public static final Rect EMPTY = new Rect(0, 0, 0, 0);

    public int right() { return x + w; }
    public int bottom() { return y + h; }
    public boolean isEmpty() { return w <= 0 || h <= 0; }
    public boolean contains(double px, double py) { return px >= x && px < x + w && py >= y && py < y + h; }

    public Rect inset(int d) { return inset(d, d); }
    public Rect inset(int dx, int dy) { return new Rect(x + dx, y + dy, Math.max(0, w - 2 * dx), Math.max(0, h - 2 * dy)); }

    public Rect top(int n) { return new Rect(x, y, w, Math.max(0, Math.min(n, h))); }
    public Rect dropTop(int n) { int k = Math.max(0, Math.min(n, h)); return new Rect(x, y + k, w, h - k); }
    public Rect foot(int n) { int k = Math.max(0, Math.min(n, h)); return new Rect(x, y + h - k, w, k); }
    public Rect dropFoot(int n) { return new Rect(x, y, w, h - Math.max(0, Math.min(n, h))); }
    public Rect left(int n) { return new Rect(x, y, Math.max(0, Math.min(n, w)), h); }
    public Rect dropLeft(int n) { int k = Math.max(0, Math.min(n, w)); return new Rect(x + k, y, w - k, h); }
    public Rect tail(int n) { int k = Math.max(0, Math.min(n, w)); return new Rect(x + w - k, y, k, h); }
    public Rect dropTail(int n) { return new Rect(x, y, w - Math.max(0, Math.min(n, w)), h); }

    public Rect intersect(Rect o) {
        int x0 = Math.max(x, o.x), y0 = Math.max(y, o.y), x1 = Math.min(right(), o.right()), y1 = Math.min(bottom(), o.bottom());
        return x1 <= x0 || y1 <= y0 ? new Rect(x0, y0, 0, 0) : new Rect(x0, y0, x1 - x0, y1 - y0);
    }
}
