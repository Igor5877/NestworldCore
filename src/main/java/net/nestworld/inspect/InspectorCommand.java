package net.nestworld.inspect;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;

/**
 * {@code /nestworld inspector [selftest | get <topic|query>]} (op 2, like every /nestworld command) and the Forge
 * lifecycle listeners of the inspector. {@code get} prints exactly the NBT a client receives (console/RCON check).
 */
public final class InspectorCommand {
    private InspectorCommand() {}

    private static volatile boolean listeners;

    /** Called from {@link InspectorChannel#init}. */
    static synchronized void registerListeners() {
        if (listeners) return;
        listeners = true;
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e) -> InspectorService.start(e.getServer()));
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> InspectorService.stop());
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent e) -> InspectorServer.onLogout(e.getEntity().getUUID()));
    }

    public static int status(CommandSourceStack src) {
        for (String line : InspectorService.status()) src.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }

    public static int get(CommandSourceStack src, String what) {
        InspectorService s = InspectorService.get();
        if (s == null) {
            src.sendFailure(Component.literal("inspector collector not running"));
            return 0;
        }
        CompoundTag d;
        try {
            if (InspectorProtocol.Q_ADDONS.equals(what)) {
                d = InspectorQueries.addons(src.getServer(), src.getPlayer(), src.hasPermission(4) ? 4 : 2);
            } else if (InspectorProtocol.Q_NEAR.equals(what)) {
                d = InspectorNear.collect(src.getPlayer(), InspectorNear.DEFAULT_RADIUS);
            } else {
                d = s.answerBlocking(what, new CompoundTag());
            }
        } catch (Exception e) {
            src.sendFailure(Component.literal("failed: " + e));
            return 0;
        }
        String text = d.toString();
        int bytes = InspectorQueries.nbtBytes(d);
        String shown = text.length() > 4000 ? text.substring(0, 4000) + "… (" + text.length() + " chars)" : text;
        src.sendSuccess(() -> Component.literal("[inspector " + what + ", " + bytes + " B NBT] " + shown), false);
        return 1;
    }

    public static int selfTest(CommandSourceStack src) {
        for (String line : InspectorTests.runAll()) src.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }
}
