package net.nestworld.modapi.pins;

/** Answer of {@link NestWorldPins#state(String)}. */
public enum PinState {
    /** No NestWorld Core: the platform ticks every mod on one thread, so the mod already behaves as if pinned. */
    SINGLE_THREADED_PLATFORM,
    /** NestWorld Core: the namespace is pinned to the MAIN thread (any origin: world file, config/nestworld, session). */
    PINNED,
    /** NestWorld Core: the namespace is not pinned; its entities / block entities may tick on region threads. */
    NOT_PINNED
}
