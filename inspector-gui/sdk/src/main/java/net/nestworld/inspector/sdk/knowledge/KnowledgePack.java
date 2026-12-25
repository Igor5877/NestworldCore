package net.nestworld.inspector.sdk.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.nestworld.inspector.sdk.internal.Json;

/**
 * INS-014 / INS-021 level 2: a versioned knowledge pack — articles, PNG images and optional command metadata for
 * commands — loaded from files and validated (format 1, see docs/KNOWLEDGE-PACKS.md). Adding material needs no Java:
 * a pack is a folder (or a folder inside a mod jar) with {@code manifest.json}, {@code articles/*.json},
 * {@code images/*.png} and {@code commands/*.json}.
 *
 * <p>Validation (fail closed: a pack with any error is not loaded): schema and types; paths (relative, lower-case
 * {@code [a-z0-9_.-]} segments, no {@code ..}, no absolute paths, no back-slashes, known top-level folders only, no
 * symbolic links); file count, file and pack weight; images through {@link PngGuard} (format, decoded dimensions and
 * decoded size); block types (unknown types are forbidden: an article can never contain code, a script, HTML, an
 * external URL or an automatically executed command — commands are shown, actions are referenced by id only);
 * required translations; internal links (articles, images, categories); command metadata (roots the pack may document,
 * reserved Core and vanilla roots, risk values, secret arguments).
 *
 * <p>Shared source: an identical copy lives in the Core ({@code net.nestworld.knowledge}); keep both equal except
 * the package and import lines (a test compares them). Pure Java, no game classes, any thread; instances immutable.
 */
public final class KnowledgePack {
    public static final int FORMAT = 1;
    public static final List<String> AUDIENCES = List.of("PLAYER", "MODERATOR", "ADMINISTRATOR", "DEVELOPER");
    public static final List<String> LOCALES = List.of("en_us", "uk_ua");
    public static final List<String> RISKS = List.of("READ", "DIAGNOSTIC", "MODIFY", "DISRUPTIVE", "DESTRUCTIVE", "DEVELOPER", "UNKNOWN");
    public static final Set<String> BLOCK_TYPES = Set.of("text", "image", "metric", "steps", "link", "action", "command", "table",
            "comparison", "telemetry");
    /** Root commands of vanilla 1.20.1 (dedicated server) and Forge: third-party packs may not document them. */
    public static final Set<String> RESERVED_ROOTS = Set.of("advancement", "attribute", "ban", "ban-ip", "banlist", "bossbar", "clear",
            "clone", "damage", "data", "datapack", "debug", "defaultgamemode", "deop", "difficulty", "effect", "enchant", "execute",
            "experience", "fill", "fillbiome", "forceload", "function", "gamemode", "gamerule", "give", "help", "item", "jfr", "kick",
            "kill", "list", "locate", "loot", "me", "msg", "op", "pardon", "pardon-ip", "particle", "perf", "place", "playsound",
            "publish", "random", "recipe", "reload", "return", "ride", "save-all", "save-off", "save-on", "say", "schedule", "scoreboard", "seed",
            "setblock", "setidletimeout", "setworldspawn", "spawnpoint", "spectate", "spreadplayers", "stop", "stopsound", "summon",
            "tag", "team", "teammsg", "teleport", "tell", "tellraw", "time", "title", "tm", "tp", "trigger", "w", "weather",
            "whitelist", "worldborder", "xp", "forge", "config", "nestworld");
    public static final int MAX_FILES = 512, MAX_PATH = 128;
    public static final long MAX_PACK_BYTES = 16L * 1024 * 1024;
    public static final int MAX_MANIFEST = 64 * 1024, MAX_ARTICLE = 256 * 1024, MAX_COMMANDS = 2 * 1024 * 1024;
    public static final int MAX_BLOCKS = 200, MAX_TEXT = 8000, MAX_TITLE = 120, MAX_SHORT = 400;

    private static final Pattern SEGMENT = Pattern.compile("[a-z0-9_][a-z0-9_.-]{0,63}");
    private static final Pattern NAME = Pattern.compile("[a-z0-9_][a-z0-9_.-]{0,63}");
    private static final Pattern PACK_ID = Pattern.compile("[a-z0-9_.-]{1,48}:[a-z0-9_.-]{1,64}");
    private static final Pattern METRIC_ID = Pattern.compile("[a-z0-9_]+(\\.[a-zA-Z0-9_]+){0,6}");
    private static final Pattern ACTION_ID = Pattern.compile("[a-z0-9_.:-]{1,96}");
    private static final Pattern LITERAL = Pattern.compile("[a-zA-Z0-9_.:+-][a-zA-Z0-9_.:+/-]{0,63}");
    private static final Pattern ARG = Pattern.compile("<[a-zA-Z0-9_-]{1,48}>");
    /** Text that could load or run something: HTML tags, URL schemes, markdown images, NUL. */
    private static final Pattern FORBIDDEN = Pattern.compile(
            "(?i)<\\s*/?\\s*(script|iframe|img|object|embed|style|link|meta|svg|form)\\b|<\\s*a\\s+href|\\b(https?|ftp|file)://|\\b(javascript|vbscript)\\s*:|\\bdata:[a-z]+/|!\\[|\u0000");

