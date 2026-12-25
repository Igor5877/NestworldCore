package net.nestworld.inspector.sdk.knowledge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import net.nestworld.inspector.sdk.commands.CommandDocs;
import net.nestworld.inspector.sdk.internal.Json;
import net.nestworld.inspector.sdk.model.Article;
import net.nestworld.inspector.sdk.model.ArticleSummary;
import net.nestworld.inspector.sdk.model.ImageRef;
import net.nestworld.inspector.sdk.model.KnowledgeCategory;
import net.nestworld.inspector.sdk.spi.ByteCache;
import net.nestworld.inspector.sdk.spi.KnowledgeSync;

/**
 * Client-side knowledge base (INS-014): the public help built into the SDK (available offline) plus the packs a
 * server sends (synced by version and hash: only changed files are fetched, images on demand). Converts validated
 * pack JSON into {@link Article}s, searches uk_ua / en_us with synonyms, and merges command metadata (INS-021 level 2)
 * into {@link CommandDocs}.
 *
 * <p>Trust: server data is validated again here (sha256 of every file, {@link KnowledgePack} rules with
 * {@link KnowledgePack.Policy#RECEIVED}, {@link PngGuard} for every image). A server pack can never replace the
 * built-in help of another namespace, never document reserved commands, and its articles never run anything.
 * Thread-safe (synchronized); sync work runs on the caller's futures.
 */
public final class KnowledgeStore {
    /** Pack id of the Core's built-in help (same id on the server and in the client). */
    public static final String CORE_PACK = "nestworld:core";
    public static final int FILE_CHUNK = 256 * 1024;

    private record Loaded(KnowledgePack pack, PackIndex.PackRef ref, boolean builtIn) {}

    /** Result of one sync. */
    public record SyncReport(int packs, int reused, int fetchedFiles, long fetchedBytes, Map<String, List<String>> rejected) {}

    private final Map<String, Loaded> builtIn = new LinkedHashMap<>();
    private final Map<String, Loaded> server = new LinkedHashMap<>();
    private final ByteCache cache;
    /** word (lower case, uk_ua or en_us) → synonym group id */
    private final Map<String, String> synonyms;
    private CommandDocs docs;
    private final CommandDocs baseDocs;
    private long revision;

    public KnowledgeStore(ByteCache cache, CommandDocs bundledCoreDocs) {
        this.cache = cache == null ? ByteCache.memory(32L * 1024 * 1024) : cache;
        this.baseDocs = bundledCoreDocs == null ? CommandDocs.empty() : bundledCoreDocs;
        this.synonyms = loadSynonyms();
        rebuildDocs();
    }

    /** A store with the built-in help of this SDK build (from the jar) and the bundled Core command docs. */
    public static KnowledgeStore withBuiltIn(ByteCache cache) {
        KnowledgeStore s = new KnowledgeStore(cache, CommandDocs.bundledCore());
        KnowledgePack.Result r = builtInCorePack();
        if (r.ok()) s.addBuiltIn(r.pack());
        return s;
    }

    /** The built-in Core help pack from this jar ({@code /net/nestworld/inspector/sdk/bundled/knowledge/core/}). */
    public static KnowledgePack.Result builtInCorePack() {
        String base = "/net/nestworld/inspector/sdk/bundled/knowledge/core/";
        return KnowledgePack.loadListed("built-in", p -> {
            try (java.io.InputStream in = KnowledgeStore.class.getResourceAsStream(base + p)) {
                return in == null ? null : in.readAllBytes();
            } catch (java.io.IOException e) {
                return null;
            }
        }, KnowledgePack.Policy.CORE);
    }

    public synchronized void addBuiltIn(KnowledgePack p) {
        builtIn.put(p.id(), new Loaded(p, null, true));
        revision++;
        rebuildDocs();
    }

    /** Monotonic revision of the visible content (bumps on every change). */
    public synchronized long revision() { return revision; }

    /** Drops everything a server sent (logout, server change, permission change). Built-in help stays. */
    public synchronized void clearServer() {
        if (server.isEmpty()) return;
        server.clear();
        revision++;
        rebuildDocs();
    }

