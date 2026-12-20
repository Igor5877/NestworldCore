package net.nestworld.compat.cucumber;

import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.nestworld.compat.cucumber.gate.GateState;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * CUCUMBER-TAGS-001. Cucumber 7.0.16 resolves the output of cucumber:shaped_tag / shapeless_tag recipes through
 * TagMapper.getItemForTag, which (a) on a miss rewrites config/cucumber-tags.json with a plain FileWriter from whatever
 * thread asked — KubeJS parallel recipe filters and Netty packet encoding included — so two writers interleave and corrupt
 * the file (reproduced byte-exactly in the unit tests); (b) on a cold start answers from tags that are not bound yet, so a
 * recipe caches an empty result and KubeJS output filters miss it; (c) keeps a shared HashMap mutated from those threads.
 * This addon keeps the mod's choice rules (Almost Unified → config → Forge tag with modTagPriorities) but resolves each
 * recipe against the tags of its own reload generation and gives the file one owner that writes atomically.
 */
@Mod(NestworldCompatCucumber.MODID)
public final class NestworldCompatCucumber {
    public static final String MODID = "nestworld_compat_cucumber";
    /** Own logger: Coordinator (which links Cucumber classes) is loaded only when the gate is ACTIVE. */
    private static final Logger LOG = LogManager.getLogger("nestworld-compat-cucumber");

    public NestworldCompatCucumber() {
        LOG.info("[nestworld-compat-cucumber] 0.1.0 mode={} reason={} cucumber={} kubejs={} almostunified={} applied={}",
                GateState.mode, GateState.reason, version("cucumber"), version("kubejs"), version("almostunified"), GateState.APPLIED.keySet());
        MinecraftForge.EVENT_BUS.addListener(this::onCommands);
        if (!GateState.active) return;
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, (AddReloadListenerEvent e) -> Coordinator.onReloadStart(e));
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, (OnDatapackSyncEvent e) ->
                Coordinator.onSync(e.getPlayerList().getServer().getRecipeManager(), e.getPlayer() == null));
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e) -> {
            Coordinator.onSync(e.getServer().getRecipeManager(), false);
            Coordinator.flush("server-started");
        });
        MinecraftForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> {
            Coordinator.flush("server-stopped");
            int left = Coordinator.unsavedCount();
            Coordinator.LOG.info("[nestworld-compat-cucumber] stop: unsaved decisions left = {}{}", left,
                    left == 0 ? "" : " (NOT written: see the save errors above)");
            Coordinator.LOG.info("[nestworld-compat-cucumber] final {}", Coordinator.status().replace('\n', ' '));
        });
    }

    private static String version(String modId) {
        return ModList.get().getModContainerById(modId).map(c -> c.getModInfo().getVersion().toString()).orElse("absent");
    }

    private void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("nwcompatcucumber").requires(s -> s.hasPermission(2))
                .then(Commands.literal("status").executes(c -> {
                    String st = GateState.active ? Coordinator.status()
                            : "nestworld-compat-cucumber 0.1.0 | gate " + GateState.mode + " — " + GateState.reason + " (Cucumber code runs unchanged)";
                    c.getSource().sendSuccess(() -> Component.literal(st), false);
                    return 1;
                })));
    }
}
