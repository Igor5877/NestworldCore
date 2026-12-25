package net.nestworld.inspector.sdk.commands;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.nestworld.inspector.sdk.internal.Json;

/**
 * INS-021 local command library of ONE user on ONE client: favourites, history and templates. Local only (never sent
 * to a server); the GUI decides where it is stored ({@link Storage}).
 *
 * <p>Secrets are never recorded:
 * <ul>
 *   <li>everything after a password-like literal ({@link #SECRET_LITERALS}: login, register, password, …) is replaced
 *       by {@code <redacted>};</li>
 *   <li>arguments a command's documentation declares secret ({@code secretArguments}) are replaced by
 *       {@code <redacted>};</li>
 *   <li>for a command WITHOUT documentation the full input is NOT stored by default: only its root literal and the
 *       syntax skeleton ({@code tp <…>}); {@link #setStoreFullInputOfUnknownCommands} opts in.</li>
 * </ul>
 * Thread-safe (synchronized). Since SDK 0.2.0.
 */
public final class CommandLibrary {
    /** Literals after which the rest of the line is treated as secret (common login/auth plugins). */
    public static final Set<String> SECRET_LITERALS = Set.of("login", "l", "log", "register", "reg", "changepassword", "changepass",
            "changepw", "password", "passwd", "pass", "pw", "auth", "2fa", "totp", "unregister", "setpassword", "resetpassword",
            "recovery", "token", "secret", "apikey", "key");
    public static final String REDACTED = "<redacted>";
    public static final int MAX_HISTORY = 200, MAX_FAVOURITES = 200, MAX_TEMPLATES = 200, MAX_LINE = 512;

    /** Where the library is kept (e.g. a file in the client's config folder). */
    public interface Storage {
        String load();

        void save(String json);
    }

    /** One history entry: what was recorded (already redacted), when, and whether it was cut. */
    public record Entry(String line, long atMillis, boolean redacted) {}

    /** A named, reusable command with placeholders such as {@code <player>} the GUI fills in. */
    public record Template(String name, String line) {}

    private final Storage storage;
    private final List<Entry> history = new ArrayList<>();
    private final Map<String, Long> favourites = new LinkedHashMap<>();
    private final Map<String, Template> templates = new LinkedHashMap<>();
    private boolean storeFullUnknown;

    public CommandLibrary(Storage storage) {
        this.storage = storage;
        if (storage != null) load(storage.load());
    }

    public synchronized void setStoreFullInputOfUnknownCommands(boolean on) { storeFullUnknown = on; save(); }

    public synchronized boolean storesFullInputOfUnknownCommands() { return storeFullUnknown; }

    /**
     * What may be recorded for {@code line}: redacted per the rules above. {@code tree}/{@code docs} may be null
     * (then every command counts as undocumented).
     */
    public synchronized Entry redact(String line, CommandTree tree, CommandDocs docs, long now) {
        String s = (line.startsWith("/") ? line.substring(1) : line).strip();
        if (s.length() > MAX_LINE) s = s.substring(0, MAX_LINE);
        String[] w = s.split("\\s+");
        // 1. password-like literal anywhere: keep up to it, redact the rest
        for (int i = 0; i < w.length; i++) {
            if (SECRET_LITERALS.contains(w[i].toLowerCase(Locale.ROOT))) {
                StringBuilder b = new StringBuilder();
                for (int k = 0; k <= i; k++) b.append(k == 0 ? "" : " ").append(w[k]);
                if (i + 1 < w.length) b.append(' ').append(REDACTED);
                return new Entry(b.toString(), now, i + 1 < w.length);
            }
        }
        CommandCatalog.Parse p = tree == null ? null : CommandCatalog.parse(tree, s);
        CommandDoc d = p != null && p.complete() && docs != null ? docs.forPath(p.canonical()) : null;
        if (d == null) {
            if (storeFullUnknown) return new Entry(s, now, false);
            return new Entry(w[0] + (w.length > 1 ? " <…>" : ""), now, w.length > 1);
        }
        // 2. documented: secret arguments by name
        if (d.secretArguments().isEmpty()) return new Entry(s, now, false);
        String[] canon = p.canonical().split(" ");
        List<String> toks = p.tokens();
        StringBuilder b = new StringBuilder();
        boolean red = false;
        for (int i = 0; i < toks.size(); i++) {
            String c = i < canon.length ? canon[i] : "";
            boolean secret = c.startsWith("<") && d.secretArguments().contains(c.substring(1, c.length() - 1));
            b.append(i == 0 ? "" : " ").append(secret ? REDACTED : toks.get(i));
            red |= secret;
        }
        return new Entry(b.toString(), now, red);
    }