    public synchronized CommandDocs commandDocs() { return docs; }

    // ------------------------------------------------------------------ sync

    /**
     * Syncs to the server's index: unchanged packs (same hash) are kept, changed ones are rebuilt from cached or fetched
     * files (images are NOT fetched here), packs no longer offered are dropped. A pack that fails validation is
     * rejected as a whole (reported) and the previous copy, if any, is dropped too (fail closed).
     */
    public CompletableFuture<SyncReport> sync(KnowledgeSync sync) {
        return sync.index().thenCompose(idx -> apply(idx, sync));
    }

    public CompletableFuture<SyncReport> apply(PackIndex idx, KnowledgeSync sync) {
        // files are fetched ONE AT A TIME: the server bounds in-flight requests per session (v3: 4, shared with every other
        // request of the GUI) — a burst would be answered 'busy' and fail the pack
        List<java.util.function.Supplier<CompletableFuture<Void>>> work = new ArrayList<>();
        Map<String, Map<String, byte[]>> got = new java.util.concurrent.ConcurrentHashMap<>();
        Map<String, List<String>> rejected = new java.util.concurrent.ConcurrentHashMap<>();
        long[] fetched = new long[2];
        int reused = 0;
        Set<String> rebuild = new HashSet<>();
        synchronized (this) {
            for (PackIndex.PackRef ref : idx.packs()) {
                Loaded have = server.get(ref.id());
                Loaded bi = builtIn.get(ref.id());
                if (have != null && have.ref() != null && have.ref().hash().equals(ref.hash()) && have.ref().entries().equals(ref.entries())) { reused++; continue; }
                if (bi != null && bi.pack().hash().equals(ref.hash())) { reused++; continue; }
                rebuild.add(ref.id());
            }
        }
        for (PackIndex.PackRef ref : idx.packs()) {
            if (!rebuild.contains(ref.id())) continue;
            Map<String, byte[]> files = new java.util.concurrent.ConcurrentHashMap<>();
            got.put(ref.id(), files);
            for (KnowledgePack.Entry e : ref.entries()) {
                if (e.kind().equals("image")) continue;
                byte[] c = cache.get(e.sha256());
                if (c == null) c = localBytes(e.sha256());   // same content already in the built-in help or another pack
                if (c != null && KnowledgePack.sha256(c).equals(e.sha256())) { files.put(e.path(), c); continue; }
                work.add(() -> fetch(sync, ref.id(), e).thenAccept(b -> {
                    files.put(e.path(), b);
                    cache.put(e.sha256(), b);
                    synchronized (fetched) { fetched[0]++; fetched[1] += b.length; }
                }).exceptionally(t -> {
                    rejected.computeIfAbsent(ref.id(), k -> new ArrayList<>()).add(e.path() + ": " + rootMessage(t));
                    return null;
                }));
            }
        }
        final int reusedF = reused;
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (java.util.function.Supplier<CompletableFuture<Void>> w : work) chain = chain.thenCompose(v -> w.get());
        return chain.thenApply(v -> {
            synchronized (this) {
                Set<String> offered = new HashSet<>();
                for (PackIndex.PackRef ref : idx.packs()) {
                    offered.add(ref.id());
                    if (!rebuild.contains(ref.id())) continue;
                    if (rejected.containsKey(ref.id())) { server.remove(ref.id()); continue; }
                    Set<String> lazy = new HashSet<>();
                    for (KnowledgePack.Entry e : ref.entries()) if (e.kind().equals("image")) lazy.add(e.path());
                    KnowledgePack.Policy pol = ref.id().equals(CORE_PACK) ? KnowledgePack.Policy.RECEIVED_CORE : KnowledgePack.Policy.RECEIVED;
                    KnowledgePack.Result r = KnowledgePack.load("server:" + ref.id(), new TreeMap<>(got.get(ref.id())), pol, lazy);
                    if (!r.ok()) { rejected.put(ref.id(), r.errors()); server.remove(ref.id()); continue; }
                    if (!r.pack().id().equals(ref.id())) { rejected.put(ref.id(), List.of("manifest id differs from the index")); server.remove(ref.id()); continue; }
                    server.put(ref.id(), new Loaded(r.pack(), ref, false));
                }
                server.keySet().removeIf(k -> !offered.contains(k));
                revision++;
                rebuildDocs();
                return new SyncReport(idx.packs().size(), reusedF, (int) fetched[0], fetched[1], Map.copyOf(rejected));
            }
        });
    }

