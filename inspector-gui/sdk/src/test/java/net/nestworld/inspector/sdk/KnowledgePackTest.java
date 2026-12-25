package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import net.nestworld.inspector.sdk.knowledge.KnowledgePack;
import net.nestworld.inspector.sdk.knowledge.KnowledgeStore;
import net.nestworld.inspector.sdk.knowledge.PngGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** INS-014 pack format: the real Core pack loads; every rule has a negative test that would fail without it. */
class KnowledgePackTest {
    // ------------------------------------------------------------------ helpers

    static byte[] png(int w, int h, int interlace, byte[] rawOverride) {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        for (int y = 0; y < h; y++) {
            raw.write(0);
            for (int x = 0; x < w * 3; x++) raw.write(x * 7 + y);
        }
        byte[] r = rawOverride != null ? rawOverride : raw.toByteArray();
        Deflater d = new Deflater(9);
        d.setInput(r);
        d.finish();
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        while (!d.finished()) z.write(buf, 0, d.deflate(buf));
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
        java.nio.ByteBuffer ih = java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) interlace);
        chunk(o, "IHDR", ih.array());
        chunk(o, "IDAT", z.toByteArray());
        chunk(o, "IEND", new byte[0]);
        return o.toByteArray();
    }

    static void chunk(ByteArrayOutputStream o, String t, byte[] d) {
        o.writeBytes(java.nio.ByteBuffer.allocate(4).putInt(d.length).array());
        byte[] tb = t.getBytes(StandardCharsets.ISO_8859_1);
        o.writeBytes(tb);
        o.writeBytes(d);
        CRC32 c = new CRC32();
        c.update(tb);
        c.update(d);
        o.writeBytes(java.nio.ByteBuffer.allocate(4).putInt((int) c.getValue()).array());
    }

    static final String MANIFEST = "{\"format\":1,\"id\":\"testmod:docs\",\"version\":\"1\",\"namespace\":\"testmod\",\"title\":{\"en_us\":\"Test\"},"
            + "\"commandRoots\":[\"testmod\"],\"categories\":[{\"id\":\"misc\",\"title\":{\"en_us\":\"Misc\"}}]}";

    static String article(String id, String blocks) {
        return "{\"id\":\"" + id + "\",\"version\":1,\"category\":\"misc\",\"text\":{\"en_us\":{\"title\":\"T\",\"blocks\":[" + blocks + "]}}}";
    }

    static Map<String, byte[]> pack(Object... pathAndContent) {
        Map<String, byte[]> m = new TreeMap<>();
        m.put("manifest.json", MANIFEST.getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < pathAndContent.length; i += 2) {
            Object c = pathAndContent[i + 1];
            m.put((String) pathAndContent[i], c instanceof byte[] b ? b : String.valueOf(c).getBytes(StandardCharsets.UTF_8));
        }
        return m;
    }

    static List<String> errors(Map<String, byte[]> files) {
        KnowledgePack.Result r = KnowledgePack.load("test", files, KnowledgePack.Policy.THIRD_PARTY);
        assertEquals(r.errors().isEmpty(), r.ok());
        return r.errors();
    }

    static void rejected(Map<String, byte[]> files, String expect) {
        List<String> e = errors(files);
        assertFalse(e.isEmpty(), "must be rejected: " + expect);
        assertTrue(e.stream().anyMatch(x -> x.contains(expect)), "expected '" + expect + "' in " + e);
    }

    static final String TEXT = "{\"type\":\"text\",\"markdown\":\"hello\"}";

    // ------------------------------------------------------------------ positive

    @Test
    void theCoreBuiltInPackLoadsWithBothLocalesAndIsBundled() {
        KnowledgePack.Result r = KnowledgeStore.builtInCorePack();
        assertTrue(r.ok(), "bundled core pack: " + r.errors());
        KnowledgePack p = r.pack();
        assertEquals("nestworld:core", p.id());
        assertTrue(p.articleIds().containsAll(List.of("core.tps-mspt", "core.regions", "core.pins", "core.quarantine", "core.maindeps",
                "core.command-risk")), p.articleIds().toString());
        assertEquals(List.of("commands/core-commands.json"), p.commandFiles());
        // the same pack from the Core repository folder (when present) has the same hash as the bundled one
        Path repo = Path.of("../../../src/main/resources/nestworld/knowledge/core");
        if (Files.isDirectory(repo)) {
            Map<String, byte[]> files = new TreeMap<>();
            for (KnowledgePack.Entry e : p.entries()) {
                Path f = e.path().equals("commands/core-commands.json") ? Path.of("../../../src/main/resources/nestworld/commanddocs/core-commands.json") : repo.resolve(e.path());
                files.put(e.path(), read(f));
            }
            KnowledgePack.Result again = KnowledgePack.load("repo", files, KnowledgePack.Policy.CORE);
            assertTrue(again.ok(), again.errors().toString());
            assertEquals(p.hash(), again.pack().hash());
        }
    }

    static byte[] read(Path p) {
        try {
            return Files.readAllBytes(p);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void validThirdPartyPackLoadsAndFiltersByAudience() {
        byte[] img = png(8, 8, 0, null);
        String admin = "{\"id\":\"testmod.admin\",\"version\":2,\"category\":\"misc\",\"audience\":\"ADMINISTRATOR\",\"text\":{\"en_us\":{\"title\":\"A\",\"blocks\":["
                + "{\"type\":\"image\",\"path\":\"images/a.png\"}]}}}";
        KnowledgePack.Result r = KnowledgePack.load("t", pack("articles/testmod.pub.json", article("testmod.pub", TEXT), "articles/testmod.admin.json", admin,
                "images/a.png", img), KnowledgePack.Policy.THIRD_PARTY);
        assertTrue(r.ok(), r.errors().toString());
        List<KnowledgePack.Entry> player = r.pack().visibleEntries(a -> a.equals("PLAYER"));
        assertEquals(List.of("articles/testmod.pub.json", "manifest.json"), player.stream().map(KnowledgePack.Entry::path).sorted().toList(),
                "a PLAYER sees neither the admin article nor the image only it uses");
        assertEquals(4, r.pack().visibleEntries(a -> true).size());
        assertEquals(2, r.pack().entries().stream().filter(e -> e.id().equals("testmod.admin")).findFirst().orElseThrow().version());
    }

    // ------------------------------------------------------------------ negative: paths

    @Test
    void pathTraversalAndIllegalPathsAreRejected() {
        for (String bad : List.of("articles/../manifest.json", "../evil.json", "/etc/passwd", "articles\\x.json", "ARTICLES/X.JSON",
                "articles/sub/x.json", "secrets.txt", "images/a.gif", "articles/x.txt", "c:/x.json", "articles//x.json", "./manifest.json")) {
            assertNotNull(KnowledgePack.pathProblem(bad), bad);
            rejected(pack(bad, "{}"), bad);
        }
        assertNull(KnowledgePack.pathProblem("articles/testmod.ok.json"));
    }

    @Test
    void symbolicLinksInAPackFolderAreRejected(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("manifest.json"), MANIFEST);
        Files.createDirectories(dir.resolve("articles"));
        Path outside = Files.writeString(dir.getParent().resolve("outside-" + System.nanoTime() + ".json"), article("testmod.x", TEXT));
        try {
            Files.createSymbolicLink(dir.resolve("articles/testmod.x.json"), outside);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            return;   // file system without links
        }
        KnowledgePack.Result r = KnowledgePack.loadDirectory(dir, KnowledgePack.Policy.THIRD_PARTY);
        assertFalse(r.ok());
        assertTrue(r.errors().toString().contains("symbolic"), r.errors().toString());
        Files.deleteIfExists(outside);
    }

    // ------------------------------------------------------------------ negative: images

    @Test
    void imagesAreCheckedForFormatWeightAndDecodedSize() {
        String use = article("testmod.i", "{\"type\":\"image\",\"path\":\"images/x.png\"}");
        assertDoesNotThrow(() -> PngGuard.check(png(16, 16, 0, null)));
        // oversized file
        byte[] big = new byte[PngGuard.MAX_FILE_BYTES + 1];
        System.arraycopy(png(4, 4, 0, null), 0, big, 0, 8);
        rejected(pack("articles/testmod.i.json", use, "images/x.png", big), "file too large");
        // dimensions beyond the limit (header says 4096 x 4)
        rejected(pack("articles/testmod.i.json", use, "images/x.png", png(4096, 4, 0, new byte[4 * (1 + 4096 * 3)])), "outside 1..2048");
        // decompression bomb: tiny file, header 100x100 but the data inflates to 50 MB
        byte[] bomb = png(100, 100, 0, new byte[50 * 1024 * 1024]);
        assertTrue(bomb.length < 200_000, "bomb is small on disk: " + bomb.length);
        rejected(pack("articles/testmod.i.json", use, "images/x.png", bomb), "exceeds what the header promises");
        // truncated data (decodes to less than promised)
        rejected(pack("articles/testmod.i.json", use, "images/x.png", png(100, 100, 0, new byte[10])), "below what the header promises");
        // interlaced, not a PNG, bad CRC
        rejected(pack("articles/testmod.i.json", use, "images/x.png", png(8, 8, 1, null)), "interlaced");
        rejected(pack("articles/testmod.i.json", use, "images/x.png", "GIF89a....................................................".getBytes()), "not a PNG");
        byte[] crc = png(8, 8, 0, null);
        crc[30] ^= 1;
        rejected(pack("articles/testmod.i.json", use, "images/x.png", crc), "bad CRC");
        // an image nobody uses is refused (nothing unreviewed is shipped)
        rejected(pack("articles/testmod.i.json", article("testmod.i", TEXT), "images/x.png", png(8, 8, 0, null)), "not used by any article");
    }

    // ------------------------------------------------------------------ negative: schema and content

    @Test
    void badSchemaIsRejected() {
        Map<String, byte[]> p = pack();
        p.put("manifest.json", MANIFEST.replace("\"format\":1", "\"format\":2").getBytes());
        rejected(p, "format must be 1");
        p.put("manifest.json", MANIFEST.replace("testmod:docs", "Bad Id").getBytes());
        rejected(p, "id must look like namespace:name");
        p.put("manifest.json", MANIFEST.replace("{\"format\"", "{\"files\":7,\"format\"").getBytes());
        rejected(p, "must be an array");
        rejected(pack("articles/testmod.x.json", "{not json"), "articles/testmod.x.json");
        rejected(pack("articles/testmod.x.json", article("testmod.x", TEXT).replace("\"version\":1", "\"version\":\"one\"")), "version must be an integer");
        rejected(pack("articles/testmod.x.json", article("testmod.x", TEXT).replace("misc", "nope")), "not declared in the manifest");
        rejected(pack("articles/testmod.y.json", article("testmod.x", TEXT)), "file name must be");
        rejected(pack("articles/other.x.json", article("other.x", TEXT)), "id must be 'testmod.<name>'");
        rejected(pack("articles/testmod.x.json", article("testmod.x", TEXT).replace("en_us", "de_de")), "unknown locale");
        KnowledgePack.Result core = KnowledgePack.load("t", pack("articles/testmod.x.json", article("testmod.x", TEXT)),
                new KnowledgePack.Policy(false, true, false));
        assertTrue(core.errors().toString().contains("uk_ua required"), core.errors().toString());
        Map<String, byte[]> both = pack("articles/testmod.x.json", article("testmod.x", TEXT));
        both.put("manifest.json", MANIFEST.replace("{\"en_us\":\"Test\"}", "{\"en_us\":\"Test\",\"uk_ua\":\"Тест\"}")
                .replace("{\"en_us\":\"Misc\"}", "{\"en_us\":\"Misc\",\"uk_ua\":\"Різне\"}").getBytes(StandardCharsets.UTF_8));
        KnowledgePack.Result core2 = KnowledgePack.load("t", both, new KnowledgePack.Policy(false, true, false));
        assertTrue(core2.errors().toString().contains("uk_ua text is required"), core2.errors().toString());
    }

    @Test
    void forbiddenBlockTypesAndActiveContentAreRejected() {
        for (String type : List.of("script", "html", "iframe", "exec", "run", "url", "video")) {
            rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"" + type + "\",\"markdown\":\"x\"}")), "forbidden block type");
        }
        String[] active = {"<script>alert(1)</script>", "see https://example.invalid/x", "![x](images/a.png)", "<img src=x>",
                "javascript:alert(1)", "data:image/png;base64,AAAA", "<a href=x>y</a>", "file:///etc/passwd"};
        for (String a : active) {
            rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"text\",\"markdown\":" + quote(a) + "}")), "no HTML, scripts");
        }
        // harmless look-alikes stay allowed
        assertTrue(errors(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"text\",\"markdown\":\"metadata: the config file: x, <dimension> and <a> <b>\"}"))).isEmpty());
        rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"action\",\"actionId\":\"core.pin.position\",\"label\":\"x\",\"autoRun\":true}")),
                "names an action only");
        rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"command\",\"syntax\":\"/say hi\",\"run\":true}")), "never run");
        rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"command\",\"syntax\":\"say hi\"}")), "starting with '/'");
        rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"text\",\"markdown\":\"x\",\"onClick\":\"y\"}")), "unknown field 'onClick'");
        rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"table\",\"columns\":[\"a\",\"b\"],\"rows\":[[\"1\"]]}")), "needs 2 cells");
    }

    static String quote(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

    @Test
    void brokenLinksAreRejected() {
        rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"link\",\"article\":\"testmod.missing\"}")), "broken link");
        rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"image\",\"path\":\"images/missing.png\"}")), "broken link");
        rejected(pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"image\",\"path\":\"images/../manifest.json\"}")), "path traversal");
        // links to other packs are checked at set level
        KnowledgePack a = KnowledgePack.load("t", pack("articles/testmod.x.json", article("testmod.x", "{\"type\":\"link\",\"article\":\"core.nope\"}")),
                KnowledgePack.Policy.THIRD_PARTY).pack();
        assertNotNull(a);
        List<String> set = KnowledgePack.validateSet(List.of(KnowledgeStore.builtInCorePack().pack(), a));
        assertTrue(set.toString().contains("broken link to article 'core.nope'"), set.toString());
    }

    @Test
    void commandMetadataRulesHold() {
        String ok = "{\"schema\":1,\"namespace\":\"testmod\",\"commands\":[{\"id\":\"testmod.a\",\"paths\":[\"testmod run <code>\"],\"secretArguments\":[\"code\"],"
                + "\"text\":{\"en_us\":{\"name\":\"A\",\"arguments\":{\"code\":\"x\"}}}}]}";
        assertTrue(errors(pack("commands/c.json", ok)).isEmpty(), errors(pack("commands/c.json", ok)).toString());
        rejected(pack("commands/c.json", ok.replace("testmod run", "tp run")), "not in manifest.commandRoots");
        rejected(pack("commands/c.json", ok.replace("\"secretArguments\":[\"code\"]", "\"secretArguments\":[\"pwd\"]")), "secret argument 'pwd'");
        rejected(pack("commands/c.json", ok.replace("\"testmod.a\"", "\"other.a\"")), "id must start with 'testmod.'");
        rejected(pack("commands/c.json", ok.replace("\"namespace\":\"testmod\"", "\"namespace\":\"other\"")), "namespace must equal");
        rejected(pack("commands/c.json", ok.replace("\"paths\"", "\"risk\":\"HARMLESS\",\"paths\"")), "risk must be one of");
        // reserved roots: a third-party pack may not claim vanilla, Forge or Core commands
        Map<String, byte[]> p = pack();
        for (String root : List.of("tp", "op", "execute", "forge", "nestworld")) {
            p.put("manifest.json", MANIFEST.replace("[\"testmod\"]", "[\"" + root + "\"]").getBytes());
            rejected(p, "is reserved");
        }
        p.put("manifest.json", MANIFEST.replace("\"namespace\":\"testmod\"", "\"namespace\":\"nestworld\"").replace("testmod:docs", "nestworld:x").getBytes());
        rejected(p, "reserved for the Core");
    }

    @Test
    void listedFilesMustMatch() {
        Map<String, byte[]> p = pack("articles/testmod.x.json", article("testmod.x", TEXT));
        p.put("manifest.json", MANIFEST.replace("{\"format\"", "{\"files\":[\"articles/testmod.y.json\"],\"format\"").getBytes());
        List<String> e = errors(p);
        assertTrue(e.toString().contains("present but not listed") && e.toString().contains("listed in manifest.files but missing"), e.toString());
    }

    @Test
    void hashChangesWithContentOnly() {
        KnowledgePack a = KnowledgePack.load("a", pack("articles/testmod.x.json", article("testmod.x", TEXT)), KnowledgePack.Policy.THIRD_PARTY).pack();
        KnowledgePack b = KnowledgePack.load("b", pack("articles/testmod.x.json", article("testmod.x", TEXT)), KnowledgePack.Policy.THIRD_PARTY).pack();
        KnowledgePack c = KnowledgePack.load("c", pack("articles/testmod.x.json", article("testmod.x", TEXT.replace("hello", "hello!"))),
                KnowledgePack.Policy.THIRD_PARTY).pack();
        assertEquals(a.hash(), b.hash());
        assertNotEquals(a.hash(), c.hash());
    }
}
