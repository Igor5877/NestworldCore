package net.nestworld.inspector.gui.ui;

import net.nestworld.inspector.gui.Host;

/** The panel's words. Keys are given without the common beginning. */
public final class Say {
    public static final String ROOT = "nestworld_inspector.gui.";
    private final Host host;

    public Say(Host host) { this.host = host; }

    public String t(String key, Object... args) { return host.translate(ROOT + key, args); }

    public boolean has(String key) { return host.hasTranslation(ROOT + key); }

    /** For ids a newer server may send: its own word when the panel has none. */
    public String or(String key, String fallback) { return has(key) ? t(key) : fallback == null ? "" : fallback; }

    /** A text that another mod brought with a full key of its own. */
    public String game(String fullKey, String fallback) { return fullKey != null && !fullKey.isEmpty() && host.hasTranslation(fullKey) ? host.translate(fullKey) : fallback; }

    /** A counted noun in the right grammatical form; the first argument of the text is the number itself. */
    public String n(String key, long n, Object... more) {
        Object[] args = new Object[more.length + 1];
        args[0] = Num.whole(n, uk());
        System.arraycopy(more, 0, args, 1, more.length);
        return t(key + "." + form(n, uk()), args);
    }

    public boolean uk() { return "uk_ua".equals(host.locale()); }

    public String locale() { return host.locale(); }

    public static String form(long n, boolean uk) {
        long a = Math.abs(n);
        if (!uk) return a == 1 ? "one" : "many";
        long d = a % 10, h = a % 100;
        if (d == 1 && h != 11) return "one";
        return d >= 2 && d <= 4 && (h < 12 || h > 14) ? "few" : "many";
    }
}