    /** Bytes of a file with this hash from any loaded pack (built-in or server), else null. */
    private synchronized byte[] localBytes(String sha) {
        for (Map<String, Loaded> m : List.of(builtIn, server)) {
            for (Loaded l : m.values()) {
                for (KnowledgePack.Entry e : l.pack().entries()) if (e.sha256().equals(sha)) return l.pack().bytes(e.path());
            }
        }
        return null;
    }

    private static CompletableFuture<byte[]> fetch(KnowledgeSync sync, String packId, KnowledgePack.Entry e) {
        if (e.bytes() > KnowledgePack.MAX_PACK_BYTES) return CompletableFuture.failedFuture(new IllegalStateException("too large"));
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream((int) Math.min(e.bytes(), FILE_CHUNK));
        return fetchFrom(sync, packId, e, 0, out).thenApply(v -> {
            byte[] b = out.toByteArray();
            if (b.length != e.bytes() || !KnowledgePack.sha256(b).equals(e.sha256())) throw new IllegalStateException("hash or size mismatch");
            return b;
        });
    }

    private static CompletableFuture<Void> fetchFrom(KnowledgeSync sync, String packId, KnowledgePack.Entry e, long off, java.io.ByteArrayOutputStream out) {
        if (off >= e.bytes()) return CompletableFuture.completedFuture(null);
        int n = (int) Math.min(FILE_CHUNK, e.bytes() - off);
        return sync.file(packId, e.path(), e.sha256(), off, n).thenCompose(b -> {
            if (b == null || b.length == 0 || b.length > n) throw new IllegalStateException("bad chunk");
            out.write(b, 0, b.length);
            return fetchFrom(sync, packId, e, off + b.length, out);
        });
    }

    private static String rootMessage(Throwable t) {
        while (t.getCause() != null && t != t.getCause()) t = t.getCause();
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    // ------------------------------------------------------------------ reading

    private Loaded find(String articleId) {
        for (Loaded l : server.values()) if (l.pack().hasArticle(articleId)) return l;
        for (Loaded l : builtIn.values()) if (l.pack().hasArticle(articleId)) return l;
        return null;
    }

    /** True when the article comes from a server pack (else built-in). */
    public synchronized boolean fromServer(String articleId) {
        Loaded l = find(articleId);
        return l != null && !l.builtIn();
    }

    /** Audience of an article (PLAYER … DEVELOPER), null when unknown. */
    public synchronized String audienceOf(String articleId) {
        Loaded l = find(articleId);
        return l == null ? null : l.pack().articleAudience(articleId);
    }

    /** True when a profile (PLAYER, MODERATOR, ADMINISTRATOR, DEVELOPER) may read an audience. */
    public static boolean audienceAllows(String profile, String audience) {
        int have = KnowledgePack.AUDIENCES.indexOf(profile), need = KnowledgePack.AUDIENCES.indexOf(audience);
        return need >= 0 && have >= need;
    }

    /** Article ids visible to a profile (built-in help is filtered the same way the server filters its packs). */
    public synchronized List<ArticleSummary> search(String text, String locale, int limit, String profile) {
        List<ArticleSummary> out = new ArrayList<>();
        for (ArticleSummary a : search(text, locale, Integer.MAX_VALUE)) {
            String aud = audienceOf(a.id());
            if (profile == null || aud == null || audienceAllows(profile, aud)) out.add(a);
            if (out.size() >= Math.max(1, limit)) break;
        }
        return out;
    }

    public synchronized Article article(String id, String locale) {
        Loaded l = find(id);
        if (l == null) return null;
        return toArticle(l, id, locale);
    }

    public synchronized List<ArticleSummary> search(String text, String locale, int limit) {
        String q = norm(text);
        Set<String> expanded = expand(q, locale);
        List<ArticleSummary> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Loaded l : all()) {
            for (String id : l.pack().articleIds()) {
                if (!seen.add(id)) continue;
                Article a = toArticle(l, id, locale);
                if (q.isEmpty() || matches(a, expanded)) {
                    out.add(new ArticleSummary(a.id(), a.locale(), a.title(), a.category(), a.version(), a.summary(), a.packId()));
                    if (out.size() >= Math.max(1, limit)) return out;
                }
            }
        }
        return out;
    }