    /** Records a line in the history (redacted). */
    public synchronized Entry record(String line, CommandTree tree, CommandDocs docs, long now) {
        Entry e = redact(line, tree, docs, now);
        history.add(e);
        while (history.size() > MAX_HISTORY) history.remove(0);
        save();
        return e;
    }

    public synchronized List<Entry> history() { return List.copyOf(history); }

    public synchronized void clearHistory() { history.clear(); save(); }

    /** Favourites are syntax paths ({@code nestworld status <dimension>}) — never argument values. */
    public synchronized void favourite(String syntax, boolean on, long now) {
        if (on) {
            if (favourites.size() < MAX_FAVOURITES && syntax.length() <= MAX_LINE) favourites.putIfAbsent(syntax, now);
        } else {
            favourites.remove(syntax);
        }
        save();
    }

    public synchronized List<String> favourites() { return List.copyOf(favourites.keySet()); }

    /** Saves a template; secret parts are redacted the same way as history (a template never stores a password). */
    public synchronized Template template(String name, String line, CommandTree tree, CommandDocs docs) {
        Entry e = redact(line, tree, docs, 0);
        Template t = new Template(name.strip(), e.line());
        if (templates.size() < MAX_TEMPLATES || templates.containsKey(t.name())) templates.put(t.name(), t);
        save();
        return t;
    }

    public synchronized void removeTemplate(String name) { templates.remove(name); save(); }

    public synchronized List<Template> templates() { return List.copyOf(templates.values()); }

    // ------------------------------------------------------------------ persistence

    private void save() {
        if (storage == null) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("format", 1);
        m.put("storeFullInputOfUnknownCommands", storeFullUnknown);
        List<Object> h = new ArrayList<>();
        for (Entry e : history) h.add(List.of(e.line(), e.atMillis(), e.redacted()));
        m.put("history", h);
        m.put("favourites", new ArrayList<>(favourites.keySet()));
        List<Object> t = new ArrayList<>();
        for (Template x : templates.values()) t.add(List.of(x.name(), x.line()));
        m.put("templates", t);
        storage.save(Json.write(m, 0));
    }

    private void load(String json) {
        if (json == null || json.isBlank()) return;
        try {
            Map<String, Object> m = Json.obj(Json.parse(json));
            storeFullUnknown = Boolean.TRUE.equals(m.get("storeFullInputOfUnknownCommands"));
            for (Object o : Json.arr(m.get("history"))) {
                List<Object> l = Json.arr(o);
                history.add(new Entry(String.valueOf(l.get(0)), ((Number) l.get(1)).longValue(), Boolean.TRUE.equals(l.get(2))));
            }
            for (Object o : Json.arr(m.get("favourites"))) favourites.put(String.valueOf(o), 0L);
            for (Object o : Json.arr(m.get("templates"))) {
                List<Object> l = Json.arr(o);
                templates.put(String.valueOf(l.get(0)), new Template(String.valueOf(l.get(0)), String.valueOf(l.get(1))));
            }
        } catch (RuntimeException e) {
            history.clear();
            favourites.clear();
            templates.clear();
        }
    }
}
