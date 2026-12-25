package net.nestworld.inspector.sdk.world;

/**
 * Shared id that links map → block → group → network → task manager (INS-025/034).
 * Ids: MACHINE "dim@x,y,z", GROUP "group:&lt;n&gt;", NETWORK "net:&lt;adapter&gt;:&lt;id&gt;", REGION "dim#&lt;id&gt;",
 * TASK "task:&lt;id&gt;", EXECUTOR "exec:&lt;id&gt;".
 */
public record WorldObjectRef(Kind kind, String id) {
    public enum Kind { MACHINE, GROUP, NETWORK, REGION, TASK, EXECUTOR }

    @Override
    public String toString() { return kind + ":" + id; }
}
