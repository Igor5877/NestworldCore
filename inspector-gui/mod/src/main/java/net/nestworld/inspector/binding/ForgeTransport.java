package net.nestworld.inspector.binding;

import java.util.function.Consumer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.net.ClientChannel;
import net.nestworld.inspector.sdk.spi.Transport;

/** SDK transport over the Forge play channel {@code nestworld:inspect} (shared with the legacy screen's model). */
@OnlyIn(Dist.CLIENT)
final class ForgeTransport implements Transport {
    private volatile Consumer<byte[]> receiver = b -> { };

    ForgeTransport() {
        ClientChannel.addListener(bytes -> receiver.accept(bytes));
    }

    @Override
    public boolean send(byte[] frame) { return ClientChannel.send(frame); }

    @Override
    public void setReceiver(Consumer<byte[]> r) { receiver = r; }
}
