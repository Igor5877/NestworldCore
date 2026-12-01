package net.nestworld.addons;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * ADDON-RECOMMEND-001 (owner 2026-11-17): when a mod that has a NestWorld compat addon is loaded but the addon is
 * missing / incompatible, tell the ADMIN which addon version fits this Core, why, and where to get it.
 * <ul>
 *   <li>Never downloads or installs anything; never changes server behaviour (the Core's own fallbacks stay in charge).</li>
 *   <li>Admin-only: startup log + {@code /nestworld addons}; the op join hint is OFF unless the admin enables it.</li>
 *   <li>Online catalog: one disclosed read-only HTTPS GET of a public, Ed25519-signed file, async, 24 h cache;
 *       bad/unsigned/expired ⇒ the catalog bundled in the Core jar is used. Nothing about the server is sent.</li>
 *   <li>Server-only: compat addons are server-side; players never need them.</li>
 * </ul>
 */
public final class AddonRecommendations {
    private AddonRecommendations() {}

    /** Bumped only when the Core API used by addons changes (new primitive / changed contract) — not per build. */
    public static final int CORE_API_LEVEL = 2; // 2: NestworldApi session pins + config/nestworld base pins (CORE-PINS-*-001)

    private static final Logger LOG = LogManager.getLogger("NestWorld/Addons");
    private static final String PUBKEY_B64 = "MCowBQYDK2VwAyEA/Mz3CM5ld4iOKEr6N0CJoV2JlDOhCWJrguYViJgHcRY=";
    private static final String DEFAULT_URL =
            "https://raw.githubusercontent.com/Igor5877/NestworldCore/claude/nestworld-hybrid-arch-invq4h/catalog/addon-catalog.json";
    private static final Duration CACHE_TTL = Duration.ofHours(24);

    public enum State { OK, MISSING, INCOMPATIBLE, NEEDS_NEWER_CORE, UNKNOWN_BUILD, NO_FIT }

    public record Row(AddonCatalog.Addon addon, String modVersion, String installedAddonVersion, State state,
                      AddonCatalog.Version recommended, int neededCoreApi) {}

    private static volatile AddonCatalog catalog;
    private static volatile String catalogSource = "none";
    private static volatile List<Row> rows = List.of();
    private static final Set<java.util.UUID> hintedThisStart = java.util.concurrent.ConcurrentHashMap.newKeySet();

    // ------------------------------------------------------------------ config (core.toml keys, see schema)

    static boolean bool(String key, boolean def) {
        String v = System.getProperty("nestworld." + key);
        return v == null ? def : Boolean.parseBoolean(v.trim());
    }

    static String str(String key, String def) {
        String v = System.getProperty("nestworld." + key);
        return v == null || v.isBlank() ? def : v.trim();
    }

    static boolean ukrainian() {
        String l = str("addons.language", "auto").toLowerCase(Locale.ROOT);
        if (l.startsWith("uk")) return true;
        if (l.startsWith("en")) return false;
        return Locale.getDefault().getLanguage().equals("uk");
    }

    static Set<String> muted() {
        Set<String> s = new HashSet<>();
        for (String p : str("addons.muted", "").replace("[", "").replace("]", "").replace("\"", "").split(","))
            if (!p.isBlank()) s.add(p.trim());
        return s;
    }

    // ------------------------------------------------------------------ lifecycle

    /** ServerStarting: evaluate with the bundled/cached catalog now, refresh online in the background. */
    public static void onServerStarting(MinecraftServer server) {
        System.setProperty("nestworld.coreApiLevel", Integer.toString(CORE_API_LEVEL));
        hintedThisStart.clear();
        if (!bool("addons.recommend", true)) {
            LOG.info("NestWorld: рекомендації аддонів вимкнено (addons.recommend=false)");
            return;
        }
        loadLocal();
        evaluateAndLog();
        if (bool("addons.onlineCatalog", true)) refreshOnline(server, null);
    }

    private static void loadLocal() {
        Path cache = cacheFile();
        try {
            if (Files.exists(cache) && Files.exists(sigFile())) {
                AddonCatalog c = verifyAndParse(Files.readString(cache, StandardCharsets.UTF_8), Files.readString(sigFile()).trim());
                if (c != null) { catalog = c; catalogSource = "кеш онлайн-каталогу (" + c.issued + ")"; return; }
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("addon catalog cache unusable: {}", e.toString());
        }
        try (InputStream in = AddonRecommendations.class.getResourceAsStream("/nestworld/addon-catalog.json")) {
            if (in != null) {
                catalog = AddonCatalog.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                catalogSource = "вбудований у ядро";
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("NestWorld: вбудований каталог аддонів не прочитано: {}", e.toString());
        }
    }

    /** Async online refresh. {@code reply} (nullable) gets the result line for a command. */
    public static void refreshOnline(MinecraftServer server, CommandSourceStack reply) {
        String url = str("addons.catalogUrl", DEFAULT_URL);
        if (cacheFresh() && reply == null) return;
        LOG.info(ukrainian() ? "NestWorld: перевіряю онлайн-каталог аддонів ({}) — вимкнути: addons.onlineCatalog=false"
                : "NestWorld: checking the online addon catalog ({}) — disable with addons.onlineCatalog=false", URI.create(url).getHost());
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpRequest catReq = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
        HttpRequest sigReq = HttpRequest.newBuilder(URI.create(url + ".sig")).timeout(Duration.ofSeconds(5)).GET().build();
        CompletableFuture<HttpResponse<String>> cat = http.sendAsync(catReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        CompletableFuture<HttpResponse<String>> sig = http.sendAsync(sigReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        cat.thenCombine(sig, (c, s) -> {
            if (c.statusCode() != 200 || s.statusCode() != 200)
                throw new IllegalStateException("HTTP " + c.statusCode() + "/" + s.statusCode());
            AddonCatalog parsed = verifyAndParse(c.body(), s.body().trim());
            if (parsed == null) throw new IllegalStateException("signature/expiry check failed");
            try {
                Files.createDirectories(cacheFile().getParent());
                Files.writeString(cacheFile(), c.body(), StandardCharsets.UTF_8);
                Files.writeString(sigFile(), s.body().trim(), StandardCharsets.UTF_8);
            } catch (IOException ignored) { /* cache is optional */ }
            return parsed;
        }).whenComplete((parsed, err) -> server.execute(() -> {     // apply on the server thread
            String line;
            if (err != null) {
                Throwable cause = err.getCause() != null ? err.getCause() : err;
                line = (ukrainian() ? "Онлайн-каталог недоступний (" : "Online catalog unavailable (") + cause.getMessage()
                        + (ukrainian() ? "), використовую " : "), using ") + catalogSource;
                LOG.info("NestWorld: " + line);
            } else {
                catalog = parsed;
                catalogSource = (ukrainian() ? "онлайн-каталог " : "online catalog ") + parsed.issued;
                line = (ukrainian() ? "Каталог аддонів оновлено: " : "Addon catalog updated: ") + parsed.addons.size()
                        + (ukrainian() ? " аддонів" : " addons") + (parsed.droppedEntries > 0 ? " (" + parsed.droppedEntries + " entries dropped)" : "");
                evaluateAndLog();
            }
            if (reply != null) reply.sendSuccess(() -> Component.literal(line), false);
        }));
    }

    private static Path dir() { return FMLPaths.CONFIGDIR.get().resolve("nestworld"); }
    private static Path cacheFile() { return dir().resolve("addon-catalog.cache.json"); }
    private static Path sigFile() { return dir().resolve("addon-catalog.cache.json.sig"); }

    private static boolean cacheFresh() {
        try {
            return Files.exists(cacheFile()) && Files.getLastModifiedTime(cacheFile()).toInstant().isAfter(Instant.now().minus(CACHE_TTL));
        } catch (IOException e) { return false; }
    }

    /** Ed25519 over the exact catalog bytes; then schema + expiry. Returns null when anything is wrong. */
    static AddonCatalog verifyAndParse(String body, String sigB64) {
        try {
            PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(PUBKEY_B64)));
            Signature v = Signature.getInstance("Ed25519");
            v.initVerify(key);
            v.update(body.getBytes(StandardCharsets.UTF_8));
            if (!v.verify(Base64.getDecoder().decode(sigB64))) { LOG.warn("NestWorld: підпис каталогу аддонів невірний — ігнорую"); return null; }
            AddonCatalog c = AddonCatalog.parse(body);
            if (c.expires.isBefore(Instant.now())) { LOG.warn("NestWorld: каталог аддонів прострочений ({}) — ігнорую", c.expires); return null; }
            return c;
        } catch (Exception e) {
            LOG.warn("NestWorld: каталог аддонів не перевірено ({}) — ігнорую", e.toString());
            return null;
        }
    }

    // ------------------------------------------------------------------ evaluation

    static String modVersion(String modId) {
        return ModList.get().getModContainerById(modId).map(c -> c.getModInfo().getVersion().toString()).orElse(null);
    }

    static synchronized void evaluate() {
        AddonCatalog c = catalog;
        if (c == null) { rows = List.of(); return; }
        List<Row> out = new ArrayList<>();
        for (AddonCatalog.Addon a : c.addons) {
            String mod = modVersion(a.forModId());
            if (mod == null) continue;                                       // the target mod isn't installed: nothing to say
            String inst = modVersion(a.addonModId());
            AddonCatalog.Version best = null;
            int neededApi = 0;
            for (AddonCatalog.Version v : a.versions()) {                     // newest first
                if (!v.modOk(mod)) continue;
                if (v.coreOk(CORE_API_LEVEL)) { best = v; break; }
                if (neededApi == 0 || v.minCoreApi() < neededApi) neededApi = v.minCoreApi();
            }
            State st;
            if (inst != null) {
                Optional<AddonCatalog.Version> known = a.versions().stream().filter(v -> v.version().equals(inst)).findFirst();
                if (known.isEmpty()) st = State.UNKNOWN_BUILD;
                else if (known.get().coreOk(CORE_API_LEVEL) && known.get().modOk(mod)) st = State.OK;
                else st = State.INCOMPATIBLE;
            } else if (best != null) st = State.MISSING;
            else if (neededApi > 0) st = State.NEEDS_NEWER_CORE;
            else st = State.NO_FIT;
            out.add(new Row(a, mod, inst, st, best, neededApi));
        }
        rows = List.copyOf(out);
    }

    static void evaluateAndLog() {
        evaluate();
        Set<String> mute = muted();
        boolean uk = ukrainian();
        for (Row r : rows) {
            if (r.state() == State.OK || mute.contains(r.addon().addonModId())) continue;
            LOG.info("[NestWorld/Addons] " + plain(r, uk));
        }
        long open = rows.stream().filter(r -> r.state() != State.OK && !mute.contains(r.addon().addonModId())).count();
        if (open > 0) LOG.info(uk ? "[NestWorld/Addons] Деталі: /nestworld addons (джерело каталогу: {})"
                : "[NestWorld/Addons] Details: /nestworld addons (catalog source: {})", catalogSource);
    }

    static String plain(Row r, boolean uk) {
        AddonCatalog.Addon a = r.addon();
        String rec = r.recommended() == null ? "" : " " + r.recommended().version();
        return switch (r.state()) {
            case OK -> a.forModName() + " → " + a.name() + " " + r.installedAddonVersion() + (uk ? " ✓ встановлено" : " ✓ installed");
            case MISSING -> a.forModName() + " " + r.modVersion() + (uk ? " → рекомендовано " : " → recommended ") + a.name() + rec
                    + " (" + a.reason(uk) + ")" + links(a, r.recommended());
            case INCOMPATIBLE -> a.name() + " " + r.installedAddonVersion() + (uk ? " несумісний з цим ядром/модом" : " is incompatible with this Core/mod")
                    + (r.recommended() != null ? (uk ? "; сумісна версія:" : "; compatible version:") + rec : "") + links(a, r.recommended());
            case NEEDS_NEWER_CORE -> a.name() + (uk ? " потребує ядра з API ≥ " : " needs Core API ≥ ") + r.neededCoreApi()
                    + (uk ? ", у вас " : ", you have ") + CORE_API_LEVEL + (uk ? " — спершу оновіть ядро" : " — update the Core first");
            case UNKNOWN_BUILD -> a.name() + " " + r.installedAddonVersion() + (uk ? " — невідома збірка (немає в каталозі)" : " — unknown build (not in the catalog)");
            case NO_FIT -> a.name() + (uk ? ": немає версії для " : ": no version for ") + a.forModName() + " " + r.modVersion();
        };
    }

    static String links(AddonCatalog.Addon a, AddonCatalog.Version v) {
        StringBuilder sb = new StringBuilder();
        String page = v != null && v.page() != null ? v.page() : a.links().modrinth() != null ? a.links().modrinth() : a.links().curseforge();
        if (page != null) sb.append(" | ").append(page);
        if (a.links().github() != null) sb.append(" | code: ").append(a.links().github());
        return sb.toString();
    }

    // ------------------------------------------------------------------ chat output

    public static int list(CommandSourceStack src) {
        boolean uk = ukrainian();
        if (rows.isEmpty()) {
            src.sendSuccess(() -> Component.literal(uk ? "Аддони NestWorld: рекомендацій немає (каталог: " + catalogSource + ")"
                    : "NestWorld addons: nothing to recommend (catalog: " + catalogSource + ")"), false);
            return 1;
        }
        Set<String> mute = muted();
        src.sendSuccess(() -> Component.literal(uk ? "Аддони NestWorld (каталог: " + catalogSource + ", API ядра " + CORE_API_LEVEL + "):"
                : "NestWorld addons (catalog: " + catalogSource + ", Core API " + CORE_API_LEVEL + "):").withStyle(ChatFormatting.GOLD), false);
        for (Row r : rows) {
            MutableComponent line = Component.literal((r.state() == State.OK ? "✓ " : "• ") + plain(r, uk).replaceAll(" \\|.*$", ""))
                    .withStyle(r.state() == State.OK ? ChatFormatting.GREEN : mute.contains(r.addon().addonModId()) ? ChatFormatting.DARK_GRAY : ChatFormatting.YELLOW);
            AddonCatalog.Version v = r.recommended();
            String page = v != null && v.page() != null ? v.page() : r.addon().links().modrinth() != null ? r.addon().links().modrinth() : r.addon().links().curseforge();
            if (r.state() != State.OK) {
                if (page != null) line.append(link(" [" + (uk ? "сторінка" : "page") + "]", page));
                if (r.addon().links().github() != null) line.append(link(" [" + (uk ? "код" : "code") + "]", r.addon().links().github()));
            }
            src.sendSuccess(() -> line, false);
        }
        return 1;
    }

    private static MutableComponent link(String text, String url) {
        return Component.literal(text).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(url))));
    }

    /** Op join hint — only when the admin enabled it; at most once per player per server start. */
    public static void onPlayerLoggedIn(ServerPlayer p) {
        if (!bool("addons.recommend", true) || !bool("addons.notifyOpsOnJoin", false)) return;
        if (!p.hasPermissions(2) || !hintedThisStart.add(p.getUUID())) return;
        Set<String> mute = muted();
        long open = rows.stream().filter(r -> r.state() != State.OK && !mute.contains(r.addon().addonModId())).count();
        if (open == 0) return;
        boolean uk = ukrainian();
        p.sendSystemMessage(Component.literal((uk ? "[NestWorld] Рекомендованих аддонів: " : "[NestWorld] Recommended addons: ") + open
                + (uk ? " — /nestworld addons" : " — /nestworld addons")).withStyle(ChatFormatting.GRAY));
    }

    // ------------------------------------------------------------------ command actions that persist to core.toml

    public static int setNotify(CommandSourceStack src, boolean on) {
        persist("addons.notifyOpsOnJoin", Boolean.toString(on), src);
        return 1;
    }

    public static int mute(CommandSourceStack src, String addonId, boolean mute) {
        Set<String> s = new LinkedHashSet<>(muted());
        if (mute) s.add(addonId); else s.remove(addonId);
        persist("addons.muted", "\"" + String.join(",", s) + "\"", src);
        evaluate();
        return 1;
    }

    private static final Pattern KEY_LINE = Pattern.compile("^\\s*(#\\s*)?([A-Za-z0-9_.\\-]+)\\s*=.*$");

    /** Set one key in config/nestworld/core.toml (backup first) and apply it to the running server. */
    static synchronized void persist(String key, String rendered, CommandSourceStack src) {
        boolean uk = ukrainian();
        Path file = dir().resolve("core.toml");
        try {
            List<String> lines = Files.exists(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
            String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
            if (Files.exists(file)) Files.copy(file, file.resolveSibling("core.toml.bak-" + ts), StandardCopyOption.REPLACE_EXISTING);
            boolean done = false;
            for (int i = 0; i < lines.size(); i++) {
                var m = KEY_LINE.matcher(lines.get(i));
                if (m.matches() && m.group(2).equals(key)) { lines.set(i, key + " = " + rendered); done = true; break; }
            }
            if (!done) lines.add(key + " = " + rendered);
            Files.write(file, lines, StandardCharsets.UTF_8);
            String value = rendered.startsWith("\"") ? rendered.substring(1, rendered.length() - 1) : rendered;
            if (System.getProperty("nestworld.config.source." + key, "").equals("JVM")) {
                src.sendFailure(Component.literal(uk ? "Записано в core.toml, але -Dnestworld." + key + " у аргументах JVM має пріоритет"
                        : "Written to core.toml, but -Dnestworld." + key + " in the JVM args takes precedence"));
            } else {
                System.setProperty("nestworld." + key, value);
            }
            src.sendSuccess(() -> Component.literal((uk ? "core.toml: " : "core.toml: ") + key + " = " + rendered), true);
        } catch (IOException e) {
            src.sendFailure(Component.literal((uk ? "Не вдалося записати core.toml: " : "Could not write core.toml: ") + e.getMessage()));
        }
    }
}
