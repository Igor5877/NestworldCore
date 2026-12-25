package net.nestworld.inspector.sdk.knowledge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.nestworld.inspector.sdk.internal.Json;

/**
 * INS-014 sync index: which knowledge packs a server offers THIS user (already permission-filtered by the server) and
 * the hash of every file. The client compares hashes with its cache and fetches only files it does not have; images
 * are fetched on demand. Immutable; value equality.
 *
 * <p>Wire form (inside the server's {@code knowledge.index} section, one top-level key per pack so a stream delta
 * carries only changed packs): {@code {id, version, hash, namespace, title{loc}, entries:[{path, kind, sha256, bytes,
 * id, version, audience}]}}. {@link #fromWire} validates sizes and paths and drops nothing silently: a bad entry fails
 * the whole pack.
 */
public record PackIndex(long revision, List<PackRef> packs) {
    public static final int MAX_PACKS = 64;

    public PackIndex {
        packs = List.copyOf(packs);
    }

    /** One pack as offered by the server. */
    public record PackRef(String id, String version, String hash, String namespace, Map<String, String> title,
                          List<KnowledgePack.Entry> entries) {
        public PackRef {
            title = Map.copyOf(title);
            entries = List.copyOf(entries);
        }

        public KnowledgePack.Entry entry(String path) {
            for (KnowledgePack.Entry e : entries) if (e.path().equals(path)) return e;
            return null;
        }
    }

    /** A file the client still needs. */
    public record FileRef(String packId, String path, String sha256, long bytes) {}

    public static PackIndex of(long revision, List<KnowledgePack> packs, Predicate<String> audienceAllowed) {
        List<PackRef> out = new ArrayList<>();
        for (KnowledgePack p : packs) {
            Map<String, String> title = new LinkedHashMap<>();
            for (String l : KnowledgePack.LOCALES) title.put(l, p.title(l));
            out.add(new PackRef(p.id(), p.version(), p.hash(), p.namespace(), title, p.visibleEntries(audienceAllowed)));
        }
        return new PackIndex(revision, out);
    }

    public PackRef pack(String id) {
        for (PackRef p : packs) if (p.id().equals(id)) return p;
        return null;
    }

    /**
     * Files to fetch: every non-image entry whose hash {@code have} does not know (images only when
     * {@code withImages}). Ordered: manifest first, then commands, then articles, then images.
     */
    public List<FileRef> missing(Predicate<String> have, boolean withImages) {
        List<FileRef> out = new ArrayList<>();
        for (String kind : List.of("manifest", "commands", "article", "image")) {
            if (kind.equals("image") && !withImages) continue;
            for (PackRef p : packs) {
                for (KnowledgePack.Entry e : p.entries()) {
                    if (e.kind().equals(kind) && !have.test(e.sha256())) out.add(new FileRef(p.id(), e.path(), e.sha256(), e.bytes()));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ wire (plain maps; the transport maps NBT ⇄ maps)

    public Map<String, Object> toWire() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (PackRef p : packs) m.put(p.id(), packToWire(p));
        return m;
    }

    public static Map<String, Object> packToWire(PackRef p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id());
        m.put("version", p.version());
        m.put("hash", p.hash());
        m.put("namespace", p.namespace());
        m.put("title", new LinkedHashMap<>(p.title()));
        List<Object> es = new ArrayList<>();
        for (KnowledgePack.Entry e : p.entries()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("path", e.path());
            x.put("kind", e.kind());
            x.put("sha256", e.sha256());
            x.put("bytes", e.bytes());
            x.put("id", e.id());
            x.put("version", e.version());
            x.put("audience", e.audience());
            es.add(x);
        }
        m.put("entries", es);
        return m;
    }

    /** Parses the wire form; throws IllegalArgumentException naming the first problem. */
    public static PackIndex fromWire(long revision, Map<String, Object> wire) {
        if (wire.size() > MAX_PACKS) throw new IllegalArgumentException("more than " + MAX_PACKS + " packs");
        List<PackRef> out = new ArrayList<>();
        for (Map.Entry<String, Object> pe : wire.entrySet()) {
            Map<String, Object> p = Json.obj(pe.getValue());
            String id = Json.str(p, "id");
            if (id == null || !id.equals(pe.getKey())) throw new IllegalArgumentException("pack key/id mismatch " + pe.getKey());
            String hash = Json.str(p, "hash");
            if (hash == null || !hash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException(id + ": bad hash");
            Map<String, String> title = new LinkedHashMap<>();
            Object t = p.get("title");
            if (t != null) for (Map.Entry<String, Object> e : Json.obj(t).entrySet()) title.put(e.getKey(), String.valueOf(e.getValue()));
            List<KnowledgePack.Entry> entries = new ArrayList<>();
            List<Object> es = Json.arr(p.get("entries"));
            if (es.size() > KnowledgePack.MAX_FILES) throw new IllegalArgumentException(id + ": too many entries");
            for (Object o : es) {
                Map<String, Object> e = Json.obj(o);
                String path = Json.str(e, "path"), kind = Json.str(e, "kind"), sha = Json.str(e, "sha256");
                String bad = KnowledgePack.pathProblem(path);
                if (bad != null) throw new IllegalArgumentException(id + ": entry " + path + " " + bad);
                if (sha == null || !sha.matches("[0-9a-f]{64}")) throw new IllegalArgumentException(id + ": entry " + path + " bad sha256");
                if (!List.of("manifest", "article", "image", "commands").contains(kind)) throw new IllegalArgumentException(id + ": entry kind " + kind);
                long bytes = e.get("bytes") instanceof Number n ? n.longValue() : -1;
                if (bytes < 0 || bytes > KnowledgePack.MAX_PACK_BYTES) throw new IllegalArgumentException(id + ": entry " + path + " bad size");
                entries.add(new KnowledgePack.Entry(path, kind, sha, bytes, Json.str(e, "id") == null ? "" : Json.str(e, "id"),
                        e.get("version") instanceof Number v ? v.intValue() : 0, Json.str(e, "audience") == null ? "PLAYER" : Json.str(e, "audience")));
            }
            out.add(new PackRef(id, String.valueOf(p.get("version")), hash, String.valueOf(p.get("namespace")), title, entries));
        }
        return new PackIndex(revision, out);
    }
}
