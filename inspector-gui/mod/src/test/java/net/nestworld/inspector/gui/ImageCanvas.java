package net.nestworld.inspector.gui;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import net.nestworld.inspector.gui.ui.Canvas;
import net.nestworld.inspector.gui.ui.Rect;

/** Draws the panel into a picture with the game's font, and remembers every text for checks. */
final class ImageCanvas implements Canvas {
    record Text(String s, float x, float y, float w, float h, int argb, Rect clip) {}

    final int w, h, scale;
    final BufferedImage img;
    final List<Text> texts = new ArrayList<>();
    final Map<String, BufferedImage> images = new HashMap<>();
    int calls, deepest;
    private final Graphics2D g;
    private final ArrayDeque<Rect> clips = new ArrayDeque<>();
    private final GameFont font = GameFont.get();

    /** @param scale screen pixels per canvas pixel; 0 = only measure, no picture */
    ImageCanvas(int w, int h, int scale) {
        this.w = w;
        this.h = h;
        this.scale = scale;
        img = scale == 0 ? null : new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_ARGB);
        g = img == null ? null : img.createGraphics();
        if (g != null) {
            for (int y = 0; y < h; y += 16) for (int x = 0; x < w; x += 16) {              // something behind the panel
                g.setColor((x + y) % 32 == 0 ? new Color(0x4F7A3A) : new Color(0x5B8A44));
                g.fillRect(x * scale, y * scale, 16 * scale, 16 * scale);
            }
        }
    }

    @Override
    public void fill(int x, int y, int fw, int fh, int argb) {
        calls++;
        if (fw < 0 || fh < 0) throw new IllegalArgumentException("negative size " + fw + "x" + fh);
        if (g == null) return;
        g.setColor(new Color(argb, true));
        g.fillRect(x * scale, y * scale, fw * scale, fh * scale);
    }

    @Override public int width(String s, boolean bold) { return font.width(s, bold); }
    @Override public float crisp(float k) { return scale == 0 ? k : Math.max(1, Math.round(k * scale)) / (float) scale; }

    @Override
    public void text(String s, float x, float y, int argb, float k, boolean bold) {
        calls++;
        texts.add(new Text(s, x, y, font.width(s, bold) * k, GLYPH * k, argb, clips.isEmpty() ? new Rect(0, 0, w, h) : clips.peek()));
        if (g == null) return;
        float px = k * scale, at = x * scale;
        Color col = new Color(argb, true);
        for (int cp : s.codePoints().toArray()) {
            GameFont.Glyph gl = font.glyph(cp);
            if (gl != null) {
                for (int i = 0; i < (bold ? 2 : 1); i++) glyph(gl, at + i * px, y * scale, px, col);
            } else if (cp != ' ') {
                g.setColor(col);
                g.drawRect(Math.round(at), Math.round(y * scale), Math.round(4 * px), Math.round(7 * px));
            }
            at += (font.advance(cp) + (bold ? 1 : 0)) * px;
        }
    }

    private void glyph(GameFont.Glyph gl, float x, float y, float px, Color col) {
        float dot = gl.scale() * px, top = y + (7 - gl.ascent()) * px;
        for (int r = 0; r < gl.h(); r++) for (int c = 0; c < gl.w(); c++) {
            int a = gl.sheet().getRGB(gl.x() + c, gl.y() + r) >>> 24;
            if (a == 0) continue;
            g.setColor(new Color(col.getRed(), col.getGreen(), col.getBlue(), col.getAlpha() * a / 255));
            int x0 = Math.round(x + c * dot), y0 = Math.round(top + r * dot);
            g.fillRect(x0, y0, Math.max(1, Math.round(x + (c + 1) * dot) - x0), Math.max(1, Math.round(top + (r + 1) * dot) - y0));
        }
    }

    @Override
    public void clip(Rect r) {
        clips.push(r);
        deepest = Math.max(deepest, clips.size());
        if (g != null) g.setClip(r.x() * scale, r.y() * scale, r.w() * scale, r.h() * scale);
    }

    @Override
    public void unclip() {
        clips.pop();
        if (g == null) return;
        if (clips.isEmpty()) g.setClip(null);
        else { Rect r = clips.peek(); g.setClip(r.x() * scale, r.y() * scale, r.w() * scale, r.h() * scale); }
    }

    @Override
    public void image(String key, int x, int y, int iw, int ih) {
        BufferedImage b = images.get(key);
        if (g == null || b == null) return;
        g.setComposite(AlphaComposite.SrcOver);
        g.drawImage(b, x * scale, y * scale, iw * scale, ih * scale, null);
    }

    boolean balanced() { return clips.isEmpty(); }

    void save(File f) throws IOException {
        f.getParentFile().mkdirs();
        ImageIO.write(img, "png", f);
    }
}
