package net.nestworld.modapi.pins;

/**
 * <b>PLATFORM PROVIDER SPI — not part of the public Mod API.</b> Holds the Core's {@link PinBackend}. Installed once per
 * JVM by NestWorld Core when the Core mod is constructed (session pins are JVM-wide and may be requested before any
 * server exists). Same token discipline as {@code DomainBackendRegistry}: an uninstall with another token is ignored.
 */
public final class PinBackendRegistry {
    private static volatile PinBackend backend;
    private static volatile Object token;

    private PinBackendRegistry() {}

    public static synchronized void install(Object owner, PinBackend b) {
        backend = b;
        token = owner;
        NestWorldPins.replayPending(b);
    }

    public static synchronized void uninstall(Object owner) {
        if (token == owner) {
            backend = null;
            token = null;
        }
    }

    public static PinBackend current() {
        return backend;
    }
}
