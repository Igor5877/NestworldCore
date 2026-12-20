package net.nestworld.compat.cucumber.core;

import java.nio.file.Path;
import java.util.Map;

/** Test-only child process: halts the JVM (no shutdown hooks, no finally) at one point of the write protocol. */
public final class CrashChild {
    public static void main(String[] args) {
        TagConfigStore.Point at = TagConfigStore.Point.valueOf(args[1]);
        TagConfigStore st = new TagConfigStore(Path.of(args[0]), p -> { if (p == at) Runtime.getRuntime().halt(77); }, m -> {});
        st.load();
        st.save(Map.of("forge:ingots/graphite", TagConfig.Decision.fill("null")));
        Runtime.getRuntime().halt(0);
    }
}
