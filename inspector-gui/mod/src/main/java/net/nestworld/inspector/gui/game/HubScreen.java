package net.nestworld.inspector.gui.game;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.client.ClientInspector;
import net.nestworld.inspector.gui.Hub;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/** The window between the game and the panel: hands over the mouse and the keys, and lets the panel draw. */
@OnlyIn(Dist.CLIENT)
final class HubScreen extends Screen {
    private static final Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private final Screen parent;
    private final Hub hub;
    private final GameHost host;
    private final GameCanvas canvas;
    private RuntimeException broken;

    HubScreen(Screen parent, Hub hub, GameHost host) {
        super(Component.translatable("nestworld_inspector.title"));
        this.parent = parent;
        this.hub = hub;
        this.host = host;
        canvas = new GameCanvas(host.pictures);
    }

    @Override public boolean isPauseScreen() { return false; }

    // ------------------------------------------------------------------ drawing

    /** From the window's own coordinates to the canvas. */
    private double canvasX(double windowX) { return windowX * minecraft.getWindow().getWidth() / Math.max(1, minecraft.getWindow().getScreenWidth()) / host.scale(); }
    private double canvasY(double windowY) { return windowY * minecraft.getWindow().getHeight() / Math.max(1, minecraft.getWindow().getScreenHeight()) / host.scale(); }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderBackground(g);
        if (broken != null) { apology(g); return; }
        int s = host.scale();
        canvas.begin(g, s);
        try {
            hub.draw(canvas, minecraft.getWindow().getWidth() / s, minecraft.getWindow().getHeight() / s, canvasX(minecraft.mouseHandler.xpos()), canvasY(minecraft.mouseHandler.ypos()));
        } catch (RuntimeException e) {
            // a fault of the panel must not take the player's game with it
            LOG.error("[nestworld_inspector] the panel failed on page {}", hub.tab(), e);
            broken = e;
        } finally {
            canvas.end();
        }
    }

    private void apology(GuiGraphics g) {
        List<FormattedCharSequence> l = font.split(Component.translatable("nestworld_inspector.gui.broken", String.valueOf(broken)), Math.min(360, width - 40));
        int y = height / 2 - l.size() * 5;
        for (FormattedCharSequence s : l) {
            g.drawString(font, s, (width - font.width(s)) / 2, y, 0xFFFFFFFF, false);
            y += 11;
        }
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        hub.ui.mouseDown(canvasX(minecraft.mouseHandler.xpos()), canvasY(minecraft.mouseHandler.ypos()), button);
        return true;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        hub.ui.mouseUp(button);
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double by) {
        hub.ui.wheel(by);
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (broken != null || !hub.escape()) onClose();
            return true;
        }
        if (!hub.ui.typing() && !hub.dialogOpen() && ClientInspector.OPEN.matches(key, scan)) {
            onClose();
            return true;
        }
        hub.ui.keyDown(key, mods);
        return true;
    }

    @Override
    public boolean charTyped(char ch, int mods) {
        hub.ui.type(ch);
        return true;
    }

    // ------------------------------------------------------------------ closing

    @Override
    public void onClose() { minecraft.setScreen(parent); }

    /** However the screen was closed: the streams end, what the player chose stays for the next time. */
    @Override
    public void removed() {
        hub.rest();
        host.config.save();
    }
}
