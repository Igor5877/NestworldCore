package net.nestworld.inspector.gui.game;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.nestworld.inspector.gui.Hub;

/** The panel in the game: one for the whole run, so that it opens again where it was left. */
@OnlyIn(Dist.CLIENT)
public final class Panel {
    private Panel() {}

    private static GameHost host;
    private static Hub hub;

    /** From the mod's constructor. The SDK is not ready yet at this moment: the panel asks for it when it opens. */
    public static void init() {
        host = new GameHost();
        PanelConfig.register();
        ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class, () -> new ConfigScreenHandler.ConfigScreenFactory((mc, mods) -> screen(mods)));
        MinecraftForge.EVENT_BUS.addListener((ClientChatReceivedEvent.System e) -> host.hear(e));
        MinecraftForge.EVENT_BUS.addListener((RenderLevelStageEvent e) -> host.mark.render(e));
        MinecraftForge.EVENT_BUS.addListener((TickEvent.RenderTickEvent e) -> {
            if (e.phase != TickEvent.Phase.START) return;
            host.mark.newFrame();
            host.ground.newFrame();
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> host.forget());
    }

    private static Screen screen(Screen parent) {
        if (hub == null) hub = new Hub(host);
        return new HubScreen(parent, hub, host);
    }

    public static void open() { Minecraft.getInstance().setScreen(screen(null)); }

    public static boolean shown() { return Minecraft.getInstance().screen instanceof HubScreen; }
}
