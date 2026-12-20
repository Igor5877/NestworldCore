package net.nestworld.compat.cucumber.core;

import static net.nestworld.compat.cucumber.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** §4 row 5: failures before the write, after the temp file, between backup and main, after the replace; hard crash. */
class WriteFailureTest {
    @TempDir Path dir;

    @ParameterizedTest
    @EnumSource(TagConfigStore.Point.class)
    void injectedFailureLeavesAValidFile(TagConfigStore.Point point) throws Exception {
        Path f = write(dir.resolve("cucumber-tags.json"), VALID_181);
        TagConfigStore st = new TagConfigStore(f, p -> { if (p == point) throw new IOException("injected at " + p); }, m -> {});
        st.load();
        TagConfigStore.SaveResult r = st.save(Map.of("forge:ingots/graphite", TagConfig.Decision.fill("null")));
        assertEquals(TagConfigStore.SaveResult.FAILED, r);
        TagConfig now = TagConfig.parse(Files.readAllBytes(f));
        if (point == TagConfigStore.Point.AFTER_REPLACE) assertTrue(now.has("forge:ingots/graphite"), "replace already happened");
        else assertEquals(VALID_SHA, sha(f), "main file untouched");
        assertEquals(0, tmpFiles(), "no temp file left behind");
        assertTrue(Files.exists(st.bak()), "backup exists");
        TagConfig.parse(Files.readAllBytes(st.bak()));
    }

    @Test
    void corruptMainWithValidBackupIsRestoredOnceAndEvidenceKept() throws Exception {
        Path f = dir.resolve("cucumber-tags.json");
        Files.copy(Path.of(System.getProperty("cucumber.fixtures", "/root/cucumber-rig/pristine/config")).resolve("corrupted-243.json"), f);
        write(dir.resolve("cucumber-tags.json.bak"), VALID_181);
        TagConfigStore st = new TagConfigStore(f, TagConfigStore.NO_FAULTS, m -> {});
        assertEquals(TagConfigStore.Status.RECOVERED_FROM_BAK, st.load());
        assertEquals(VALID_SHA, sha(f));
        List<Path> ev = evidence();
        assertEquals(1, ev.size());
        assertEquals(CORRUPT_SHA, sha(ev.get(0)), "corrupt original preserved byte-exactly");
        assertEquals(TagConfigStore.Status.OK, st.load(), "second start: no second recovery");
        assertEquals(1, st.recoveries.get());
    }

    @Test
    void corruptMainWithoutBackupRefusesToOverwrite() throws Exception {
        Path f = dir.resolve("cucumber-tags.json");
        Files.copy(Path.of(System.getProperty("cucumber.fixtures", "/root/cucumber-rig/pristine/config")).resolve("corrupted-243.json"), f);
        TagConfigStore st = new TagConfigStore(f, TagConfigStore.NO_FAULTS, m -> {});
        assertEquals(TagConfigStore.Status.UNSAFE_NO_BACKUP, st.load());
        assertEquals(TagConfigStore.SaveResult.DISABLED, st.save(Map.of("forge:x", TagConfig.Decision.fill("null"))));
        assertEquals(CORRUPT_SHA, sha(f), "corrupt file kept as evidence, not blanked");
        assertFalse(Files.exists(st.bak()), "a corrupt file is never promoted to backup");
        // reload with a previous good state in memory: keep it, refuse the corrupt update
        Path g = write(dir.resolve("g.json"), VALID_181);
        TagConfigStore st2 = new TagConfigStore(g, TagConfigStore.NO_FAULTS, m -> {});
        st2.load();
        Files.delete(st2.bak());
        Files.copy(f, g, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertEquals(TagConfigStore.Status.KEPT_PREVIOUS, st2.load());
        assertTrue(st2.current().has("forge:ingots/brass"));
        assertEquals(CORRUPT_SHA, sha(g));
    }

    @Test
    void missingFileIsGeneratedOnceByTheOwner() throws Exception {
        Path f = dir.resolve("cucumber-tags.json");
        TagConfigStore st = new TagConfigStore(f, TagConfigStore.NO_FAULTS, m -> {});
        assertEquals(TagConfigStore.Status.GENERATED, st.load());
        String first = Files.readString(f);
        assertEquals("{\n  \"__comment\": \"Instructions: https://blakesmods.com/docs/cucumber/tags-config\"\n}", first,
                "same content as Cucumber's generateNewConfig");
        assertEquals(TagConfigStore.Status.OK, st.load());
        assertEquals(1, st.writeOk.get(), "no double creation");
    }

    /** Hard crash (Runtime.halt) inside the write protocol in a separate JVM: afterwards one valid version exists. */
    @ParameterizedTest
    @ValueSource(strings = {"BEFORE_TMP_WRITE", "AFTER_TMP_WRITE", "AFTER_BACKUP", "AFTER_REPLACE"})
    void crashInAChildProcess(String point) throws Exception {
        Path f = write(dir.resolve("cucumber-tags.json"), VALID_181);
        String cp = Stream.of(CrashChild.class, TagConfigStore.class, com.google.gson.Gson.class)
                .map(c -> c.getProtectionDomain().getCodeSource().getLocation().getPath()).distinct()
                .reduce((a, b) -> a + java.io.File.pathSeparator + b).orElseThrow();
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", cp,
                CrashChild.class.getName(), f.toString(), point).inheritIO().start();
        assertEquals(77, p.waitFor(), "child halted at the injected point");
        TagConfig now = TagConfig.parse(Files.readAllBytes(f));
        assertTrue(now.has("forge:ingots/brass"));
        if (point.equals("AFTER_REPLACE")) assertTrue(now.has("forge:ingots/graphite"));
        else assertEquals(VALID_SHA, sha(f));
    }

    private long tmpFiles() throws IOException {
        try (var s = Files.list(dir)) { return s.filter(p -> p.getFileName().toString().endsWith(".tmp")).count(); }
    }

    private List<Path> evidence() throws IOException {
        try (var s = Files.list(dir)) { return new ArrayList<>(s.filter(p -> p.getFileName().toString().contains(".corrupt-")).toList()); }
    }
}
