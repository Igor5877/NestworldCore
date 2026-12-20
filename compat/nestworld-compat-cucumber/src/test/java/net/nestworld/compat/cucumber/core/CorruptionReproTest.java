package net.nestworld.compat.cucumber.core;

import static net.nestworld.compat.cucumber.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** §4 row 1: the exact airis corruption from two overlapping FileWriter sessions, and the protected path. */
class CorruptionReproTest {
    @TempDir Path dir;

    @Test
    void reconstructedValidFileIsTheOwnersGitFile() {
        byte[] b = VALID_181.getBytes(StandardCharsets.UTF_8);
        assertEquals(181, b.length);
        assertEquals(VALID_SHA, sha(b));
    }

    /** Negative control: Cucumber's unprotected writer pattern reproduces the corrupted 243-byte file byte-exactly. */
    @Test
    void unprotectedTwoWritersReproduceTheKnownCorruptHash() throws Exception {
        String shortV = cucumberJson(VALID_181, "forge:ingots/graphite");
        String longV = cucumberJson(VALID_181, "forge:silicon", "forge:dusts/saltpeter");
        assertEquals(216, shortV.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(243, longV.getBytes(StandardCharsets.UTF_8).length);
        Path f = write(dir.resolve("cucumber-tags.json"), VALID_181);
        // both writers open (and truncate) before either writes, as TagMapper.saveToFile does from two threads
        FileWriter shortW = new FileWriter(f.toFile());
        FileWriter longW = new FileWriter(f.toFile());
        longW.write(longV);
        longW.close();
        shortW.write(shortV); // own file position 0
        shortW.close();
        byte[] got = Files.readAllBytes(f);
        assertEquals(243, got.length);
        assertEquals(CORRUPT_SHA, sha(got), "byte-exact airis corruption");
        assertThrows(TagConfig.ParseException.class, () -> TagConfig.parse(got));
        assertTrue(new String(got, StandardCharsets.UTF_8).contains("}:dusts/saltpeter\": \"null\"\n}"));
    }

    /** Same two concurrent additions through the single owner: valid union, one writer at a time. */
    @Test
    void protectedOwnerKeepsAValidUnion() throws Exception {
        for (int rep = 0; rep < 200; rep++) {
            Path f = write(dir.resolve("p" + rep + ".json"), VALID_181);
            TagConfigStore st = new TagConfigStore(f, TagConfigStore.NO_FAULTS, m -> {});
            assertEquals(TagConfigStore.Status.OK, st.load());
            CyclicBarrier b = new CyclicBarrier(2);
            ExecutorService ex = Executors.newFixedThreadPool(2);
            Future<?> a = ex.submit(() -> { b.await(); return st.save(Map.of("forge:ingots/graphite", TagConfig.Decision.fill("null"))); });
            Future<?> c = ex.submit(() -> { b.await(); return st.save(Map.of("forge:silicon", TagConfig.Decision.fill("null"),
                    "forge:dusts/saltpeter", TagConfig.Decision.fill("null"))); });
            a.get(); c.get();
            ex.shutdown();
            TagConfig cfg = TagConfig.parse(Files.readAllBytes(f));
            assertTrue(cfg.has("forge:ingots/graphite") && cfg.has("forge:silicon") && cfg.has("forge:dusts/saltpeter"));
            assertTrue(cfg.has("forge:gems/peridot") && cfg.has("forge:ingots/mithril") && cfg.has("forge:ingots/brass") && cfg.has("__comment"));
            assertEquals(7, cfg.size());
            assertEquals(1, st.maxWriters.get());
            assertNotEquals(CORRUPT_SHA, sha(f));
        }
    }

    /** A file written by the owner is byte-identical to what Cucumber itself writes for the same content. */
    @Test
    void ownerOutputMatchesCucumberFormat() throws Exception {
        Path f = write(dir.resolve("fmt.json"), VALID_181);
        TagConfigStore st = new TagConfigStore(f, TagConfigStore.NO_FAULTS, m -> {});
        st.load();
        st.save(Map.of("forge:ingots/graphite", TagConfig.Decision.fill("null")));
        assertEquals(cucumberJson(VALID_181, "forge:ingots/graphite"), Files.readString(f));
    }
}
