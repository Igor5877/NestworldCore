package net.nestworld.inspect;

import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The Core's OPTIONAL Forge play channel {@code nestworld:inspect} (docs/contracts/InspectorProtocol.md "Channel").
 *
 * <pre>
 * InspectorChannel
 * Responsibility:
 *   Register the channel so that its absence on either side never blocks a connection, and move opaque frames.
 * Does:
 *   - accepts ANY remote channel version, "absent" and vanilla on both sides (predicate = always true): a client
 *     without the mod, a vanilla-handshake client, a client mod of another protocol version — all join; the
 *     protocol is negotiated in-band (hello/welcome);
 *   - C2S: frames above {@link InspectorProtocol#MAX_C2S_BYTES} are skipped in the decoder (never allocated);
 *     accepted frames are handed to {@link InspectorServer#onFrame} on MAIN;
 *   - S2C: {@link #send} from any thread (Connection.send is thread-safe; region threads already use it).
 * Does NOT:
 *   - check permissions or decide what to send (InspectorServer does, per request);
 *   - send anything to a player whose client did not announce the channel ({@link #present}).
 * Lifecycle:
 *   {@link #init} once from ForgeMod common setup. If the channel name is already taken in this JVM (a CLIENT that
 *   runs both this Core and the client mod: the mod registers first in its constructor), the Core's server side is
 *   disabled in that JVM and the reason is logged; a dedicated server never has the client mod's channel.
 * Flags:
 *   -Dnestworld.inspector=false: the channel is not registered at all (clients show "server has no inspector").
 * </pre>
 */
public final class InspectorChannel {
    private InspectorChannel() {}

    private static final Logger LOGGER = LogManager.getLogger("NestWorld/Inspector");
    public static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("nestworld.inspector", "true"));

    private static volatile SimpleChannel channel;
    private static volatile String state = "not initialised";

    /** Opaque frame bytes (see {@link InspectorWire}); {@code data == null} = oversized, skipped. */
    public record C2S(byte[] data) {}
    public record S2C(byte[] data) {}

    public static synchronized void init() {
        if (channel != null) return;
        InspectorCommand.registerListeners();   // collector start/stop + logout; harmless when the channel is off
        if (!ENABLED) {
            state = "disabled (-Dnestworld.inspector=false)";
            LOGGER.info("[INSPECTOR] channel not registered: {}", state);
            return;
        }
        try {
            SimpleChannel ch = NetworkRegistry.ChannelBuilder
                    .named(new ResourceLocation(InspectorProtocol.CHANNEL_NAMESPACE, InspectorProtocol.CHANNEL_PATH))
                    .networkProtocolVersion(() -> InspectorProtocol.CHANNEL_VERSION)
                    .clientAcceptedVersions(v -> true)
                    .serverAcceptedVersions(v -> true)
                    .simpleChannel();
            ch.messageBuilder(C2S.class, 0, NetworkDirection.PLAY_TO_SERVER)
                    .encoder((m, b) -> b.writeBytes(m.data()))
                    .decoder(InspectorChannel::decodeC2S)
                    .consumerMainThread(InspectorChannel::onC2S)
                    .add();
            ch.messageBuilder(S2C.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                    .encoder((m, b) -> b.writeBytes(m.data()))
                    .decoder(b -> { b.skipBytes(b.readableBytes()); return new S2C(null); })
                    .consumerMainThread((m, c) -> c.get().setPacketHandled(true))   // the Core is not a client
                    .add();
            channel = ch;
            state = "registered";
            LOGGER.info("[INSPECTOR] optional channel {}:{} registered (any version / absent accepted on both sides)",
                    InspectorProtocol.CHANNEL_NAMESPACE, InspectorProtocol.CHANNEL_PATH);
        } catch (IllegalArgumentException e) {
            state = "not registered: " + e.getMessage() + " (client JVM with the nestworld_inspector mod; server side off here)";
            LOGGER.info("[INSPECTOR] {}", state);
        }
    }

    public static boolean registered() { return channel != null; }

    public static String state() { return state; }

    private static C2S decodeC2S(FriendlyByteBuf b) {
        int n = b.readableBytes();
        if (n > InspectorProtocol.MAX_C2S_BYTES) {
            b.skipBytes(n);
            return new C2S(null);
        }
        byte[] data = new byte[n];
        b.readBytes(data);
        return new C2S(data);
    }

    private static void onC2S(C2S msg, Supplier<NetworkEvent.Context> ctx) {
        NetworkEvent.Context c = ctx.get();
        c.setPacketHandled(true);
        ServerPlayer p = c.getSender();
        if (p == null) return;
        InspectorServer.onFrame(p, msg.data());
    }

    /** True when the player's client announced the channel during the Forge handshake. */
    public static boolean present(ServerPlayer p) {
        SimpleChannel ch = channel;
        if (ch == null || p == null || p.connection == null) return false;
        try {
            return ch.isRemotePresent(p.connection.connection);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Sends one encoded frame. Any thread. Returns false when the channel is off or the client lacks it. */
    static boolean send(ServerPlayer p, byte[] frame) {
        SimpleChannel ch = channel;
        if (ch == null || frame == null || !present(p)) return false;
        try {
            ch.send(PacketDistributor.PLAYER.with(() -> p), new S2C(frame));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
