package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import net.nestworld.inspector.sdk.commands.CommandDoc;
import net.nestworld.inspector.sdk.knowledge.DirectoryByteCache;
import net.nestworld.inspector.sdk.knowledge.KnowledgePack;
import net.nestworld.inspector.sdk.knowledge.KnowledgeStore;
import net.nestworld.inspector.sdk.knowledge.PackIndex;
import net.nestworld.inspector.sdk.model.Article;
import net.nestworld.inspector.sdk.model.RiskClass;
import net.nestworld.inspector.sdk.spi.KnowledgeSync;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * INS-014 sync by version and hash with an UNCHANGED client: a fake server that does what the Core's
 * KnowledgeEndpoint does (same shared classes), driven through the transport-independent {@link KnowledgeSync} seam.
 */
class KnowledgeSyncTest {
    /** Server side: packs + audience of the caller; counts every file request. */
    static final class FakeServer implements KnowledgeSync {
        volatile List<KnowledgePack> packs;
        volatile Predicate<String> audience = a -> a.equals("PLAYER");
        final AtomicInteger fileRequests = new AtomicInteger();
        final List<String> fetched = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile String tamperPath;
        long revision = 1;

        FakeServer(List<KnowledgePack> packs) { this.packs = packs; }

        @Override
        public CompletableFuture<PackIndex> index() {
            // over the wire: toWire → fromWire (what the v3 section carries)
            return CompletableFuture.completedFuture(PackIndex.fromWire(revision, PackIndex.of(revision, packs, audience).toWire()));
        }

        @Override
        public CompletableFuture<byte[]> file(String packId, String path, String sha, long offset, int max) {
            fileRequests.incrementAndGet();
            fetched.add(path + "@" + offset);
            for (KnowledgePack p : packs) {
                if (!p.id().equals(packId)) continue;
                for (KnowledgePack.Entry e : p.visibleEntries(audience)) {
                    if (e.path().equals(path) && e.sha256().equals(sha)) {
                        byte[] all = p.bytes(path);
                        if (path.equals(tamperPath)) all[all.length - 2] ^= 1;
                        int n = (int) Math.min(max, all.length - offset);
                        byte[] part = new byte[n];
                        System.arraycopy(all, (int) offset, part, 0, n);
                        return CompletableFuture.completedFuture(part);
                    }
                }
            }
            return CompletableFuture.failedFuture(new IllegalStateException("not_found"));
        }
    }

