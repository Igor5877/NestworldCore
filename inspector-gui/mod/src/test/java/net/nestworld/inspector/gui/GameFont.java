package net.nestworld.inspector.gui;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * The game's own bitmap font, read from the client resources on the test class path: text gets exactly the widths it
 * has in the game. Without those resources (a build outside ForgeGradle) every letter is 6 pixels wide.
 */
final class GameFont {
    record Glyph(BufferedImage sheet, int x, int y, int w, int h, int width, int ascent, float scale) {}

    private static GameFont shared;
    private final Map<Integer, Glyph> glyphs = new HashMap<>();
    final boolean real;

    static synchronized GameFont get() { return shared == null ? shared = new GameFont() : shared; }

    @SuppressWarnings("unchecked")
    private GameFont() {
        boolean ok = false;
        try (InputStream in = GameFont.class.getResourceAsStream("/assets/minecraft/font/include/default.json")) {
            if (in != null) {
                Map<String, Object> root = (Map<String, Object>) TinyJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                for (Object o : (List<Object>) root.get("providers")) load((Map<String, Object>) o);
                ok = !glyphs.isEmpty();
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        real = ok;
    }

    @SuppressWarnings("unchecked")
    private void load(Map<String, Object> p) throws IOException {
        if (!"bitmap".equals(p.get("type"))) return;
        String file = ((String) p.get("file")).substring("minecraft:".length());
        BufferedImage img;
        try (InputStream in = GameFont.class.getResourceAsStream("/assets/minecraft/textures/" + file)) {
            if (in == null) return;
            img = ImageIO.read(in);
        }
        List<Object> rows = (List<Object>) p.get("chars");
        int height = p.get("height") == null ? 8 : ((Number) p.get("height")).intValue(), ascent = ((Number) p.get("ascent")).intValue();
        int columns = ((String) rows.get(0)).codePointCount(0, ((String) rows.get(0)).length());
        int cw = img.getWidth() / columns, ch = img.getHeight() / rows.size();
        float scale = (float) height / ch;
        for (int r = 0; r < rows.size(); r++) {
            int[] cps = ((String) rows.get(r)).codePoints().toArray();
            for (int c = 0; c < cps.length; c++) {
                if (cps[c] == 0 || glyphs.containsKey(cps[c])) continue;
                int w = cw;
                scan:
                for (; w > 0; w--) for (int y = 0; y < ch; y++) if ((img.getRGB(c * cw + w - 1, r * ch + y) >>> 24) != 0) break scan;
                glyphs.put(cps[c], new Glyph(img, c * cw, r * ch, cw, ch, (int) (0.5 + w * scale) + 1, ascent, scale));
            }
        }
    }

    Glyph glyph(int cp) { return glyphs.get(cp); }

    int width(String s, boolean bold) {
        int[] w = {0};
        s.codePoints().forEach(cp -> w[0] += advance(cp) + (bold ? 1 : 0));
        return w[0];
    }

    int advance(int cp) {
        if (cp == ' ') return 4;
        Glyph g = glyphs.get(cp);
        return g == null ? 6 : g.width;
    }
}
