package net.nestworld.compat.cucumber.core;

import static net.nestworld.compat.cucumber.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import net.nestworld.compat.cucumber.gate.Gate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** §4 row 6: a foreign edit between read and save; dependency fingerprint mismatch → INACTIVE, never a partial ACTIVE. */
class CompatibilityTest {
    @TempDir Path dir;
    static final Path CUCUMBER = Path.of(System.getProperty("cucumber.jar", "/root/cucumber-rig/srv/mods/Cucumber-1.20.1-7.0.16.jar"));

    @Test
    void foreignEditBetweenReadAndSaveIsNotOverwritten() throws Exception {
        Path f = write(dir.resolve("cucumber-tags.json"), VALID_181);
        TagConfigStore st = new TagConfigStore(f, TagConfigStore.NO_FAULTS, m -> {});
        st.load();
        String manual = VALID_181.replace("\"forge:ingots/brass\": \"null\"", "\"forge:ingots/brass\": \"thermal:bronze_ingot\"");
        write(f, manual); // the admin / a sync tool edits the file
        assertEquals(TagConfigStore.SaveResult.CONFLICT, st.save(Map.of("forge:ingots/graphite", TagConfig.Decision.fill("null"))));
        assertEquals(manual, Files.readString(f), "manual edit kept");
        assertEquals(1, st.conflicts.get());
        // next reload re-reads; the pending decision is applied on top of the manual edit, which stays
        st.load();
        assertEquals(TagConfigStore.SaveResult.WRITTEN, st.save(Map.of("forge:ingots/graphite", TagConfig.Decision.fill("null"),
                "forge:ingots/brass", TagConfig.Decision.fill("ftbmaterials:brass_ingot"))));
        TagConfig now = TagConfig.parse(Files.readAllBytes(f));
        assertEquals("thermal:bronze_ingot", now.rawString("forge:ingots/brass"), "a manual mapping is never overwritten");
        assertEquals("null", now.rawString("forge:ingots/graphite"));
    }

    @Test
    void unchangedStateDoesNotRewriteTheFile() throws Exception {
        Path f = write(dir.resolve("cucumber-tags.json"), VALID_181);
        TagConfigStore st = new TagConfigStore(f, TagConfigStore.NO_FAULTS, m -> {});
        st.load();
        long m0 = Files.getLastModifiedTime(f).toMillis();
        assertEquals(TagConfigStore.SaveResult.UNCHANGED, st.save(Map.of("forge:ingots/brass", TagConfig.Decision.fill("null"))));
        assertEquals(m0, Files.getLastModifiedTime(f).toMillis());
        assertEquals(0, st.writeAttempts.get());
    }

    @Test
    void auditedJarPassesTheGate() throws Exception {
        assertEquals(Gate.JAR_SHA256, Gate.sha256(Files.readAllBytes(CUCUMBER)));
        Gate.Decision d = Gate.decide(true, "7.0.16", Gate.sha256(Files.readAllBytes(CUCUMBER)), Gate.classShas(CUCUMBER));
        assertTrue(d.active(), d.reason());
    }

    @Test
    void anyFingerprintMismatchIsInactive() throws Exception {
        String jarSha = Gate.sha256(Files.readAllBytes(CUCUMBER));
        Map<String, String> cls = Gate.classShas(CUCUMBER);
        assertFalse(Gate.decide(false, "7.0.16", jarSha, cls).active(), "client");
        assertFalse(Gate.decide(true, null, null, Map.of()).active(), "absent");
        assertFalse(Gate.decide(true, "7.0.17", jarSha, cls).active(), "other version");
        assertFalse(Gate.decide(true, "7.0.16", "00" + jarSha.substring(2), cls).active(), "other jar");
        // a rebuilt jar with one intercepted class changed: jar sha AND class sha differ
        Path tampered = dir.resolve("Cucumber-tampered.jar");
        try (ZipFile in = new ZipFile(CUCUMBER.toFile()); ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(tampered))) {
            for (Enumeration<? extends ZipEntry> en = in.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                out.putNextEntry(new ZipEntry(e.getName()));
                try (InputStream is = in.getInputStream(e)) {
                    byte[] b = is.readAllBytes();
                    if (e.getName().endsWith("crafting/TagMapper.class")) b[b.length - 1] ^= 1;
                    out.write(b);
                }
                out.closeEntry();
            }
        }
        Map<String, String> tcls = Gate.classShas(tampered);
        Gate.Decision d = Gate.decide(true, "7.0.16", Gate.JAR_SHA256, tcls); // even if the jar hash were spoofed
        assertFalse(d.active());
        assertTrue(d.reason().contains("TagMapper"), d.reason());
        assertFalse(Gate.decide(true, "7.0.16", Gate.sha256(Files.readAllBytes(tampered)), tcls).active());
    }
}
