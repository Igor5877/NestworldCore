package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The SDK must run on a plain JDK: no class may reference Minecraft, Mojang or Forge types. */
class NoMinecraftDependencyTest {
    @Test
    void sdkClassesReferenceNoGameClasses() throws Exception {
        Path root = Path.of(Inspector.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> bad = new ArrayList<>();
        int n = 0;
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : (Iterable<Path>) s.filter(x -> x.toString().endsWith(".class"))::iterator) {
                n++;
                String text = new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1);
                for (String forbidden : new String[] {"net/minecraft/", "com/mojang/", "net/minecraftforge/"}) {
                    if (text.contains(forbidden)) bad.add(root.relativize(p) + " -> " + forbidden);
                }
            }
        } catch (IOException e) {
            fail(e);
        }
        assertTrue(n > 50, "classes scanned: " + n);
        assertEquals(List.of(), bad);
    }
}
