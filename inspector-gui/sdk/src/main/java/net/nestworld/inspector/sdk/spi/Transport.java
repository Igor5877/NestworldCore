package net.nestworld.inspector.sdk.spi;

import java.util.function.Consumer;

/**
 * Byte transport of Inspector frames for the NetworkProvider. In the game the client mod implements it over the
 * Forge play channel {@code nestworld:inspect}; tests use an in-memory pipe; tools may use a TCP bridge. The SDK
 * never opens sockets or files on its own.
 */
public interface Transport {
    /** Sends one encoded C2S frame; false when it cannot be sent now (not connected). Must not block long. */
    boolean send(byte[] frame);

    /** Sets the single receiver of S2C frames (called from any thread, e.g. the game's network thread). */
    void setReceiver(Consumer<byte[]> receiver);
}
