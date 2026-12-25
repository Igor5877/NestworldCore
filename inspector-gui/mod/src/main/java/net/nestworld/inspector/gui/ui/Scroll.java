package net.nestworld.inspector.gui.ui;

/** Scroll position of one area in pixels; always kept inside the content that was drawn last. */
public final class Scroll {
    private int offset, content, view;

    public int offset() { return offset; }
    public int content() { return content; }
    public int view() { return view; }
    public boolean needed() { return content > view; }

    public void fit(int contentHeight, int viewHeight) {
        content = Math.max(0, contentHeight);
        view = Math.max(0, viewHeight);
        offset = Math.max(0, Math.min(offset, Math.max(0, content - view)));
    }

    public void by(int px) { to(offset + px); }

    public void to(int px) { offset = Math.max(0, Math.min(px, Math.max(0, content - view))); }

    /** Moves just enough to show {@code top..bottom} (content coordinates). */
    public void reveal(int top, int bottom) {
        if (top < offset) offset = Math.max(0, top);
        else if (bottom > offset + view) offset = Math.max(0, bottom - view);
    }

    public int thumb(int track) { return content <= 0 ? track : Math.max(8, (int) ((long) track * view / content)); }

    public int thumbAt(int track) {
        int room = content - view;
        return room <= 0 ? 0 : (int) ((long) (track - thumb(track)) * offset / room);
    }

    public void toThumb(int top, int track) {
        int free = track - thumb(track);
        to(free <= 0 ? 0 : (int) ((long) top * (content - view) / free));
    }
}
