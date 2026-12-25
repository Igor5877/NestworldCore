package net.nestworld.inspector.sdk.model;

/** Where a result came from. DEMO results are never produced by a NetworkProvider. */
public enum Source {
    /** The NestWorld server over the Inspector protocol. */
    SERVER,
    /** Computed on the client from data the game already has (e.g. the synced command tree, bundled documentation). */
    CLIENT,
    /** The local DemoProvider — invented data. */
    DEMO
}
