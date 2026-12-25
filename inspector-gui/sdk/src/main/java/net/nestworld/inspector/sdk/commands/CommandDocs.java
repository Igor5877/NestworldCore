package net.nestworld.inspector.sdk.commands;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.nestworld.inspector.sdk.internal.Json;
import net.nestworld.inspector.sdk.model.RiskClass;

/**
 * Index over command documentation from one or more metadata files (schema 1). Lookup by id and by path; search in
 * uk_ua and en_us including synonyms. Undocumented commands simply have no entry — callers show
 * {@link CommandForm#NO_DOCUMENTATION} and never invent a purpose or a risk.
 */
public final class CommandDocs {
    private final Map<String, CommandDoc> byId = new LinkedHashMap<>();
    private final Map<String, CommandDoc> byPath = new HashMap<>();

    public static CommandDocs empty() { return new CommandDocs(); }

    /**
     * The NestWorld Core command documentation bundled into this SDK build (copied from the Core at build time;
     * empty when the build had no copy). Server-side sync of newer docs is P1.
     */
    public static CommandDocs bundledCore() {
        CommandDocs d = new CommandDocs();
        try (java.io.InputStream in = CommandDocs.class.getResourceAsStream("/net/nestworld/inspector/sdk/bundled/core-commands.json")) {
            if (in != null) d.add(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException | RuntimeException e) {
            return new CommandDocs();
        }
        return d;
    }

    /** Parses one metadata file (schema 1) and adds it; later files may not redefine ids or paths. */
    public CommandDocs add(String json) {
        Map<String, Object> root = Json.obj(Json.parse(json));
        Object schema = root.get("schema");
        if (!(schema instanceof Number n) || n.intValue() != 1) throw new IllegalArgumentException("command docs schema must be 1");
        String ns = Json.str(root, "namespace");
        for (Object o : Json.arr(root.get("commands"))) {
            CommandDoc d = parse(Json.obj(o), ns == null ? "" : ns);
            if (byId.containsKey(d.id())) throw new IllegalArgumentException("duplicate command doc id " + d.id());
            for (String p : d.paths()) if (byPath.containsKey(p)) throw new IllegalArgumentException("path documented twice: " + p);
            byId.put(d.id(), d);
            for (String p : d.paths()) byPath.put(p, d);
        }
        return this;
    }

    /** Adds every entry of {@code other} whose id and paths are still free (first source wins). Since SDK 0.2.0. */
    public CommandDocs addLenient(CommandDocs other) {
        for (CommandDoc d : other.all()) put(d);
        return this;
    }

    /**
     * Adds a metadata file (schema 1) from a knowledge pack: entries whose namespace differs from {@code namespace},
     * or whose id or a path is already documented, are skipped (first source wins: bundled / Core docs are added
     * first). Since SDK 0.2.0.
     */
    public CommandDocs addLenient(String json, String namespace) {
        Map<String, Object> root = Json.obj(Json.parse(json));
        Object schema = root.get("schema");
        if (!(schema instanceof Number n) || n.intValue() != 1) throw new IllegalArgumentException("command docs schema must be 1");
        String ns = Json.str(root, "namespace");
        if (ns == null) ns = namespace;
        if (!ns.equals(namespace)) return this;
        for (Object o : Json.arr(root.get("commands"))) {
            try {
                put(parse(Json.obj(o), ns));
            } catch (RuntimeException e) {
                // one bad entry never hides the others
            }
        }
        return this;
    }

    private void put(CommandDoc d) {
        if (byId.containsKey(d.id())) return;
        for (String p : d.paths()) if (byPath.containsKey(p)) return;
        byId.put(d.id(), d);
        for (String p : d.paths()) byPath.put(p, d);
    }

    static CommandDoc parse(Map<String, Object> m, String ns) {
        String id = Json.str(m, "id");
        if (id == null || id.isBlank()) throw new IllegalArgumentException("command doc without id");
        RiskClass risk;
        try {
            risk = m.get("risk") == null ? RiskClass.UNKNOWN : RiskClass.valueOf(Json.str(m, "risk"));
        } catch (IllegalArgumentException e) {
            risk = RiskClass.UNKNOWN;
        }
        Map<String, CommandDoc.Text> texts = new LinkedHashMap<>();
        Object t = m.get("text");
        if (t != null) {
            for (Map.Entry<String, Object> e : Json.obj(t).entrySet()) texts.put(e.getKey(), text(Json.obj(e.getValue())));
        }
        return new CommandDoc(id, ns, nz(Json.str(m, "category")), Json.strings(m, "paths"), risk, nz(Json.str(m, "permission")),
                nz(Json.str(m, "since")), Json.strings(m, "relatedMetrics"), Json.strings(m, "articles"), Json.strings(m, "images"), texts,
                Boolean.TRUE.equals(m.get("testOnly")), nz(Json.str(m, "gate")), Json.strings(m, "secretArguments"), nz(Json.str(m, "actionId")));
    }

    private static String nz(String s) { return s == null ? "" : s; }

    static CommandDoc.Text text(Map<String, Object> m) {
        Map<String, String> args = new LinkedHashMap<>();
        if (m.get("arguments") != null) for (Map.Entry<String, Object> e : Json.obj(m.get("arguments")).entrySet()) args.put(e.getKey(), String.valueOf(e.getValue()));
        List<CommandDoc.Example> ex = new ArrayList<>();
        for (Object o : Json.arr(m.get("examples"))) {
            Map<String, Object> e = Json.obj(o);
            ex.add(new CommandDoc.Example(Json.str(e, "command"), Json.str(e, "explanation")));
        }
        return new CommandDoc.Text(Json.str(m, "name"), Json.str(m, "short"), Json.str(m, "long"), Json.str(m, "whenToUse"), args, ex,
                Json.str(m, "result"), Json.strings(m, "errors"), Json.str(m, "sideEffects"), Json.str(m, "performance"),
                Json.str(m, "recovery"), Json.str(m, "normal"), Json.str(m, "problem"), Json.strings(m, "synonyms"));
    }

    public CommandDoc byId(String id) { return byId.get(id); }

    /** Documentation covering exactly this canonical path, else null. */
    public CommandDoc forPath(String path) { return byPath.get(path); }

    /** Description of {@code argName} from any doc covering a path that starts with {@code pathWithArg}; null if none. */
    public String argumentDoc(String pathWithArg, String argName) {
        for (Map.Entry<String, CommandDoc> e : byPath.entrySet()) {
            if (e.getKey().equals(pathWithArg) || e.getKey().startsWith(pathWithArg + " ")) {
                CommandDoc.Text t = e.getValue().text("en_us");
                if (t != null && t.arguments().containsKey(argName)) return t.arguments().get(argName);
            }
        }
        return null;
    }

    public Collection<CommandDoc> all() { return byId.values(); }

    /** Case-insensitive search over id, paths, names, descriptions and synonyms in the locale (and en_us). */
    public List<CommandDoc> search(String query, String locale) {
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT).trim();
        List<CommandDoc> out = new ArrayList<>();
        for (CommandDoc d : byId.values()) {
            if (q.isEmpty() || matches(d, q, locale) || matches(d, q, "en_us")) out.add(d);
        }
        return out;
    }

    private static boolean matches(CommandDoc d, String q, String locale) {
        if (d.id().toLowerCase(Locale.ROOT).contains(q)) return true;
        for (String p : d.paths()) if (p.toLowerCase(Locale.ROOT).contains(q)) return true;
        CommandDoc.Text t = d.text().get(locale);
        if (t == null) return false;
        for (String s : new String[] {t.name(), t.shortDescription(), t.longDescription(), t.whenToUse()}) {
            if (s != null && s.toLowerCase(Locale.ROOT).contains(q)) return true;
        }
        for (String s : t.synonyms()) if (s.toLowerCase(Locale.ROOT).contains(q)) return true;
        return false;
    }
}
