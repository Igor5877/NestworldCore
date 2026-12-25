package net.nestworld.inspector.sdk.demo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.commands.CommandDocs;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.commands.CommandTreeBuilder;
import net.nestworld.inspector.sdk.model.ActionDescriptor;
import net.nestworld.inspector.sdk.model.Article;
import net.nestworld.inspector.sdk.model.ImageRef;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.model.RiskClass;
import net.nestworld.inspector.sdk.model.SettingInfo;
import net.nestworld.inspector.sdk.model.Source;

/** Static demo content: command tree, documentation, articles, settings and actions. */
final class DemoCatalog {
    private DemoCatalog() {}

    static final String RES = "/net/nestworld/inspector/sdk/demo/";
    static final ImageRef TPS_GRAPH = new ImageRef("demo.tps-drop/graph.png", "image/png", 1213, 320, 160,
            "c10e4925512d3f6c2ba4f82ce13477c56cbc4143514768f14226a5b50171ab2e");

    static byte[] resource(String name) {
        try (InputStream in = DemoCatalog.class.getResourceAsStream(RES + name)) {
            if (in == null) throw new IOException("missing demo resource " + name);
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static CommandDocs docs() {
        return CommandDocs.empty().add(new String(resource("demo-command-docs.json"), StandardCharsets.UTF_8))
                .add(new String(resource("demo_mod-commands.json"), StandardCharsets.UTF_8));
    }

    /**
     * Demo tree: branches, executable intermediate nodes, typed arguments, an alias (redirect), a fork (execute … run →
     * root, a cycle), and one argument of an unknown mod type ({@code demo_mod:fancy_value} → text input).
     */
    static CommandTree tree(long revision, boolean admin) {
        CommandTreeBuilder b = new CommandTreeBuilder();
        int r = b.root();
        if (admin) {
            int nw = b.literal(r, "nestworld", false);
            int st = b.literal(nw, "status", true);
            b.literal(st, "full", true);
            int dim = b.argument(st, "dimension", "minecraft:dimension", Map.of(), true, null);
            b.literal(dim, "full", true);
            int help = b.literal(nw, "help", true);
            b.argument(help, "path", "brigadier:string", Map.of("mode", "greedy"), true, "minecraft:ask_server");
            int region = b.literal(nw, "region", false);
            int split = b.literal(region, "split", false);
            b.argument(split, "id", "brigadier:integer", Map.of("min", "0"), true, null);
            int insp = b.literal(nw, "inspector", true);
            b.literal(insp, "selftest", true);
            int get = b.literal(insp, "get", false);
            b.argument(get, "what", "brigadier:string", Map.of("mode", "word"), true, "minecraft:ask_server");
            int gr = b.literal(r, "gamerule", false);
            int ki = b.literal(gr, "keepInventory", true);
            b.argument(ki, "value", "brigadier:bool", Map.of(), true, null);
            int time = b.literal(r, "time", false);
            int tset = b.literal(time, "set", false);
            b.argument(tset, "time", "minecraft:time", Map.of("min", "0"), true, null);
            int give = b.literal(r, "give", false);
            int gt = b.argument(give, "targets", "minecraft:entity", Map.of("single", "false", "playersOnly", "true"), false, null);
            int gi = b.argument(gt, "item", "minecraft:item_stack", Map.of(), true, null);
            b.argument(gi, "count", "brigadier:integer", Map.of("min", "1", "max", "6400"), true, null);
            int tpTo = b.literal(r, "teleport", false);
            b.argument(tpTo, "location", "minecraft:vec3", Map.of(), true, null);
            b.argument(tpTo, "destination", "minecraft:entity", Map.of("single", "true", "playersOnly", "false"), true, null);
            int tp = b.literal(r, "tp", false);
            b.redirect(tp, tpTo);
            int ex = b.literal(r, "execute", false);
            int run = b.literal(ex, "run", false);
            b.redirect(run, r);
            int as = b.literal(ex, "as", false);
            int asT = b.argument(as, "targets", "minecraft:entity", Map.of("single", "false", "playersOnly", "false"), false, null);
            b.redirect(asT, ex);
        }
        int dm = b.literal(r, "demo_mod", false);
        int conf = b.literal(dm, "configure", false);
        int set = b.argument(conf, "setting", "brigadier:string", Map.of("mode", "word"), false, "minecraft:ask_server");
        b.argument(set, "value", "demo_mod:fancy_value", Map.of(), true, null);
        int msg = b.literal(r, "msg", false);
        int mt = b.argument(msg, "targets", "minecraft:entity", Map.of("single", "false", "playersOnly", "true"), false, null);
        b.argument(mt, "message", "minecraft:message", Map.of(), true, null);
        b.limit("demo tree: invented; the real tree comes from the game's command sync");
        return b.build(revision, Source.DEMO);
    }

    // ------------------------------------------------------------------ knowledge

    static Article article(String id, String locale) {
        if (!"demo.tps-drop".equals(id)) return null;
        boolean uk = "uk_ua".equals(locale);
        List<Article.Block> blocks = new ArrayList<>();
        blocks.add(new Article.Text(uk ? "**Падіння TPS** означає, що тік не вкладається в 50 мс бюджету." : "**A TPS drop** means the tick does not fit the 50 ms budget."));
        blocks.add(new Article.Image(TPS_GRAPH, uk ? "TPS: норма 20, падіння до 12 і відновлення" : "TPS: normal 20, drop to 12 and recovery"));
        blocks.add(new Article.Metric("server.mspt", "≤ 50 ms", uk ? "час тіку; понад 50 мс TPS падає" : "tick time; above 50 ms TPS drops"));
        blocks.add(new Article.Steps(uk ? List.of("Відкрийте розподіл MAIN за модами", "Перевірте нові закріплення", "Порівняйте з історією за годину")
                : List.of("Open the MAIN cost by mod", "Check recently added pins", "Compare with the last hour of history")));
        blocks.add(new Article.Command("/nestworld status", uk ? "стан вимірів і регіонів" : "dimensions and regions"));
        blocks.add(new Article.ActionRef("core.pin.mod.session", uk ? "Закріпити мод на сесію" : "Pin a mod for this session"));
        blocks.add(new Article.Link("demo.region-overload", uk ? "Перевантажений регіон" : "Overloaded region"));
        return new Article(id, uk ? "uk_ua" : "en_us", uk ? "Падіння TPS (демо)" : "TPS drop (demo)", "performance", 1,
                "demo-1", blocks, uk ? List.of("лаг", "гальмує", "тпс") : List.of("lag", "slow", "tps"));
    }

    // ------------------------------------------------------------------ settings

    static Map<String, SettingInfo> settings() {
        Map<String, SettingInfo> m = new LinkedHashMap<>();
        m.put("autoPin", s("autoPin", "safety", "bool", null, null, List.of(), "true", "false", true, false, List.of()));
        m.put("autoPinThreshold", s("autoPinThreshold", "safety", "int", "1", "100000", List.of(), "20", "20", true, false, List.of()));
        m.put("freeRunningRegions", s("freeRunningRegions", "regions", "bool", null, null, List.of(), "true", "false", false, true, List.of()));
        m.put("autoFreeRunning", s("autoFreeRunning", "regions", "bool", null, null, List.of(), "true", "false", false, true, List.of("freeRunningRegions")));
        m.put("compatMek.foreignGuard", new SettingInfo("compatMek.foreignGuard", "nestworld_compat_mekanism", "mekanism", "nestworld.setting.compatMek.foreignGuard",
                "Mekanism foreign-thread guard", "restart-only (mixins at class load)", "enum", null, null, List.of("off", "global", "fine"), "fine", "off", null,
                "file", List.of("persistent"), false, true, false, Map.of("session", "restart_only"), 1, List.of()));
        return m;
    }

    static SettingInfo s(String key, String section, String type, String min, String max, List<String> en, String value, String def,
                         boolean live, boolean restartOnly, List<String> deps) {
        return new SettingInfo(key, "core", section, "nestworld.setting." + key, "demo setting " + key,
                live ? "live: safe to change at runtime" : "restart-only", type, min, max, en, value, def, null, "default",
                live ? List.of("session", "persistent") : List.of("persistent"), live, restartOnly, false,
                live ? Map.of() : Map.of("session", "restart_only"), 1, deps);
    }

    // ------------------------------------------------------------------ actions

    static List<ActionDescriptor> actions() {
        List<ActionDescriptor> a = new ArrayList<>();
        a.add(new ActionDescriptor("core.pin.mod.session", "pins", List.of(
                new ActionDescriptor.Parameter("namespace", "string", true, null, null, List.of("ae2", "mekanism", "pipez", "create"), "mod id"),
                new ActionDescriptor.Parameter("op", "enum", true, null, null, List.of("add", "remove"), null)),
                Permission.PIN_SESSION, RiskClass.MODIFY, true, null, "Runs the mod's machines on MAIN until restart (thread choice only)"));
        a.add(new ActionDescriptor("core.pin.position", "pins", List.of(
                new ActionDescriptor.Parameter("dimension", "dimension", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("x", "int", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("y", "int", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("z", "int", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("expectType", "string", true, null, null, List.of(), "block-entity type id the user saw"),
                new ActionDescriptor.Parameter("op", "enum", true, null, null, List.of("add", "remove"), null)),
                Permission.PIN_POSITION, RiskClass.MODIFY, true, null, "Runs one machine on MAIN until restart"));
        a.add(new ActionDescriptor("core.region.split", "regions", List.of(
                new ActionDescriptor.Parameter("dimension", "dimension", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("id", "int", true, "0", null, List.of(), null)),
                Permission.CHANGE_SETTINGS, RiskClass.DISRUPTIVE, true, null, "Splits a region in two (short pause of that region)"));
        a.add(new ActionDescriptor("core.quarantine.release", "faults", List.of(
                new ActionDescriptor.Parameter("type", "string", true, null, null, List.of(), "quarantined type id")),
                Permission.CHANGE_SETTINGS, RiskClass.DISRUPTIVE, true, null, "DEMO-only legacy id (P0); the server uses core.quarantine.resume"));
        // SDK 0.3.0: the server's quarantine and incident actions (same ids, permissions and risks as the Core registry)
        a.add(new ActionDescriptor("core.quarantine.validate", "quarantine", List.of(
                new ActionDescriptor.Parameter("id", "int", true, "1", null, List.of(), "quarantine entry id")),
                Permission.VIEW_SERVER, RiskClass.DIAGNOSTIC, true, null, "Re-checks that the quarantined machine is still there. Changes nothing."));
        a.add(new ActionDescriptor("core.quarantine.resume", "quarantine", List.of(
                new ActionDescriptor.Parameter("id", "int", true, "1", null, List.of(), "quarantine entry id")),
                Permission.MANAGE_QUARANTINE, RiskClass.MODIFY, true, null,
                "Lets the quarantined machine tick again after re-validation; skipped ticks are not replayed. Isolation level: one block-entity ticker."));
        a.add(new ActionDescriptor("core.incident.record", "incidents", List.of(
                new ActionDescriptor.Parameter("note", "string", false, null, null, List.of(), "free text stored in the record")),
                Permission.VIEW_ADMIN_LOGS, RiskClass.DIAGNOSTIC, true, null, "Writes one incident record off MAIN. No gameplay change."));
        a.add(new ActionDescriptor("core.diagnostics.explain", "diagnostics", List.of(), Permission.VIEW_SERVER, RiskClass.READ, true, null,
                "Explains the current state (read only)"));
        a.add(new ActionDescriptor("demo.history.wipe", "developer", List.of(), Permission.DEVELOPER_TOOLS, RiskClass.DESTRUCTIVE, true, null,
                "Deletes the demo history (demo only)"));
        return a;
    }
}
