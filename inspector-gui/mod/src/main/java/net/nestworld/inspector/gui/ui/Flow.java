package net.nestworld.inspector.gui.ui;

/** Places things from left to right and starts a new row when the width is used up. */
public final class Flow {
    private final int left, right, height, gap;
    private int x, y;

    public Flow(int x, int y, int right, int height) { this(x, y, right, height, 4); }

    public Flow(int x, int y, int right, int height, int gap) {
        this.left = this.x = x;
        this.y = y;
        this.right = right;
        this.height = height;
        this.gap = gap;
    }

    public Rect take(int w) {
        int k = Math.min(w, right - left);
        if (x > left && x + k > right) next();
        Rect r = new Rect(x, y, k, height);
        x += k + gap;
        return r;
    }

    /** Everything left in this row, at least {@code min} wide. */
    public Rect rest(int min) {
        if (x > left && right - x < min) next();
        Rect r = new Rect(x, y, Math.max(0, right - x), height);
        x = right + gap;
        return r;
    }

    public void space(int w) { if (x > left) x += w; }

    public void next() {
        x = left;
        y += height + gap;
    }

    /** Below the last row that was used. */
    public int bottom() { return y + height; }
    public int x() { return x; }
    public int y() { return y; }
}
