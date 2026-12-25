package net.nestworld.inspector.gui;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IllegalFormatException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import javax.imageio.ImageIO;
import net.nestworld.inspector.gui.logic.Terrain;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.world.WorldObject;

/** The game around the panel, played by a test: a clock that stands still, words from the real language files. */
final class TestHost implements Host {
    final Map<String, String> words;
    final String locale;
    final Set<String> missing = new HashSet<>();
    final Map<String, String> prefs = new HashMap<>();
    final Map<String, byte[]> images = new HashMap<>();
    long now = 1_766_400_000_000L;
    String clipboard = "";
    List<String> said = List.of();
    int clicks;
    boolean closed;
    Terrain terrain;
    Here here = new Here("minecraft:overworld", 672.5, 64, -30.5, 40);
    WorldObject shown;
    /** By default a server that is not there. */
    private final Inspector network;

    TestHost(String locale) { this(locale, nobody()); }

    TestHost(String locale, Inspector network) {
        this.locale = locale;
        words = lang(locale);
        this.network = network;
    }

    private static Inspector nobody() {
        DemoProvider none = new DemoProvider();
        none.controls().disconnect();
        return Inspector.create(none, Runnable::run);
    }

    @SuppressWarnings("unchecked")
    static Map<String, String> lang(String locale) {
        try {
            Path p = Path.of("src/main/resources/assets/nestworld_inspector/lang", locale + ".json");
            if (!Files.exists(p)) p = Path.of("mod").resolve(p);
            Map<String, String> m = new HashMap<>();
            ((Map<String, Object>) TinyJson.parse(Files.readString(p, StandardCharsets.UTF_8))).forEach((k, v) -> m.put(k, (String) v));
            return m;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Override
    public String translate(String key, Object... args) {
        String s = words.get(key);
        if (s == null) { missing.add(key); return key; }
        try {
            return args.length == 0 ? s.replace("%%", "%") : String.format(s, args);
        } catch (IllegalFormatException e) {
            throw new AssertionError(key + " = " + s, e);
        }
    }

    @Override public boolean hasTranslation(String key) { return words.containsKey(key); }
    @Override public String locale() { return locale; }
    @Override public long now() { return now; }
    @Override public String key(String what) { return what.equals("open") ? "O" : "F7"; }
    @Override public Inspector network() { return network; }
    @Override public Executor client() { return Runnable::run; }
    @Override public Here here() { return here; }
    @Override public void click() { clicks++; }
    @Override public void copy(String text) { clipboard = text; }
    @Override public String paste() { return clipboard; }
    @Override public List<String> chat(long since) { return said; }

    @Override
    public String image(String id, byte[] png) {
        images.put(id, png);
        return id;
    }

    void give(ImageCanvas c) {
        images.forEach((k, v) -> {
            try { c.images.put(k, ImageIO.read(new ByteArrayInputStream(v))); } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        });
    }

    @Override public Terrain terrain() { return terrain; }
    @Override public void highlight(WorldObject o) { shown = highlighted(o) ? null : o; }
    @Override public boolean highlighted(WorldObject o) { return shown != null && shown.ref().equals(o.ref()); }
    @Override public boolean openNearby() { return false; }
    @Override public String pref(String key, String fallback) { return prefs.getOrDefault(key, fallback); }
    @Override public void keep(String key, String value) { prefs.put(key, value); }
    @Override public boolean zoom(int by) { return true; }
    /** What the game does when a screen closes: it tells the panel at once, in the middle of whatever is going on. */
    Runnable onClose = () -> {};
    @Override public void close() { closed = true; onClose.run(); }
}