    static KnowledgePack testmodPack(String extraText) {
        Path dir = Path.of("../../nestworld-inspector-testcommands/src/main/resources/nestworld-knowledge/nwformtest");
        Map<String, byte[]> files = new TreeMap<>();
        if (Files.isDirectory(dir)) {
            try (var w = Files.walk(dir)) {
                for (Path f : (Iterable<Path>) w::iterator) {
                    if (Files.isRegularFile(f)) files.put(dir.relativize(f).toString().replace('\\', '/'), Files.readAllBytes(f));
                }
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        } else {
            return null;   // archive layout without the test mod
        }
        if (extraText != null) {
            String a = new String(files.get("articles/nwformtest.about.json"), StandardCharsets.UTF_8).replace("This article comes", extraText + " This article comes");
            files.put("articles/nwformtest.about.json", a.getBytes(StandardCharsets.UTF_8));
        }
        KnowledgePack.Result r = KnowledgePack.load("testmod", files, KnowledgePack.Policy.THIRD_PARTY);
        assertTrue(r.ok(), r.errors().toString());
        return r.pack();
    }

    static KnowledgePack core() { return KnowledgeStore.builtInCorePack().pack(); }

    @Test
    void syncFetchesOnlyChangesAndImagesOnDemand() {
        KnowledgePack mod = testmodPack(null);
        if (mod == null) return;
        FakeServer srv = new FakeServer(List.of(core(), mod));
        KnowledgeStore client = KnowledgeStore.withBuiltIn(null);
        assertNull(client.article("nwformtest.about", "en_us"), "not known before the sync");

        KnowledgeStore.SyncReport r1 = T.get(client.sync(srv));
        assertTrue(r1.rejected().isEmpty(), r1.rejected().toString());
        assertEquals(1, r1.reused(), "the server's core pack has the same hash as the built-in one: nothing fetched for it");
        assertEquals(3, r1.fetchedFiles(), "manifest + commands + article of the test mod, no image: " + srv.fetched);
        Article a = client.article("nwformtest.about", "uk_ua");
        assertEquals("Про команди nwformtest", a.title());
        assertEquals("nwformtest:docs", a.packId());
        assertTrue(client.fromServer("nwformtest.about"));
        Article.Image img = (Article.Image) a.blocks().stream().filter(b -> b instanceof Article.Image).findFirst().orElseThrow();

        // the image is fetched on demand, once
        int before = srv.fileRequests.get();
        byte[] png = T.get(client.image(img.ref(), srv));
        assertEquals(img.ref().sha256(), KnowledgePack.sha256(png));
        T.get(client.image(img.ref(), srv));
        assertEquals(before + 1, srv.fileRequests.get(), "second read comes from the cache");

        // same index again: nothing fetched
        int n = srv.fileRequests.get();
        KnowledgeStore.SyncReport r2 = T.get(client.sync(srv));
        assertEquals(0, r2.fetchedFiles());
        assertEquals(n, srv.fileRequests.get());

        // one article changed on the server: exactly that file (and the new pack hash) — 1 fetch
        srv.packs = List.of(core(), testmodPack("Changed."));
        KnowledgeStore.SyncReport r3 = T.get(client.sync(srv));
        assertEquals(1, r3.fetchedFiles(), srv.fetched.toString());
        assertTrue(client.article("nwformtest.about", "en_us").blocks().get(0) instanceof Article.Text t && t.markdown().startsWith("Changed."));

        // pack removed on the server: gone on the client, built-in help stays
        srv.packs = List.of(core());
        T.get(client.sync(srv));
        assertNull(client.article("nwformtest.about", "en_us"));
        assertNotNull(client.article("core.tps-mspt", "en_us"));
    }

    @Test
    void levelTwoCommandMetadataArrivesWithoutAClientChange() {
        KnowledgePack mod = testmodPack(null);
        if (mod == null) return;
        FakeServer srv = new FakeServer(List.of(core(), mod));
        KnowledgeStore client = KnowledgeStore.withBuiltIn(null);
        assertNull(client.commandDocs().forPath("nwformtest int <n>"));
        T.get(client.sync(srv));
        CommandDoc d = client.commandDocs().forPath("nwformtest int <n>");
        assertNotNull(d);
        assertEquals(RiskClass.READ, d.risk());
        assertEquals(List.of("code"), client.commandDocs().forPath("nwformtest secret <code>").secretArguments());
        assertEquals(RiskClass.UNKNOWN, client.commandDocs().forPath("nwformtest mode <m>").risk(), "no declared risk = UNKNOWN");
        assertNotNull(client.commandDocs().forPath("nestworld status"), "Core docs still there");
    }

    @Test
    void tamperedFileRejectsThePackAndAudienceIsRespected() {
        KnowledgePack mod = testmodPack(null);
        if (mod == null) return;
        FakeServer srv = new FakeServer(List.of(core(), mod));
        srv.tamperPath = "articles/nwformtest.about.json";
        KnowledgeStore client = KnowledgeStore.withBuiltIn(null);
        KnowledgeStore.SyncReport r = T.get(client.sync(srv));
        assertTrue(r.rejected().containsKey("nwformtest:docs"), r.toString());
        assertNull(client.article("nwformtest.about", "en_us"), "fail closed");
        // audience: the server index for a PLAYER does not even name admin articles
        PackIndex idx = T.get(srv.index());
        assertNull(idx.pack("nestworld:core").entry("articles/core.pins.json"));
        srv.audience = a -> true;
        assertNotNull(T.get(srv.index()).pack("nestworld:core").entry("articles/core.pins.json"));
    }

    @Test
    void largeFilesArriveInChunksAndTheDiskCacheSurvivesAStoreRestart(@TempDir Path cacheDir) {
        // a third-party pack with a ~600 KiB article → 3 chunks of ≤ 256 KiB
        String big = "x".repeat(7000);
        StringBuilder blocks = new StringBuilder();
        for (int i = 0; i < 90; i++) blocks.append(i == 0 ? "" : ",").append("{\"type\":\"text\",\"markdown\":\"").append(big).append("\"}");
        Map<String, byte[]> f = KnowledgePackTest.pack("articles/testmod.big.json",
                KnowledgePackTest.article("testmod.big", blocks.toString()));
        // MAX_ARTICLE is 256 KiB: such an article is refused at the source …
        assertFalse(KnowledgePack.load("t", f, KnowledgePack.Policy.THIRD_PARTY).ok());
        // … so chunking is exercised with the Core command docs (> 256 KiB when the docs grow) or a commands file
        StringBuilder cmds = new StringBuilder("{\"schema\":1,\"namespace\":\"testmod\",\"commands\":[");
        for (int i = 0; i < 400; i++) {
            cmds.append(i == 0 ? "" : ",").append("{\"id\":\"testmod.c").append(i).append("\",\"paths\":[\"testmod c").append(i)
                    .append("\"],\"text\":{\"en_us\":{\"name\":\"C\",\"long\":\"").append("y".repeat(1500)).append("\"}}}");
        }
        cmds.append("]}");
        Map<String, byte[]> g = KnowledgePackTest.pack("commands/many.json", cmds.toString());
        KnowledgePack p = KnowledgePack.load("t", g, KnowledgePack.Policy.THIRD_PARTY).pack();
        assertNotNull(p);
        FakeServer srv = new FakeServer(List.of(core(), p));
        KnowledgeStore c1 = new KnowledgeStore(new DirectoryByteCache(cacheDir, 4 << 20), null);
        c1.addBuiltIn(core());
        KnowledgeStore.SyncReport r = T.get(c1.sync(srv));
        assertTrue(r.rejected().isEmpty(), r.toString());
        long chunks = srv.fetched.stream().filter(s -> s.startsWith("commands/many.json@")).count();
        assertTrue(chunks >= 3, srv.fetched.toString());
        assertNotNull(c1.commandDocs().forPath("testmod c399"));
        // a new client process with the same cache directory fetches nothing
        int n = srv.fileRequests.get();
        KnowledgeStore c2 = new KnowledgeStore(new DirectoryByteCache(cacheDir, 4 << 20), null);
        c2.addBuiltIn(core());
        assertEquals(0, T.get(c2.sync(srv)).fetchedFiles());
        assertEquals(n, srv.fileRequests.get());
    }

    @Test
    void aNewerServerCorePackFetchesOnlyTheChangedFile() {
        KnowledgePack builtIn = core();
        Map<String, byte[]> files = new TreeMap<>();
        for (KnowledgePack.Entry e : builtIn.entries()) files.put(e.path(), builtIn.bytes(e.path()));
        String docs = new String(files.get("commands/core-commands.json"), StandardCharsets.UTF_8);
        files.put("commands/core-commands.json", docs.replace("\"schema\": 1", "\"schema\": 1, \"note\": \"newer server\"").getBytes(StandardCharsets.UTF_8));
        KnowledgePack newer = KnowledgePack.load("server", files, KnowledgePack.Policy.CORE).pack();
        assertNotNull(newer);
        assertNotEquals(builtIn.hash(), newer.hash());
        FakeServer srv = new FakeServer(List.of(newer));
        srv.audience = a -> true;                      // the technical files are for administrators
        KnowledgeStore client = KnowledgeStore.withBuiltIn(null);
        KnowledgeStore.SyncReport r = T.get(client.sync(srv));
        assertTrue(r.rejected().isEmpty(), r.toString());
        assertEquals(1, r.fetchedFiles(), "manifest, articles and images are reused from the built-in copy: " + srv.fetched);
        assertTrue(srv.fetched.get(0).startsWith("commands/core-commands.json"));
    }

    @Test
    void searchUsesSynonymsInBothLanguages() {
        KnowledgeStore s = KnowledgeStore.withBuiltIn(null);
        List<String> uk = new ArrayList<>();
        s.search("тпс", "uk_ua", 10).forEach(a -> uk.add(a.id()));
        assertTrue(uk.contains("core.tps-mspt"), uk.toString());
        List<String> en = new ArrayList<>();
        s.search("лаг", "en_us", 10).forEach(a -> en.add(a.id()));
        assertTrue(en.contains("core.tps-mspt"), "Ukrainian word finds the English article via synonyms: " + en);
        assertTrue(s.search("карантин", "uk_ua", 10, "PLAYER").stream().noneMatch(a -> a.id().equals("core.quarantine")), "admin article hidden from a PLAYER");
        assertTrue(s.search("карантин", "uk_ua", 10, "PLAYER").stream().anyMatch(a -> a.id().equals("core.player-quarantine")));
        assertTrue(s.search("карантин", "uk_ua", 10, "ADMINISTRATOR").stream().anyMatch(a -> a.id().equals("core.quarantine")));
        assertTrue(s.categories("uk_ua").stream().anyMatch(c -> c.title().equals("Продуктивність")));
    }
}
