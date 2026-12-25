package net.nestworld.inspector.gui.ui;

/**
 * Everything the panel needs to draw. The game implements it over GuiGraphics, the tests over an image or a plain
 * recorder, so the pages contain no Minecraft class and can be checked without starting the game.
 */
public interface Canvas {
    /** Height of a line of text without spacing, at scale 1. */
    int GLYPH = 8;

    void fill(int x, int y, int w, int h, int argb);

    /** Width in canvas pixels at scale 1. */
    int width(String s, boolean bold);

    void text(String s, float x, float y, int argb, float scale, boolean bold);

    /** The nearest text scale whose font pixels are whole screen pixels, so that enlarged text stays sharp. */
    float crisp(float scale);

    /** Limits drawing to {@code r} (already intersected with the outer limit) until {@link #unclip}. */
    void clip(Rect r);

    void unclip();

    /** Draws an image prepared by {@link net.nestworld.inspector.gui.Host#image}. */
    void image(String key, int x, int y, int w, int h);
}
