package net.nestworld.modapi.pins;

import java.util.Map;

/** <b>PLATFORM PROVIDER SPI — not part of the public Mod API.</b> Implemented by NestWorld Core; mods use
 *  {@link NestWorldPins}. See docs/contracts/ModApiPins.md. */
public interface PinBackend {
    /** Session pin (never persisted). True when the namespace is (or, queued, will be) pinned; false for an invalid one. */
    boolean requestSessionPin(String namespace, String reason);

    /** Pinned to MAIN by any origin. */
    boolean isPinned(String namespace);

    /** Origins, e.g. "world", "config", "session", "world+session"; "" when not pinned or unknown yet. */
    String origins(String namespace);

    /** Session pins requested in this JVM: namespace → reason. */
    Map<String, String> sessionPins();
}
