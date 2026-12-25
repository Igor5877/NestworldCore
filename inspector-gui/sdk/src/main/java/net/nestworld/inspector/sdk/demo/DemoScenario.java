package net.nestworld.inspector.sdk.demo;

/**
 * Demo scenarios (INS-005). Each one shapes the invented data; none of them touches a real server.
 */
public enum DemoScenario {
    NORMAL("Normal operation: 20 TPS, light load"),
    HIGH_CPU("High CPU on region threads, TPS still 20"),
    LOW_TPS("TPS dropping to ~12, MSPT above the 50 ms budget"),
    MAIN_OVERLOADED("MAIN thread overloaded by pinned machines"),
    REGION_OVERLOADED("One region (overworld #7) much slower than the rest"),
    MEMORY_GC("Heap near the limit, frequent old-generation GC, container pressure"),
    QUARANTINE("A machine type is quarantined after repeated errors"),
    BIG_FACTORY("A big automated factory: 20 000 machines, one dominant mod"),
    CHUNK_GENERATION("Heavy chunk generation (exploration), worldgen queues"),
    NETWORK("Network pressure: many players, large outbound queues"),
    MAIN_DEPS_CONFLICT("MAIN-DEPS: a large dependency group returns to MAIN"),
    ACCESS_DENIED("The current user has no view permission"),
    PERMISSION_REVOKED("Permissions are revoked 10 s after the scenario starts"),
    DISCONNECTED("Connection lost: every request fails with DISCONNECTED"),
    EMPTY("Fresh server: no regions, machines or players"),
    STALE_DATA("The server stopped pushing: data is old"),
    HUGE_MACHINES("100 000 machines, generated lazily, paged");

    public final String description;

    DemoScenario(String description) { this.description = description; }
}
