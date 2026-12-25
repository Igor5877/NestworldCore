package net.nestworld.inspector.gui.game;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.gui.ui.Canvas;
import net.nestworld.inspector.gui.ui.Rect;
import org.joml.Matrix4f;

/**
 * Draws the panel with the game's own font. One canvas pixel is a whole number of screen pixels, whatever GUI scale the
 * player uses, so letters stay sharp. Texts are held back until something is drawn over them: a page then costs a few
 * draw calls and not one per word.
 */
@OnlyIn(Dist.CLIENT)
final class GameCanvas implements Canvas {
    private static final Style BOLD = Style.EMPTY.withBold(true);

    private record Line(FormattedCharSequence text, float x, float y, float right, float bottom, int argb, float scale) {}

    private final Minecraft mc = Minecraft.getInstance();
    private final Pictures pictures;
    private final ArrayDeque<Rect> clips = new ArrayDeque<>();
    private final List<Line> lines = new ArrayList<>();
    private float left, top, right, bottom;
    private GuiGraphics g;
    private Matrix4f at;
    private int scale;
    private boolean dirty;

    GameCanvas(Pictures pictures) { this.pictures = pictures; }

    void begin(GuiGraphics g, int scale) {
        this.g = g;
        this.scale = scale;
        g.flush();
        float k = (float) (scale / mc.getWindow().getGuiScale());
        at = new Matrix4f(g.pose().last().pose()).scale(k, k, 1);
        clips.clear();
        lines.clear();
        dirty = false;
    }

    /** Also after a failure in the middle of a page: nothing of the panel's state stays behind. */
    void end() {
        write();
        if (!clips.isEmpty()) RenderSystem.disableScissor();
        clips.clear();
        g = null;
    }

    @Override
    public void fill(int x, int y, int w, int h, int argb) {
        if (w <= 0 || h <= 0 || argb >>> 24 == 0) return;
        if (covers(x, y, x + w, y + h)) texts();
        VertexConsumer q = g.bufferSource().getBuffer(RenderType.gui());
        q.vertex(at, x, y, 0).color(argb).endVertex();
        q.vertex(at, x, y + h, 0).color(argb).endVertex();
        q.vertex(at, x + w, y + h, 0).color(argb).endVertex();
        q.vertex(at, x + w, y, 0).color(argb).endVertex();
        dirty = true;
    }

    /** True when a text that waits lies under this: it has to be drawn first. */
    private boolean covers(float x0, float y0, float x1, float y1) {
        if (lines.isEmpty() || x0 >= right || x1 <= left || y0 >= bottom || y1 <= top) return false;
        for (int i = lines.size() - 1; i >= 0; i--) {
            Line l = lines.get(i);
            if (x0 < l.right && x1 > l.x && y0 < l.bottom && y1 > l.y) return true;
        }
        return false;
    }

    /** Colour codes in a text of the server are shown and not obeyed. */
    private static FormattedCharSequence words(String s, boolean bold) { return FormattedCharSequence.forward(s, bold ? BOLD : Style.EMPTY); }

    @Override
    public int width(String s, boolean bold) { return mc.font.width(words(s, bold)); }

    @Override
    public void text(String s, float x, float y, int argb, float k, boolean bold) {
        if (s.isEmpty() || argb >>> 24 < 4) return;                       // the font takes an almost clear colour for a solid one
        FormattedCharSequence t = words(s, bold);
        Line l = new Line(t, x, y, x + mc.font.width(t) * k, y + (GLYPH + 1) * k, argb, k);
        if (lines.isEmpty()) { left = l.x; top = l.y; right = l.right; bottom = l.bottom; }
        else {
            left = Math.min(left, l.x);
            top = Math.min(top, l.y);
            right = Math.max(right, l.right);
            bottom = Math.max(bottom, l.bottom);
        }
        lines.add(l);
    }

    @Override
    public float crisp(float k) { return Math.max(1, Math.round(k * scale)) / (float) scale; }

    private void texts() {
        for (Line l : lines) {
            boolean plain = l.scale == 1;
            Matrix4f m = plain ? at : new Matrix4f(at).translate(l.x, l.y, 0).scale(l.scale, l.scale, 1);
            mc.font.drawInBatch(l.text, plain ? l.x : 0, plain ? l.y : 0, l.argb, false, m, g.bufferSource(), Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
            dirty = true;
        }
        lines.clear();
    }

    private void write() {
        texts();
        if (dirty) g.flush();
        dirty = false;
    }

    @Override
    public void clip(Rect r) {
        write();
        clips.push(r);
        scissor(r);
    }

    @Override
    public void unclip() {
        write();
        clips.pop();
        if (clips.isEmpty()) RenderSystem.disableScissor(); else scissor(clips.peek());
    }

    /** The screen counts from below, the panel from above. */
    private void scissor(Rect r) {
        RenderSystem.enableScissor(r.x() * scale, mc.getWindow().getHeight() - r.bottom() * scale, Math.max(0, r.w() * scale), Math.max(0, r.h() * scale));
    }

    @Override
    public void image(String key, int x, int y, int w, int h) {
        Pictures.Picture p = pictures.get(key);
        if (p == null || w <= 0 || h <= 0) return;
        write();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1, 1, 1, 1);
        g.pose().pushPose();
        g.pose().last().pose().set(at);
        g.blit(p.id(), x, y, w, h, 0, 0, p.w(), p.h(), p.w(), p.h());
        g.pose().popPose();
        RenderSystem.disableBlend();
    }
}
