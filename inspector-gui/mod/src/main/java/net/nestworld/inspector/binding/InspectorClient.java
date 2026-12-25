package net.nestworld.inspector.binding;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.nestworld.inspector.net.ClientChannel;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.commands.CommandDocs;
import net.nestworld.inspector.sdk.network.NetworkProvider;
import org.slf4j.Logger;

/**
 * Entry point of the SDK inside the game (SDK-owned; the GUI calls {@link #get()} and never builds packets or touches
 * threads). One {@link Inspector} per client JVM, backed by a {@link NetworkProvider} over the Forge channel; results
 * are delivered on the client thread ({@code Minecraft::execute}). Session changes (login, logout, dimension change,
 * op change) reset the SDK's caches automatically.
 *
 * <p>GUI developers working with the demo instead construct {@code Inspector.create(new DemoProvider(), ...)} and may
 * pass it to their screens the same way; nothing else changes.
 */
@OnlyIn(Dist.CLIENT)
public final class InspectorClient {
    private InspectorClient() {}

    private static final Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static Inspector inspector;
    private static NetworkProvider provider;
    private static ForgeCommandTree tree;

    /** The game's Inspector (network). Never null after the mod initialised on a client. */
    public static Inspector get() { return inspector; }

    /** Called once from the mod constructor on a CLIENT only (DistExecutor): wires the SDK to the game. */
    public static synchronized void init() {
        if (inspector != null) return;
        tree = new ForgeCommandTree();
        NetworkProvider.Options o = new NetworkProvider.Options();
        o.clientName = "nestworld-inspector-sdk/" + net.nestworld.inspector.sdk.SdkVersion.VERSION;
        o.commandTree = tree;
        o.commandSender = line -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.getConnection() == null) return false;
            mc.execute(() -> { if (mc.getConnection() != null) mc.getConnection().sendCommand(line); });   // normal path, signed by the game
            return true;
        };
        o.docs = bundledDocs();
        o.suggestionSource = new ForgeSuggestions();   // INS-021: server suggestions as the player (game's own path)
        // INS-014: content-addressed cache of synced knowledge files (only changed files are fetched next time)
        o.knowledgeCache = new net.nestworld.inspector.sdk.knowledge.DirectoryByteCache(
                Minecraft.getInstance().gameDirectory.toPath().resolve("nestworld-inspector").resolve("knowledge-cache"), 2L * 1024 * 1024);
        // o.knowledgeSync: wired to the Inspector v3 sections knowledge.index / knowledge.file once the v3 client
        // transport exists (INS-04); until then the SDK serves the built-in help offline (docs/KNOWLEDGE-PACKS.md)
        provider = new NetworkProvider(new ForgeTransport(), o);
        inspector = Inspector.create(provider, Minecraft.getInstance()::execute);
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn e) -> {
            Minecraft mc = Minecraft.getInstance();
            tree.reset();
            if (mc.isLocalServer()) { provider.onLeave(); return; }   // integrated server: no Core inspector in this JVM
            ServerData sd = mc.getCurrentServer();
            // opaque id only (never the address itself in any output)
            String id = sd == null ? "remote" : "server-" + Integer.toHexString(sd.ip.hashCode());
            provider.setPlayerName(e.getPlayer().getGameProfile().getName());
            provider.onJoin(id, e.getPlayer().level().dimension().location().toString(), ClientChannel.serverHasChannel());
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> { tree.reset(); provider.onLeave(); });
        MinecraftForge.EVENT_BUS.addListener((LevelEvent.Load e) -> {
            if (e.getLevel().isClientSide() && e.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel cl) {
                provider.onWorldChange(cl.dimension().location().toString());
            }
        });
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent e) -> { if (e.phase == TickEvent.Phase.END) tree.tick(); });
        LOG.info("[nestworld_inspector] SDK {} ready (NetworkProvider over nestworld:inspect)", net.nestworld.inspector.sdk.SdkVersion.VERSION);
    }

    private static CommandDocs bundledDocs() {
        CommandDocs d = CommandDocs.bundledCore();
        if (d.all().isEmpty()) LOG.warn("[nestworld_inspector] no bundled NestWorld command documentation in this build");
        return d;
    }
}