    /**
     * Load policy. {@code coreBuiltIn}: the Core's built-in pack (may document {@code /nestworld}); {@code
     * requireAllLocales}: en_us AND uk_ua everywhere; {@code partial}: a permission-filtered subset received by a
     * client (links to articles the user may not see are allowed and shown as unavailable; images may arrive later).
     */
    public record Policy(boolean coreBuiltIn, boolean requireAllLocales, boolean partial) {
        public static final Policy CORE = new Policy(true, true, false);
        public static final Policy THIRD_PARTY = new Policy(false, false, false);
        /** Client side: what a server sent (already validated there; checked again here). */
        public static final Policy RECEIVED = new Policy(false, false, true);
        public static final Policy RECEIVED_CORE = new Policy(true, false, true);
    }

    /**
     * One file of the pack as served for sync.
     *
     * @param kind     manifest, article, image or commands
     * @param id       article id (articles), else ""
     * @param version  article version (articles), else 0
     * @param audience lowest profile allowed to receive it
     */
    public record Entry(String path, String kind, String sha256, long bytes, String id, int version, String audience) {}

    /** Load result: {@code pack} is null when {@code errors} is not empty (fail closed). */
    public record Result(KnowledgePack pack, List<String> errors) {
        public boolean ok() { return pack != null; }
    }

    private final String source, id, version, namespace, articlePrefix, audience, hash;
    private final Map<String, String> title;
    private final List<String> commandRoots;
    private final Map<String, Map<String, String>> categories;
    private final List<Entry> entries;
    private final Map<String, byte[]> files;
    private final Map<String, Map<String, Object>> articles;
    private final Map<String, String> articleAudience;
    private final Set<String> externalLinks;

    private KnowledgePack(String source, String id, String version, String namespace, String articlePrefix, String audience,
                          Map<String, String> title, List<String> commandRoots, Map<String, Map<String, String>> categories,
                          List<Entry> entries, Map<String, byte[]> files, Map<String, Map<String, Object>> articles,
                          Map<String, String> articleAudience, Set<String> externalLinks) {
        this.source = source;
        this.id = id;
        this.version = version;
        this.namespace = namespace;
        this.articlePrefix = articlePrefix;
        this.audience = audience;
        this.title = Map.copyOf(title);
        this.commandRoots = List.copyOf(commandRoots);
        this.categories = Collections.unmodifiableMap(new LinkedHashMap<>(categories));
        this.entries = List.copyOf(entries);
        this.files = Map.copyOf(files);
        this.articles = Collections.unmodifiableMap(new LinkedHashMap<>(articles));
        this.articleAudience = Map.copyOf(articleAudience);
        this.externalLinks = Set.copyOf(externalLinks);
        StringBuilder h = new StringBuilder();
        for (Entry e : this.entries) h.append(e.path()).append('\u0000').append(e.sha256()).append('\n');
        this.hash = sha256(h.toString().getBytes(StandardCharsets.UTF_8));
    }

    public String source() { return source; }

    public String id() { return id; }

    public String version() { return version; }

    public String namespace() { return namespace; }

    public String articlePrefix() { return articlePrefix; }

    /** Default audience of the pack (articles may raise or lower their own). */
    public String audience() { return audience; }

    public String title(String locale) { return title.getOrDefault(locale, title.getOrDefault("en_us", id)); }

    public List<String> commandRoots() { return commandRoots; }

    /** category id → locale → title */
    public Map<String, Map<String, String>> categories() { return categories; }

    /** Every file, sorted by path, with its hash. */
    public List<Entry> entries() { return entries; }

    /** Hash over all entries (path + sha256): equal hash = equal content. */
    public String hash() { return hash; }

    public byte[] bytes(String path) {
        byte[] b = files.get(path);
        return b == null ? null : b.clone();
    }

    public Set<String> articleIds() { return articles.keySet(); }

    public boolean hasArticle(String articleId) { return articles.containsKey(articleId); }

    /** The validated article JSON (maps / lists / strings / numbers). */
    public Map<String, Object> article(String articleId) { return articles.get(articleId); }

    public String articleAudience(String articleId) { return articleAudience.get(articleId); }

    /** Article ids linked from this pack that belong to other packs (checked by {@link #validateSet}). */
    public Set<String> externalLinks() { return externalLinks; }

    public List<String> commandFiles() {
        List<String> out = new ArrayList<>();
        for (Entry e : entries) if (e.kind().equals("commands")) out.add(e.path());
        return out;
    }

    public String summary() {
        long img = entries.stream().filter(e -> e.kind().equals("image")).count();
        long bytes = entries.stream().mapToLong(Entry::bytes).sum();
        return id + " " + version + ": " + articles.size() + " article(s), " + img + " image(s), " + commandFiles().size()
                + " command file(s), " + bytes + " bytes, hash " + hash.substring(0, 12);
    }