    public synchronized List<KnowledgeCategory> categories(String locale) { return categories(locale, null); }

    /** Categories with the articles {@code profile} may read; empty ones are left out (null = all). */
    public synchronized List<KnowledgeCategory> categories(String locale, String profile) {
        Map<String, KnowledgeCategory> out = new LinkedHashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (Loaded l : all()) {
            for (String id : l.pack().articleIds()) {
                if (!seen.add(id)) continue;
                if (profile != null && !audienceAllows(profile, l.pack().articleAudience(id))) continue;
                counts.merge(String.valueOf(l.pack().article(id).get("category")), 1, Integer::sum);
            }
        }
        for (Loaded l : all()) {
            for (Map.Entry<String, Map<String, String>> c : l.pack().categories().entrySet()) {
                if (out.containsKey(c.getKey()) || profile != null && !counts.containsKey(c.getKey())) continue;
                String title = c.getValue().getOrDefault(locale, c.getValue().getOrDefault("en_us", c.getKey()));
                out.put(c.getKey(), new KnowledgeCategory(c.getKey(), title, l.pack().id(), counts.getOrDefault(c.getKey(), 0)));
            }
        }
        return new ArrayList<>(out.values());
    }

    /** Like {@link #image(ImageRef, KnowledgeSync)}, but only an image of an article {@code profile} may read. */
    public CompletableFuture<byte[]> image(ImageRef ref, KnowledgeSync sync, String profile) {
        String[] pp = split(ref.id());
        synchronized (this) {
            Loaded l = pp == null ? null : server.containsKey(pp[0]) ? server.get(pp[0]) : builtIn.get(pp[0]);
            if (l == null || l.pack().visibleEntries(a -> audienceAllows(profile, a)).stream().noneMatch(e -> e.path().equals(pp[1]))
                    && (l.ref() == null || l.ref().entry(pp[1]) == null)) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("no such image"));
            }
        }
        return image(ref, sync);
    }

    /** Image bytes, validated: built-in from the jar, server images from cache or fetched on demand. */
    public CompletableFuture<byte[]> image(ImageRef ref, KnowledgeSync sync) {
        String[] pp = split(ref.id());
        if (pp == null) return CompletableFuture.failedFuture(new IllegalArgumentException("bad image id"));
        Loaded l;
        synchronized (this) {
            l = builtIn.containsKey(pp[0]) && !server.containsKey(pp[0]) ? builtIn.get(pp[0]) : server.get(pp[0]);
        }
        if (l == null) return CompletableFuture.failedFuture(new IllegalArgumentException("unknown pack"));
        byte[] local = l.pack().bytes(pp[1]);
        if (local != null) return CompletableFuture.completedFuture(local);
        KnowledgePack.Entry e = l.ref() == null ? null : l.ref().entry(pp[1]);
        if (e == null || !e.kind().equals("image")) return CompletableFuture.failedFuture(new IllegalArgumentException("not an image of this pack"));
        byte[] c = cache.get(e.sha256());
        boolean cached = c != null;
        CompletableFuture<byte[]> f = c != null ? CompletableFuture.completedFuture(c)
                : sync == null ? CompletableFuture.failedFuture(new IllegalStateException("not connected")) : fetch(sync, pp[0], e);
        return f.thenApply(b -> {
            try {
                PngGuard.check(b);
            } catch (PngGuard.Invalid x) {
                throw new IllegalStateException("image rejected: " + x.getMessage());
            }
            if (!cached) cache.put(e.sha256(), b);
            return b;
        });
    }

    // ------------------------------------------------------------------ conversion

    private List<Loaded> all() {
        List<Loaded> l = new ArrayList<>(server.values());
        for (Map.Entry<String, Loaded> e : builtIn.entrySet()) if (!server.containsKey(e.getKey())) l.add(e.getValue());
        return l;
    }

    private Article toArticle(Loaded l, String id, String locale) {
        Map<String, Object> a = l.pack().article(id);
        Map<String, Object> texts = Json.obj(a.get("text"));
        String loc = texts.containsKey(locale) ? locale : "en_us";
        Map<String, Object> t = Json.obj(texts.get(loc));
        List<Article.Block> blocks = new ArrayList<>();
        for (Object o : Json.arr(t.get("blocks"))) {
            Map<String, Object> b = Json.obj(o);
            switch (String.valueOf(b.get("type"))) {
                case "text" -> blocks.add(new Article.Text(s(b, "markdown")));
                case "image" -> blocks.add(new Article.Image(imageRef(l, s(b, "path")), s(b, "caption")));
                case "metric" -> blocks.add(new Article.Metric(s(b, "metricId"), s(b, "normal"), s(b, "explanation")));
                case "steps" -> blocks.add(new Article.Steps(Json.strings(b, "steps")));
                case "link" -> blocks.add(new Article.Link(s(b, "article"), s(b, "title")));
                case "action" -> blocks.add(new Article.ActionRef(s(b, "actionId"), s(b, "label")));
                case "command" -> blocks.add(new Article.Command(s(b, "syntax"), s(b, "explanation")));
                case "table" -> {
                    List<List<String>> rows = new ArrayList<>();
                    for (Object r : Json.arr(b.get("rows"))) {
                        List<String> cells = new ArrayList<>();
                        for (Object c : Json.arr(r)) cells.add(cell(c));
                        rows.add(cells);
                    }
                    List<String> cols = new ArrayList<>();
                    for (Object c : Json.arr(b.get("columns"))) cols.add(cell(c));
                    blocks.add(new Article.Table(cols, rows, s(b, "caption")));
                }
                case "comparison" -> {
                    Map<String, Object> n = Json.obj(b.get("normal")), p = Json.obj(b.get("problem"));
                    blocks.add(new Article.Comparison(s(b, "title"), s(n, "text"), n.get("image") == null ? null : imageRef(l, s(n, "image")),
                            s(p, "text"), p.get("image") == null ? null : imageRef(l, s(p, "image"))));
                }
                case "telemetry" -> {
                    List<double[]> samples = new ArrayList<>();
                    for (Object x : Json.arr(b.get("samples"))) {
                        List<Object> pair = Json.arr(x);
                        samples.add(new double[] {((Number) pair.get(0)).doubleValue(), ((Number) pair.get(1)).doubleValue()});
                    }
                    blocks.add(new Article.Telemetry(s(b, "metricId"), s(b, "unit"), samples, s(b, "caption")));
                }
                default -> { }   // validated packs contain no other types
            }
        }
        String hash = "";
        for (KnowledgePack.Entry e : l.pack().entries()) if (e.path().equals("articles/" + id + ".json")) hash = e.sha256();
        int version = ((Number) a.get("version")).intValue();
        return new Article(id, loc, s(t, "title"), String.valueOf(a.get("category")), version, hash, blocks, Json.strings(t, "synonyms"),
                s(t, "summary"), Json.strings(a, "related"), l.pack().id());
    }

    private static String cell(Object c) {
        if (c instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue()) && Math.abs(n.doubleValue()) < 1e15) return Long.toString(n.longValue());
        return String.valueOf(c);
    }

    private ImageRef imageRef(Loaded l, String path) {
        String id = l.pack().id() + "/" + path;
        byte[] b = l.pack().bytes(path);
        if (b != null) {
            try {
                PngGuard.Info i = PngGuard.check(b);
                return new ImageRef(id, "image/png", b.length, i.width(), i.height(), KnowledgePack.sha256(b));
            } catch (PngGuard.Invalid e) {
                return new ImageRef(id, "image/png", b.length, 0, 0, KnowledgePack.sha256(b));
            }
        }
        KnowledgePack.Entry e = l.ref() == null ? null : l.ref().entry(path);
        return new ImageRef(id, "image/png", e == null ? 0 : e.bytes(), 0, 0, e == null ? "" : e.sha256());
    }

    /** "packns:packname/images/x.png" → {packId, path} */
    private static String[] split(String imageId) {
        if (imageId == null) return null;
        int i = imageId.indexOf('/');
        if (i <= 0) return null;
        String pack = imageId.substring(0, i), path = imageId.substring(i + 1);
        if (KnowledgePack.pathProblem(path) != null || !path.startsWith("images/")) return null;
        return new String[] {pack, path};
    }

    private static String s(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? "" : String.valueOf(v);
    }

    // ------------------------------------------------------------------ search

    static String norm(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).trim(); }

    private Set<String> expand(String q, String locale) {
        Set<String> out = new HashSet<>();
        if (q.isEmpty()) return out;
        out.add(q);
        for (String word : q.split("\\s+")) out.addAll(synonymsOf(word));
        out.addAll(synonymsOf(q));
        return out;
    }

    private static boolean matches(Article a, Set<String> terms) {
        StringBuilder hay = new StringBuilder();
        hay.append(a.id()).append(' ').append(a.title()).append(' ').append(a.summary()).append(' ').append(a.category());
        for (String s : a.synonyms()) hay.append(' ').append(s);
        for (Article.Block b : a.blocks()) if (b instanceof Article.Text t) hay.append(' ').append(t.markdown());
        String h = hay.toString().toLowerCase(Locale.ROOT);
        for (String t : terms) if (t.length() >= 2 && h.contains(t)) return true;
        return false;
    }

    /** synonyms.json: {"groups": [[word, word, …], …]} (uk_ua and en_us words mixed) → word → group id. */
    private static Map<String, String> loadSynonyms() {
        Map<String, String> out = new HashMap<>();
        try (java.io.InputStream in = KnowledgeStore.class.getResourceAsStream("/net/nestworld/inspector/sdk/bundled/synonyms.json")) {
            if (in == null) return out;
            Map<String, Object> root = Json.obj(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            int g = 0;
            for (Object o : Json.arr(root.get("groups"))) {
                String gid = "g" + g++;
                for (Object w : Json.arr(o)) out.putIfAbsent(norm(String.valueOf(w)), gid);
            }
        } catch (java.io.IOException | RuntimeException e) {
            return new HashMap<>();
        }
        return out;
    }

    /** Words equivalent to {@code word} in the bundled synonym groups (uk_ua and en_us), including itself. */
    public Set<String> synonymsOf(String word) {
        String w = norm(word);
        Set<String> out = new HashSet<>();
        if (w.isEmpty()) return out;
        out.add(w);
        String g = synonyms.get(w);
        if (g != null) for (Map.Entry<String, String> e : synonyms.entrySet()) if (e.getValue().equals(g)) out.add(e.getKey());
        return out;
    }

    // ------------------------------------------------------------------ command metadata (INS-021 level 2)

    private void rebuildDocs() {
        CommandDocs d = CommandDocs.empty();
        boolean serverCore = false;
        for (Loaded l : server.values()) if (l.pack().id().equals(CORE_PACK) && !l.pack().commandFiles().isEmpty()) serverCore = true;
        if (!serverCore) d.addLenient(baseDocs);
        for (Loaded l : all()) {
            for (String f : l.pack().commandFiles()) {
                try {
                    d.addLenient(new String(l.pack().bytes(f), StandardCharsets.UTF_8), l.pack().namespace());
                } catch (RuntimeException e) {
                    // validated already; a conflict with the bundled docs keeps the bundled entry
                }
            }
        }
        docs = d;
    }
}
