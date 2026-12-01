package net.nestworld.compat.mekanism;

import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.fml.common.Mod;
import net.nestworld.compat.mekanism.glue.MekCompat;

/** nestworld-compat-mekanism: MEKANISM-REGISTRY-RACE-001 M-A, exact-version gated. /nwcompatmek stats|status|freq|problems; MEK-COST-001 frequency fast path (flag, default off) */
@Mod("nestworld_compat_mekanism")
public final class NestworldCompatMekanism {
    public NestworldCompatMekanism() {
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerStoppingEvent e) -> {
            if (!net.nestworld.compat.mekanism.glue.ForeignMixinPlugin.state.startsWith("ACTIVE")) return;
            MekCompat.LOG.info("[NW-MEK] MEK-FOREIGN at stop:\n{}", net.nestworld.compat.mekanism.foreign.ForeignGuard.report());
            MekCompat.LOG.info("[NW-MEK] MEK-FOREIGN first stacks at stop:\n{}", net.nestworld.compat.mekanism.foreign.ForeignGuard.firstStacks());
        });
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> e.getDispatcher().register(
                Commands.literal("nwcompatmek").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("stats").executes(c -> {
                            c.getSource().sendSuccess(() -> Component.literal(MekCompat.stats()), false);
                            return 1;
                        }))
                        .then(Commands.literal("status").executes(c -> {
                            c.getSource().sendSuccess(() -> Component.literal(MekCompat.status()), false);
                            return 1;
                        }))
                        .then(Commands.literal("freq").executes(c -> {
                            c.getSource().sendSuccess(() -> Component.literal(net.nestworld.compat.mekanism.glue.FreqStats.report()), false);
                            return 1;
                        }))
                        .then(Commands.literal("foreign").executes(c -> {
                                    String text = "state=" + net.nestworld.compat.mekanism.glue.ForeignMixinPlugin.state + "\n"
                                            + net.nestworld.compat.mekanism.foreign.ForeignGuard.report();
                                    c.getSource().sendSuccess(() -> Component.literal(text), false);
                                    return 1;
                                })
                                .then(Commands.literal("stacks").executes(c -> {
                                    String text = net.nestworld.compat.mekanism.foreign.ForeignGuard.firstStacks();
                                    MekCompat.LOG.info("[NW-MEK] MEK-FOREIGN first stacks:\n{}", text);
                                    c.getSource().sendSuccess(() -> Component.literal("written to the log (" + text.length() + " chars)"), false);
                                    return 1;
                                })))
                        .then(Commands.literal("problems").executes(c -> {
                            String text = MekCompat.problems().isEmpty() ? "(none)" : String.join("\n", MekCompat.problems());
                            c.getSource().sendSuccess(() -> Component.literal(text), false);
                            return 1;
                        }))));
    }
}
