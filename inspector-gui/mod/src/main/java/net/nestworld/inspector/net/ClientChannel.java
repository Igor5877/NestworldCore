package net.nestworld.inspector.net;

import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;
import org.slf4j.Logger;

/**
 * The client end of the optional channel {@code nestworld:inspect}. Registered only on a CLIENT (from the mod
 * constructor). Accepts any server version, "absent" and vanilla, so this mod never blocks joining a server; whether
 * the server actually has the inspector is decided by {@link #serverHasChannel()} and the in-band hello.
 */
public final class ClientChannel {
    private ClientChannel() {}

    private static final Logger LOG = com.mojang.logging.LogUtils.getLogger();
    /** S2C frames are capped by vanilla at 1 MiB; anything bigger is skipped in the decoder. */
    static final int MAX_S2C_BYTES = 1 << 20;

    private static SimpleChannel channel;
    private static volatile Consumer<byte[]> sink = b -> { };
    /** Additional receivers (the SDK's NetworkProvider); every frame goes to the sink AND to each listener. */
    private static final java.util.concurrent.CopyOnWriteArrayList<Consumer<byte[]>> LISTENERS = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Adds a receiver of S2C frames (SDK binding). Registers the channel if nobody did yet. */
    public static void addListener(Consumer<byte[]> l) {
        LISTENERS.add(l);
        synchronized (ClientChannel.class) {
            if (channel == null) register(sink);
        }
    }

    public record C2S(byte[] data) {}
    public record S2C(byte[] data) {}

    public static synchronized void register(Consumer<byte[]> onFrame) {
        sink = onFrame;
        if (channel != null) return;
        SimpleChannel ch = NetworkRegistry.ChannelBuilder
                .named(new ResourceLocation(Wire.CHANNEL_NAMESPACE, Wire.CHANNEL_PATH))
                .networkProtocolVersion(() -> Wire.CHANNEL_VERSION)
                .clientAcceptedVersions(v -> true)
                .serverAcceptedVersions(v -> true)
                .simpleChannel();
        ch.messageBuilder(C2S.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder((m, b) -> b.writeBytes(m.data()))
                .decoder(b -> { b.skipBytes(b.readableBytes()); return new C2S(null); })   // never handled here
                .consumerMainThread((m, c) -> c.get().setPacketHandled(true))
                .add();
        ch.messageBuilder(S2C.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((m, b) -> b.writeBytes(m.data()))
                .decoder(ClientChannel::decodeS2C)
                .consumerMainThread(ClientChannel::onS2C)
                .add();
        channel = ch;
    }

    private static S2C decodeS2C(FriendlyByteBuf b) {
        int n = b.readableBytes();
        if (n > MAX_S2C_BYTES) {
            b.skipBytes(n);
            return new S2C(null);
        }
        byte[] data = new byte[n];
        b.readBytes(data);
        return new S2C(data);
    }

    private static void onS2C(S2C m, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().setPacketHandled(true);
        if (m.data() == null) return;
        try {
            sink.accept(m.data());
        } catch (Throwable t) {
            LOG.warn("[nestworld_inspector] frame handling failed: {}", t.toString());
        }
        for (Consumer<byte[]> l : LISTENERS) {
            try {
                l.accept(m.data());
            } catch (Throwable t) {
                LOG.warn("[nestworld_inspector] SDK frame handling failed: {}", t.toString());
            }
        }
    }

    /** True when the current server announced the channel in the Forge handshake (Core with the inspector). */
    public static boolean serverHasChannel() {
        ClientPacketListener l = Minecraft.getInstance().getConnection();
        SimpleChannel ch = channel;
        if (l == null || ch == null) return false;
        try {
            return ch.isRemotePresent(l.getConnection());
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean send(byte[] frame) {
        SimpleChannel ch = channel;
        if (ch == null || frame == null || Minecraft.getInstance().getConnection() == null) return false;
        ch.sendToServer(new C2S(frame));
        return true;
    }
}
