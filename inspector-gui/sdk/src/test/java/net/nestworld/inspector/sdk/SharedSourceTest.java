package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The knowledge-pack format is validated twice with ONE implementation: the SDK classes are copied into the Core
 * ({@code net.nestworld.knowledge}) with only the package / import lines changed. This test fails when the copies
 * drift (skipped in the GUI archive, which has no Core sources).
 */
class SharedSourceTest {
    static String body(Path p) throws Exception {
        return Files.readAllLines(p).stream().filter(l -> !l.startsWith("package ") && !l.startsWith("import ")).collect(Collectors.joining("\n"));
    }

    @Test
    void coreCopiesAreIdentical() throws Exception {
        Path core = Path.of("../../../src/main/java/net/nestworld/knowledge");
        if (!Files.isDirectory(core)) return;
        Path sdk = Path.of("src/main/java/net/nestworld/inspector/sdk");
        for (String f : List.of("PngGuard", "KnowledgePack", "PackIndex")) {
            assertEquals(body(sdk.resolve("knowledge/" + f + ".java")), body(core.resolve(f + ".java")), f + " differs from the Core copy");
        }
        assertEquals(body(sdk.resolve("internal/Json.java")), body(core.resolve("Json.java")), "Json differs from the Core copy");
    }
}