    /** Entries a caller may receive: manifest, its articles, images used by those articles, command files (pack audience). */
    public List<Entry> visibleEntries(Predicate<String> audienceAllowed) {
        Set<String> images = new HashSet<>();
        for (Map.Entry<String, Map<String, Object>> a : articles.entrySet()) {
            if (audienceAllowed.test(articleAudience.get(a.getKey()))) collectImages(a.getValue(), images);
        }
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            boolean ok = switch (e.kind()) {
                case "manifest" -> true;
                case "article" -> audienceAllowed.test(e.audience());
                case "image" -> images.contains(e.path());
                default -> audienceAllowed.test(audience);
            };
            if (ok) out.add(e);
        }
        return out;
    }

    // ================================================================================================ loading

    /** Loads a pack folder (no symbolic links, depth ≤ 3). */
    public static Result loadDirectory(Path dir, Policy policy) {
        Map<String, byte[]> files = new TreeMap<>();
        List<String> errors = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir, 3)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                if (Files.isSymbolicLink(p)) { errors.add(rel(dir, p) + ": symbolic links are not allowed"); continue; }
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) continue;
                if (files.size() >= MAX_FILES) { errors.add("more than " + MAX_FILES + " files"); break; }
                long size = Files.size(p);
                if (size > MAX_PACK_BYTES) { errors.add(rel(dir, p) + ": file too large"); continue; }
                files.put(rel(dir, p), Files.readAllBytes(p));
            }
        } catch (IOException | RuntimeException e) {
            errors.add("cannot read " + dir.getFileName() + ": " + e.getClass().getSimpleName());
        }
        if (!errors.isEmpty()) return new Result(null, errors);
        return load(String.valueOf(dir.getFileName()), files, policy);
    }

    /** Loads a pack whose manifest lists its files ({@code "files": [...]}) through {@code reader} (null = missing). */
    public static Result loadListed(String source, Function<String, byte[]> reader, Policy policy) {
        byte[] m = reader.apply("manifest.json");
        if (m == null) return new Result(null, List.of("manifest.json missing"));
        Map<String, byte[]> files = new TreeMap<>();
        files.put("manifest.json", m);
        try {
            Object root = Json.parse(new String(m, StandardCharsets.UTF_8));
            for (Object o : Json.arr(Json.obj(root).get("files"))) {
                String p = String.valueOf(o);
                String bad = pathProblem(p);
                if (bad != null) return new Result(null, List.of("manifest files: '" + p + "' " + bad));
                byte[] b = reader.apply(p);
                if (b == null) return new Result(null, List.of("manifest files: '" + p + "' is listed but missing"));
                files.put(p, b);
            }
        } catch (RuntimeException e) {
            return new Result(null, List.of("manifest.json: " + e.getMessage()));
        }
        return load(source, files, policy);
    }

    private static String rel(Path dir, Path p) {
        return dir.relativize(p).toString().replace(java.io.File.separatorChar, '/');
    }

    /** Null when the path is acceptable, else the reason. */
    public static String pathProblem(String p) {
        if (p == null || p.isEmpty()) return "empty path";
        if (p.length() > MAX_PATH) return "path too long";
        if (p.indexOf('\\') >= 0) return "back-slash in path";
        if (p.startsWith("/") || p.contains(":")) return "absolute path";
        String[] seg = p.split("/", -1);
        if (seg.length > 3) return "too deep";
        for (String s : seg) {
            if (s.isEmpty()) return "empty path segment";
            if (s.equals(".") || s.equals("..")) return "path traversal";
            if (!SEGMENT.matcher(s).matches()) return "illegal characters (lower-case a-z 0-9 _ . - only)";
        }
        if (seg.length == 1) return p.equals("manifest.json") ? null : "unknown top-level file";
        String top = seg[0];
        if (seg.length != 2) return "unexpected sub-folder";
        return switch (top) {
            case "articles", "commands" -> p.endsWith(".json") ? null : "only .json files in " + top + "/";
            case "images" -> p.endsWith(".png") ? null : "only .png files in images/";
            default -> "unknown folder '" + top + "'";
        };
    }

    /** Validates and loads a pack from its files (path → bytes). Pure. */
    public static Result load(String source, Map<String, byte[]> files, Policy policy) {
        return load(source, files, policy, Set.of());
    }

    /**
     * @param lazyImages image paths announced by the sender but not downloaded yet (client: images on demand); they
     *                   count as present for references and are checked by {@link PngGuard} when fetched
     */
    public static Result load(String source, Map<String, byte[]> files, Policy policy, Set<String> lazyImages) {
        List<String> err = new ArrayList<>();
        long total = 0;
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            String bad = pathProblem(f.getKey());
            if (bad != null) err.add(f.getKey() + ": " + bad);
            total += f.getValue().length;
        }
        if (files.size() > MAX_FILES) err.add("more than " + MAX_FILES + " files");
        if (total > MAX_PACK_BYTES) err.add("pack larger than " + MAX_PACK_BYTES + " bytes");
        byte[] mb = files.get("manifest.json");
        if (mb == null) err.add("manifest.json missing");
        if (!err.isEmpty()) return new Result(null, err);
        if (mb.length > MAX_MANIFEST) return new Result(null, List.of("manifest.json larger than " + MAX_MANIFEST + " bytes"));

        Map<String, Object> man;
        try {
            man = Json.obj(Json.parse(utf8(mb)));
        } catch (RuntimeException e) {
            return new Result(null, List.of("manifest.json: " + e.getMessage()));
        }
        Object fmt = man.get("format");
        if (!(fmt instanceof Number n) || n.intValue() != FORMAT) err.add("manifest: format must be " + FORMAT);
        String id = str(man, "id"), version = str(man, "version"), ns = str(man, "namespace");
        if (id == null || !PACK_ID.matcher(id).matches()) err.add("manifest: id must look like namespace:name (lower case)");
        if (version == null || version.isBlank() || version.length() > 32) err.add("manifest: version missing or longer than 32");
        if (ns == null || !NAME.matcher(ns).matches()) err.add("manifest: namespace missing or invalid");
        if (id != null && ns != null && !id.startsWith(ns + ":")) err.add("manifest: id must start with its namespace + ':'");
        String prefix = man.get("articlePrefix") == null ? ns : str(man, "articlePrefix");
        if (prefix == null || !NAME.matcher(prefix).matches()) err.add("manifest: articlePrefix invalid");
        String audience = man.get("audience") == null ? "PLAYER" : str(man, "audience");
        if (!AUDIENCES.contains(audience)) err.add("manifest: audience must be one of " + AUDIENCES);
        Map<String, String> title = localized(man.get("title"), "manifest.title", MAX_TITLE, policy, err);
        List<String> roots = new ArrayList<>();
        for (Object o : list(man.get("commandRoots"), "manifest.commandRoots", err)) {
            String r = String.valueOf(o);
            if (!LITERAL.matcher(r).matches()) err.add("manifest: command root '" + r + "' invalid");
            else if (RESERVED_ROOTS.contains(r) && !(policy.coreBuiltIn() && r.equals("nestworld"))) {
                err.add("manifest: command root '" + r + "' is reserved (vanilla, Forge or Core) and cannot be documented by this pack");
            }
            roots.add(r);
        }
        if (!policy.coreBuiltIn() && "nestworld".equals(ns)) err.add("manifest: namespace 'nestworld' is reserved for the Core");
        Map<String, Map<String, String>> categories = new LinkedHashMap<>();
        for (Object o : list(man.get("categories"), "manifest.categories", err)) {
            if (!(o instanceof Map)) { err.add("manifest: category must be an object"); continue; }
            Map<String, Object> c = Json.obj(o);
            String cid = str(c, "id");
            if (cid == null || !NAME.matcher(cid).matches()) { err.add("manifest: category id invalid"); continue; }
            if (categories.containsKey(cid)) err.add("manifest: category '" + cid + "' twice");
            categories.put(cid, localized(c.get("title"), "category " + cid + ".title", MAX_TITLE, policy, err));
        }
        Object listed = man.get("files");
        if (listed != null && !policy.partial()) {
            Set<String> l = new HashSet<>();
            for (Object o : list(listed, "manifest.files", err)) l.add(String.valueOf(o));
            for (String p : files.keySet()) if (!p.equals("manifest.json") && !l.contains(p)) err.add(p + ": present but not listed in manifest.files");
            for (String p : l) if (!files.containsKey(p)) err.add(p + ": listed in manifest.files but missing");
        }
        if (!err.isEmpty()) return new Result(null, err);

        // images first (articles reference them)
        Set<String> images = new HashSet<>();
        for (String li : lazyImages) {
            String bad = pathProblem(li);
            if (bad != null || !li.startsWith("images/")) err.add(li + ": " + (bad == null ? "not an image path" : bad));
            else images.add(li);
        }
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            if (!f.getKey().startsWith("images/")) continue;
            try {
                PngGuard.check(f.getValue());
                images.add(f.getKey());
            } catch (PngGuard.Invalid e) {
                err.add(f.getKey() + ": " + e.getMessage());
            }
        }
        Map<String, Map<String, Object>> articles = new TreeMap<>();
        Map<String, String> articleAudience = new HashMap<>();
        Map<String, Integer> articleVersion = new HashMap<>();
        Map<String, Set<String>> links = new HashMap<>();
        Set<String> usedImages = new HashSet<>();
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            if (!f.getKey().startsWith("articles/")) continue;
            String where = f.getKey();
            if (f.getValue().length > MAX_ARTICLE) { err.add(where + ": larger than " + MAX_ARTICLE + " bytes"); continue; }
            Map<String, Object> a;
            try {
                a = Json.obj(Json.parse(utf8(f.getValue())));
            } catch (RuntimeException e) {
                err.add(where + ": " + e.getMessage());
                continue;
            }
            String aid = str(a, "id");
            if (aid == null || !NAME.matcher(aid).matches() || !aid.startsWith(prefix + ".")) {
                err.add(where + ": id must be '" + prefix + ".<name>' (lower case)");
                continue;
            }
            if (!where.equals("articles/" + aid + ".json")) err.add(where + ": file name must be articles/" + aid + ".json");
            Object v = a.get("version");
            if (!(v instanceof Number vn) || vn.doubleValue() != Math.rint(vn.doubleValue()) || vn.intValue() < 1) err.add(where + ": version must be an integer ≥ 1");
            String cat = str(a, "category");
            if (cat == null || !categories.containsKey(cat)) err.add(where + ": category '" + cat + "' is not declared in the manifest");
            String aud = a.get("audience") == null ? audience : str(a, "audience");
            if (!AUDIENCES.contains(aud)) err.add(where + ": audience must be one of " + AUDIENCES);
            Set<String> ln = new HashSet<>();
            for (Object o : list(a.get("related"), where + ".related", err)) ln.add(String.valueOf(o));
            Object text = a.get("text");
            if (!(text instanceof Map)) { err.add(where + ": text missing"); continue; }
            Map<String, Object> tm = Json.obj(text);
            for (String k : tm.keySet()) if (!LOCALES.contains(k)) err.add(where + ": unknown locale '" + k + "'");
            if (!tm.containsKey("en_us")) err.add(where + ": en_us text is required");
            if (policy.requireAllLocales()) for (String l : LOCALES) if (!tm.containsKey(l)) err.add(where + ": " + l + " text is required");
            for (Map.Entry<String, Object> t : tm.entrySet()) {
                if (!(t.getValue() instanceof Map)) { err.add(where + "." + t.getKey() + ": must be an object"); continue; }
                validateText(where + "." + t.getKey(), Json.obj(t.getValue()), images, usedImages, ln, err);
            }
            for (String l : ln) if (!NAME.matcher(l).matches()) err.add(where + ": link target '" + l + "' invalid");
            articles.put(aid, a);
            articleAudience.put(aid, aud);
            articleVersion.put(aid, v instanceof Number vn2 ? vn2.intValue() : 0);
            links.put(aid, ln);
            if (!err.isEmpty() && articles.size() > 1000) break;
        }
        Set<String> external = new HashSet<>();
        for (Map.Entry<String, Set<String>> e : links.entrySet()) {
            for (String l : e.getValue()) {
                if (l.startsWith(prefix + ".")) {
                    if (!articles.containsKey(l) && !policy.partial()) err.add("articles/" + e.getKey() + ".json: broken link to '" + l + "'");
                } else {
                    external.add(l);
                }
            }
        }
        if (!policy.partial()) for (String img : images) if (!usedImages.contains(img)) err.add(img + ": not used by any article");
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            if (f.getKey().startsWith("commands/")) validateCommands(f.getKey(), f.getValue(), ns, roots, policy, err);
        }
        if (!err.isEmpty()) return new Result(null, err);

        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            String p = f.getKey();
            String kind = p.equals("manifest.json") ? "manifest" : p.startsWith("articles/") ? "article" : p.startsWith("images/") ? "image" : "commands";
            String aid = kind.equals("article") ? p.substring(9, p.length() - 5) : "";
            entries.add(new Entry(p, kind, sha256(f.getValue()), f.getValue().length, aid, kind.equals("article") ? articleVersion.get(aid) : 0,
                    kind.equals("article") ? articleAudience.get(aid) : audience));
        }
        entries.sort((x, y) -> x.path().compareTo(y.path()));
        return new Result(new KnowledgePack(source, id, version, ns, prefix, audience, title, roots, categories, entries, files,
                articles, articleAudience, external), List.of());
    }

    private static void validateText(String where, Map<String, Object> t, Set<String> images, Set<String> usedImages, Set<String> links,
                                     List<String> err) {
        text(t, "title", where, MAX_TITLE, true, err);
        text(t, "summary", where, MAX_SHORT, false, err);
        for (Object o : list(t.get("synonyms"), where + ".synonyms", err)) {
            if (!(o instanceof String s) || s.isBlank() || s.length() > 60) err.add(where + ".synonyms: each synonym is a string of 1..60 characters");
            else forbidden(s, where + ".synonyms", err);
        }
        List<Object> blocks = list(t.get("blocks"), where + ".blocks", err);
        if (blocks.isEmpty()) err.add(where + ": at least one block");
        if (blocks.size() > MAX_BLOCKS) err.add(where + ": more than " + MAX_BLOCKS + " blocks");
        int i = 0;
        for (Object o : blocks) {
            String w = where + ".blocks[" + i++ + "]";
            if (!(o instanceof Map)) { err.add(w + ": must be an object"); continue; }
            Map<String, Object> b = Json.obj(o);
            String type = str(b, "type");
            if (type == null || !BLOCK_TYPES.contains(type)) {
                err.add(w + ": forbidden block type '" + type + "' (allowed: " + new java.util.TreeSet<>(BLOCK_TYPES) + ")");
                continue;
            }
            switch (type) {
                case "text" -> text(b, "markdown", w, MAX_TEXT, true, err);
                case "image" -> {
                    image(b, "path", w, images, usedImages, true, err);
                    text(b, "caption", w, 300, false, err);
                    text(b, "alt", w, 300, false, err);
                }
                case "metric" -> {
                    String m = str(b, "metricId");
                    if (m == null || !METRIC_ID.matcher(m).matches()) err.add(w + ": metricId invalid");
                    text(b, "normal", w, 200, false, err);
                    text(b, "explanation", w, MAX_SHORT, false, err);
                }
                case "steps" -> {
                    List<Object> s = list(b.get("steps"), w + ".steps", err);
                    if (s.isEmpty() || s.size() > 50) err.add(w + ": 1..50 steps");
                    for (Object x : s) {
                        if (!(x instanceof String xs) || xs.isBlank() || xs.length() > 1000) err.add(w + ": each step is text of 1..1000 characters");
                        else forbidden(xs, w, err);
                    }
                }
                case "link" -> {
                    String a = str(b, "article");
                    if (a == null) err.add(w + ": article missing"); else links.add(a);
                    text(b, "title", w, MAX_TITLE, false, err);
                }
                case "action" -> {
                    String a = str(b, "actionId");
                    if (a == null || !ACTION_ID.matcher(a).matches()) err.add(w + ": actionId invalid");
                    text(b, "label", w, MAX_TITLE, true, err);
                    if (b.containsKey("parameters") || b.containsKey("autoRun") || b.containsKey("run")) {
                        err.add(w + ": an action block names an action only (no parameters, no automatic run)");
                    }
                }
                case "command" -> {
                    String s = str(b, "syntax");
                    if (s == null || !s.startsWith("/") || s.length() > 256 || s.contains("\n")) err.add(w + ": syntax must be one line starting with '/' (≤ 256)");
                    else forbidden(s, w, err);
                    text(b, "explanation", w, MAX_SHORT, false, err);
                    if (b.containsKey("autoRun") || b.containsKey("run")) err.add(w + ": commands in articles are shown only, never run");
                }
                case "table" -> {
                    List<Object> cols = list(b.get("columns"), w + ".columns", err);
                    if (cols.isEmpty() || cols.size() > 12) err.add(w + ": 1..12 columns");
                    for (Object c : cols) cell(c, w, err);
                    List<Object> rows = list(b.get("rows"), w + ".rows", err);
                    if (rows.size() > 100) err.add(w + ": at most 100 rows");
                    for (Object r : rows) {
                        List<Object> cells = list(r, w + ".rows[]", err);
                        if (cells.size() != cols.size()) err.add(w + ": every row needs " + cols.size() + " cells");
                        for (Object c : cells) cell(c, w, err);
                    }
                    text(b, "caption", w, 300, false, err);
                }
                case "comparison" -> {
                    text(b, "title", w, MAX_TITLE, false, err);
                    for (String side : new String[] {"normal", "problem"}) {
                        Object s = b.get(side);
                        if (!(s instanceof Map)) { err.add(w + ": '" + side + "' must be an object"); continue; }
                        Map<String, Object> sm = Json.obj(s);
                        text(sm, "text", w + "." + side, 2000, true, err);
                        image(sm, "image", w + "." + side, images, usedImages, false, err);
                    }
                }
                case "telemetry" -> {
                    String m = str(b, "metricId");
                    if (m == null || !METRIC_ID.matcher(m).matches()) err.add(w + ": metricId invalid");
                    text(b, "unit", w, 16, true, err);
                    text(b, "caption", w, 300, false, err);
                    List<Object> s = list(b.get("samples"), w + ".samples", err);
                    if (s.isEmpty() || s.size() > 600) err.add(w + ": 1..600 samples");
                    for (Object x : s) {
                        List<Object> pair = list(x, w + ".samples[]", err);
                        if (pair.size() != 2 || !(pair.get(0) instanceof Number) || !(pair.get(1) instanceof Number)) {
                            err.add(w + ": each sample is [seconds, value]");
                            break;
                        }
                    }
                }
                default -> { }
            }
            for (String k : b.keySet()) {
                if (!allowedKey(type, k)) err.add(w + ": unknown field '" + k + "' in a " + type + " block");
            }
        }
    }

    private static boolean allowedKey(String type, String k) {
        if (k.equals("type")) return true;
        return switch (type) {
            case "text" -> k.equals("markdown");
            case "image" -> Set.of("path", "caption", "alt").contains(k);
            case "metric" -> Set.of("metricId", "normal", "explanation").contains(k);
            case "steps" -> k.equals("steps");
            case "link" -> Set.of("article", "title").contains(k);
            case "action" -> Set.of("actionId", "label").contains(k);
            case "command" -> Set.of("syntax", "explanation").contains(k);
            case "table" -> Set.of("columns", "rows", "caption").contains(k);
            case "comparison" -> Set.of("title", "normal", "problem").contains(k);
            case "telemetry" -> Set.of("metricId", "unit", "caption", "samples").contains(k);
            default -> false;
        };
    }

    private static void image(Map<String, Object> m, String key, String w, Set<String> images, Set<String> used, boolean required, List<String> err) {
        String p = str(m, key);
        if (p == null) {
            if (required) err.add(w + ": " + key + " missing");
            return;
        }
        String bad = pathProblem(p);
        if (bad != null) { err.add(w + ": image path '" + p + "' " + bad); return; }
        if (!p.startsWith("images/")) { err.add(w + ": image path must be under images/"); return; }
        if (!images.contains(p)) { err.add(w + ": image '" + p + "' not found or invalid (broken link)"); return; }
        used.add(p);
    }

    private static void cell(Object c, String w, List<String> err) {
        if (!(c instanceof String) && !(c instanceof Number)) { err.add(w + ": table cells are text or numbers"); return; }
        String s = String.valueOf(c);
        if (s.length() > 300) err.add(w + ": table cell longer than 300");
        forbidden(s, w, err);
    }

    private static void text(Map<String, Object> m, String key, String where, int max, boolean required, List<String> err) {
        Object v = m.get(key);
        if (v == null) {
            if (required) err.add(where + ": " + key + " missing");
            return;
        }
        if (!(v instanceof String s)) { err.add(where + ": " + key + " must be text"); return; }
        if (required && s.isBlank()) err.add(where + ": " + key + " is empty");
        if (s.length() > max) err.add(where + ": " + key + " longer than " + max);
        forbidden(s, where + "." + key, err);
    }

    private static void forbidden(String s, String where, List<String> err) {
        java.util.regex.Matcher m = FORBIDDEN.matcher(s);
        if (m.find()) {
            err.add(where + ": contains '" + m.group().replace("\u0000", "\\0") + "' (no HTML, scripts, external URLs or markdown images in packs)");
        }
    }

    private static Map<String, String> localized(Object o, String where, int max, Policy policy, List<String> err) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!(o instanceof Map)) { err.add(where + ": must be an object {en_us, uk_ua}"); return out; }
        for (Map.Entry<String, Object> e : Json.obj(o).entrySet()) {
            if (!LOCALES.contains(e.getKey())) { err.add(where + ": unknown locale '" + e.getKey() + "'"); continue; }
            if (!(e.getValue() instanceof String s) || s.isBlank() || s.length() > max) { err.add(where + "." + e.getKey() + ": text of 1.." + max); continue; }
            forbidden(s, where, err);
            out.put(e.getKey(), s);
        }
        if (!out.containsKey("en_us")) err.add(where + ": en_us required");
        if (policy.requireAllLocales()) for (String l : LOCALES) if (!out.containsKey(l) && !l.equals("en_us")) err.add(where + ": " + l + " required");
        return out;
    }

    private static void validateCommands(String where, byte[] b, String ns, List<String> roots, Policy policy, List<String> err) {
        if (b.length > MAX_COMMANDS) { err.add(where + ": larger than " + MAX_COMMANDS + " bytes"); return; }
        Map<String, Object> root;
        try {
            root = Json.obj(Json.parse(utf8(b)));
        } catch (RuntimeException e) {
            err.add(where + ": " + e.getMessage());
            return;
        }
        Object schema = root.get("schema");
        if (!(schema instanceof Number n) || n.intValue() != 1) err.add(where + ": schema must be 1");
        String fns = root.get("namespace") == null ? ns : str(root, "namespace");
        if (!ns.equals(fns)) err.add(where + ": namespace must equal the pack namespace '" + ns + "'");
        Set<String> ids = new HashSet<>(), paths = new HashSet<>();
        int i = 0;
        for (Object o : list(root.get("commands"), where + ".commands", err)) {
            String w = where + ".commands[" + i++ + "]";
            if (!(o instanceof Map)) { err.add(w + ": must be an object"); continue; }
            Map<String, Object> c = Json.obj(o);
            String cid = str(c, "id");
            if (cid == null || !cid.startsWith(ns + ".") || cid.length() > 96) err.add(w + ": id must start with '" + ns + ".'");
            else if (!ids.add(cid)) err.add(w + ": duplicate id " + cid);
            String risk = str(c, "risk");
            if (risk != null && !RISKS.contains(risk)) err.add(w + ": risk must be one of " + RISKS);
            Set<String> argNames = new HashSet<>();
            List<Object> ps = list(c.get("paths"), w + ".paths", err);
            if (ps.isEmpty()) err.add(w + ": paths missing");
            for (Object po : ps) {
                String p = String.valueOf(po);
                String[] tok = p.split(" ");
                if (tok.length == 0 || tok.length > 32) { err.add(w + ": path '" + p + "' invalid"); continue; }
                if (!roots.contains(tok[0])) err.add(w + ": root '" + tok[0] + "' is not in manifest.commandRoots");
                for (String t : tok) {
                    if (ARG.matcher(t).matches()) argNames.add(t.substring(1, t.length() - 1));
                    else if (!LITERAL.matcher(t).matches()) err.add(w + ": path token '" + t + "' invalid");
                }
                if (!paths.add(p)) err.add(w + ": path '" + p + "' documented twice");
            }
            for (Object s : list(c.get("secretArguments"), w + ".secretArguments", err)) {
                if (!argNames.contains(String.valueOf(s))) err.add(w + ": secret argument '" + s + "' is not an argument of its paths");
            }
            String action = str(c, "actionId");
            if (action != null && !ACTION_ID.matcher(action).matches()) err.add(w + ": actionId invalid");
            Object text = c.get("text");
            if (!(text instanceof Map)) { err.add(w + ": text missing"); continue; }
            Map<String, Object> tm = Json.obj(text);
            if (tm.isEmpty()) err.add(w + ": at least one locale");
            for (Map.Entry<String, Object> t : tm.entrySet()) {
                if (!LOCALES.contains(t.getKey())) { err.add(w + ": unknown locale '" + t.getKey() + "'"); continue; }
                if (!(t.getValue() instanceof Map)) { err.add(w + "." + t.getKey() + ": must be an object"); continue; }
                Map<String, Object> tx = Json.obj(t.getValue());
                text(tx, "name", w + "." + t.getKey(), MAX_TITLE, true, err);
                text(tx, "short", w + "." + t.getKey(), MAX_SHORT, false, err);
                for (String k : new String[] {"long", "whenToUse", "result", "sideEffects", "performance", "recovery", "normal", "problem"}) {
                    text(tx, k, w + "." + t.getKey(), MAX_TEXT, false, err);
                }
                Object args = tx.get("arguments");
                if (args != null) {
                    if (!(args instanceof Map)) err.add(w + ".arguments: must be an object");
                    else for (Map.Entry<String, Object> a : Json.obj(args).entrySet()) {
                        if (!argNames.contains(a.getKey())) err.add(w + ".arguments." + a.getKey() + ": not an argument of its paths");
                        if (a.getValue() instanceof String s) forbidden(s, w, err); else err.add(w + ".arguments." + a.getKey() + ": must be text");
                    }
                }
                for (Object e : list(tx.get("errors"), w + ".errors", err)) if (e instanceof String s) forbidden(s, w, err);
                for (Object e : list(tx.get("synonyms"), w + ".synonyms", err)) if (e instanceof String s) forbidden(s, w, err);
                for (Object e : list(tx.get("examples"), w + ".examples", err)) {
                    if (!(e instanceof Map)) { err.add(w + ".examples: objects {command, explanation}"); continue; }
                    Map<String, Object> ex = Json.obj(e);
                    String cmd = str(ex, "command");
                    if (cmd == null || !cmd.startsWith("/")) err.add(w + ".examples: command must start with '/'");
                    else forbidden(cmd, w, err);
                    text(ex, "explanation", w, MAX_SHORT, false, err);
                }
            }
        }
    }

    // ================================================================================================ sets

    /**
     * Cross-pack checks for the packs a server serves together: duplicate pack ids, duplicate article ids or article
     * prefixes, broken links to other packs, and command paths documented by two packs.
     */
    public static List<String> validateSet(List<KnowledgePack> packs) {
        List<String> err = new ArrayList<>();
        Map<String, String> ids = new HashMap<>(), prefixes = new HashMap<>(), articleOwner = new HashMap<>();
        for (KnowledgePack p : packs) {
            if (ids.put(p.id(), p.source()) != null) err.add("pack id '" + p.id() + "' loaded twice");
            String other = prefixes.put(p.articlePrefix(), p.id());
            if (other != null && !other.equals(p.id())) err.add("article prefix '" + p.articlePrefix() + "' used by " + other + " and " + p.id());
            for (String a : p.articleIds()) articleOwner.put(a, p.id());
        }
        for (KnowledgePack p : packs) {
            for (String l : p.externalLinks()) if (!articleOwner.containsKey(l)) err.add(p.id() + ": broken link to article '" + l + "'");
        }
        Map<String, String> paths = new HashMap<>();
        for (KnowledgePack p : packs) {
            for (String f : p.commandFiles()) {
                try {
                    Map<String, Object> root = Json.obj(Json.parse(utf8(p.files.get(f))));
                    for (Object o : Json.arr(root.get("commands"))) {
                        for (String path : Json.strings(Json.obj(o), "paths")) {
                            String prev = paths.put(path, p.id());
                            if (prev != null && !prev.equals(p.id())) err.add("command path '" + path + "' documented by " + prev + " and " + p.id());
                        }
                    }
                } catch (RuntimeException e) {
                    err.add(p.id() + " " + f + ": " + e.getMessage());
                }
            }
        }
        return err;
    }

    // ================================================================================================ helpers

    private static void collectImages(Object o, Set<String> out) {
        if (o instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (("path".equals(e.getKey()) || "image".equals(e.getKey())) && e.getValue() instanceof String s && s.startsWith("images/")) out.add(s);
                else collectImages(e.getValue(), out);
            }
        } else if (o instanceof List<?> l) {
            for (Object x : l) collectImages(x, out);
        }
    }

    private static List<Object> list(Object o, String where, List<String> err) {
        if (o == null) return List.of();
        if (!(o instanceof List)) { err.add(where + ": must be an array"); return List.of(); }
        return Json.arr(o);
    }

    private static String str(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof String s ? s : null;
    }

    private static String utf8(byte[] b) {
        java.nio.charset.CharsetDecoder d = StandardCharsets.UTF_8.newDecoder();
        try {
            return d.decode(java.nio.ByteBuffer.wrap(b)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new IllegalArgumentException("not valid UTF-8");
        }
    }

    public static String sha256(byte[] b) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder sb = new StringBuilder(64);
            for (byte x : d) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
