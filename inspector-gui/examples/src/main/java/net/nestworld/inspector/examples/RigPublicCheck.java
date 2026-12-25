package net.nestworld.inspector.examples;

import static net.nestworld.inspector.examples.RigV3Check.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.network.Frames;
import net.nestworld.inspector.sdk.network.Nbt;

/**
 * TEST TOOLING: what an ordinary player may learn (owner decision 2026-12-23) against a running Core. Bots A and B are
 * ordinary players and ask raw frames like a modified client; C is an administrator and uses the SDK. Needs nwowntest.
 * usage: RigPublicCheck &lt;portA&gt; &lt;portB&gt; &lt;portC&gt;          values, switches, hidden players, articles; leaves inspector.public.tps
 *                                                       off in the persistent scope
 *        RigPublicCheck mixin &lt;portA&gt; &lt;portB&gt; &lt;portC&gt;    next start with a mod that changes the player-list packet
 */
public final class RigPublicCheck {
    static final List<String> VALUES = List.of("tps", "mspt", "ping", "players");
    static final Set<String> ARTICLES = Set.of("core.player-quarantine", "core.player-sleep", "core.player-slow", "core.player-report");
    static int pass, fail;

    static void ok(String what, boolean ok, Object got) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + what + (ok ? "" : " — " + got));
    }

    static Map<String, Object> pub(Bot b) throws Exception { Thread.sleep(300); Frames.Frame f = q(b, "core.public", m()); return f.type().equals("v3.res") ? Nbt.compound(f.body(), "d") : m("!code", code(f)); }

    static String one(Bot b, String v) throws Exception { Thread.sleep(300); return code(q(b, "core.public", m("value", v))); }

    static String set(Inspector c, String scope, String key, String value) throws Exception {
        SettingsSnapshot s = c.settings().list("inspector").get(15, TimeUnit.SECONDS).value();
        var r = c.settings().apply(scope, s.revision(), List.of(new SettingChange(key, value, -1))).get(15, TimeUnit.SECONDS);
        Thread.sleep(1200);
        return r.availability() + " " + r.error() + " " + r.value();
    }

    public static void main(String[] args) throws Exception {
        boolean mixin = args[0].equals("mixin");
        int o = mixin ? 1 : 0;
        Bot a = new Bot("A", Integer.parseInt(args[o])), b = new Bot("B", Integer.parseInt(args[o + 1]));
        Thread.sleep(1500);
        a.rcon("deop " + a.name);
        a.rcon("deop " + b.name);
        a.rcon("op ins02C");
        Thread.sleep(1500);
        Inspector c = Inspector.create(BridgeConnection.connect("127.0.0.1", Integer.parseInt(args[o + 2])).provider(), Runnable::run);
        Thread.sleep(2500);
        hello(a);
        hello(b);
        if (mixin) mixin(a, c); else normal(a, b, c);
        System.out.println("RESULT " + pass + " passed, " + fail + " failed");
        System.exit(0);
    }

    static void normal(Bot a, Bot b, Inspector c) throws Exception {
        Map<String, Object> d = pub(a);
        for (int i = 0; i < 25 && !d.containsKey("ping"); i++) { Thread.sleep(2000); d = pub(a); }      // first keep-alive answers
        ok("player: the four values", d.keySet().equals(new TreeSet<>(VALUES)), d);
        ok("three visible players", Nbt.i(d, "players", -1) == 3, d);
        for (String v : VALUES) ok("asked alone: " + v, one(a, v).equals("v3.res"), one(a, v));
        ok("unknown value → invalid_argument", one(a, "uptimeS").equals("invalid_argument"), one(a, "uptimeS"));
        Map<String, Object> me = Nbt.compound(q(a, "core.metrics", m()).body(), "d");
        ok("player metrics: TPS and MSPT only", me.keySet().equals(Set.of("core.tick.tps", "core.tick.mspt")), me.keySet());
        ok("player metrics carry no source, method, baseline", !String.valueOf(me).matches("(?s).*(source|method|baseline|history|related)=.*"), me);
        for (String s : List.of("core.overview", "core.server", "core.players", "core.threads", "core.maindeps", "core.quarantine", "core.sleep", "core.telemetry"))
            ok("technical section " + s + " → permission", code(q(a, s, m())).equals("permission"), code(q(a, s, m())));

        // ---- hidden players
        a.rcon("gamemode spectator " + b.name);
        Thread.sleep(1200);
        ok("a spectator is not counted", Nbt.i(pub(a), "players", -1) == 2, pub(a));
        ok("a spectator sees everybody", Nbt.i(pub(b), "players", -1) == 3, pub(b));
        a.rcon("gamemode survival " + b.name);
        Thread.sleep(1200);
        ok("control: back in survival → counted again", Nbt.i(pub(a), "players", -1) == 3, pub(a));
        a.rcon("nwowntest invisible " + b.name + " true");
        Thread.sleep(1200);
        d = pub(a);
        ok("a player made invisible without a potion is not counted", Nbt.i(d, "players", -1) == 2, d);
        ok("nothing tells that somebody is hidden", d.keySet().equals(new TreeSet<>(VALUES)) && !String.valueOf(d).contains(b.name), d);
        a.rcon("nwowntest invisible " + b.name + " false");
        a.rcon("effect give " + b.name + " minecraft:invisibility 20");
        Thread.sleep(1500);
        ok("an invisibility potion does not hide from the count", Nbt.i(pub(a), "players", -1) == 3, pub(a));
        a.rcon("effect clear " + b.name);
        Result<List<MetricInfo>> am = c.server().getMetrics().get(15, TimeUnit.SECONDS);
        ok("administrator: the total is there", am.value().stream().anyMatch(x -> x.id().equals("core.players.online") && x.value().value() == 3), am);

        // ---- switches
        Frames.Frame sub = a.call("v3.sub", m("sec", "core.public", "a", m(), "per", 1000L));
        ok("stream open", sub.type().equals("v3.res"), code(sub));
        for (String v : VALUES) {
            String r = set(c, "session", "inspector.public." + v, "false");
            d = pub(a);
            ok(v + " off: not sent, named as off", !d.containsKey(v) && Nbt.strings(d, "off").equals(List.of(v)) && d.size() == 4, d + " / " + r);
            ok(v + " off: asked alone → permission", one(a, v).equals("permission"), one(a, v));
            for (String w : VALUES) if (!w.equals(v)) ok(v + " off: " + w + " still answered", one(a, w).equals("v3.res"), one(a, w));
            if (v.equals("tps") || v.equals("mspt")) {
                me = Nbt.compound(q(a, "core.metrics", m()).body(), "d");
                ok(v + " off: not in the metrics either", me.size() == 1 && !me.containsKey("core.tick." + v), me.keySet());
            }
            PublicStatus st = c.server().getPublicStatus().get(15, TimeUnit.SECONDS).value();
            ok(v + " off: staff keeps it", st.off().isEmpty() && st.tps().isKnown() && st.visiblePlayers().isKnown(), st);
            set(c, "session", "inspector.public." + v, "true");
            ok(v + " on again: answered", one(a, v).equals("v3.res"), one(a, v));
        }
        Frames.Frame bad = a.call("v3.settings.apply", m("scope", "session", "expectedRevision", -1L));
        ok("a player cannot change a switch", !bad.type().equals("v3.res"), bad.type() + " " + bad.body());

        articles(a, true);
        Result<List<ArticleSummary>> all = c.knowledge().search("", "uk_ua").get(20, TimeUnit.SECONDS);
        ok("administrator reads technical and player articles", all.value().stream().map(ArticleSummary::id).toList().containsAll(List.of("core.pins", "core.maindeps", "core.player-slow")), all);
        String r = set(c, "persistent", "inspector.public.tps", "false");
        ok("switch stored persistently", one(a, "tps").equals("permission"), r);
    }

    /** What the server itself gives a player: the index and the files, asked like a modified client. */
    static void articles(Bot a, boolean print) throws Exception {
        Map<String, Object> idx = Nbt.compound(q(a, "knowledge.index", m()).body(), "d");
        String pack = idx.keySet().stream().filter(k -> k.contains("nestworld:core")).findFirst().orElse("?");
        Map<String, Object> core = Nbt.compound(idx, pack);
        String listed = String.valueOf(core);
        Set<String> got = new TreeSet<>();
        java.util.regex.Matcher mm = java.util.regex.Pattern.compile("articles/([a-z.-]+)\\.json").matcher(listed);
        while (mm.find()) got.add(mm.group(1));
        ok("index for a player names only the player articles", got.equals(new TreeSet<>(ARTICLES)), got + " " + (print ? listed.substring(0, Math.min(600, listed.length())) : ""));
        ok("index for a player: no command documentation, no images", !listed.contains("commands/") && !listed.contains("images/"), listed);
        KnowledgeFiles k = new KnowledgeFiles();
        for (String id : ARTICLES) {
            Frames.Frame f = q(a, "knowledge.file", m("pack", "nestworld:core", "path", "articles/" + id + ".json", "sha256", k.sha("articles/" + id + ".json"), "offset", 0L, "max", 200000));
            String text = f.type().equals("v3.res") ? new String((byte[]) Nbt.compound(f.body(), "d").get("data"), java.nio.charset.StandardCharsets.UTF_8) : "";
            ok("player article " + id + ": both languages", text.contains("uk_ua") && text.contains("en_us"), code(f));
        }
        for (String p : List.of("articles/core.pins.json", "articles/core.regions.json", "articles/core.maindeps.json", "articles/core.tps-mspt.json",
                "articles/core.quarantine.json", "articles/core.command-risk.json", "commands/core-commands.json", "images/pins-flow.png")) {
            String sha = k.sha(p);           // the right hash: only the audience can refuse it
            Frames.Frame f = q(a, "knowledge.file", m("pack", "nestworld:core", "path", p, "sha256", sha, "offset", 0L, "max", 200000));
            ok("technical file " + p + " with its true hash → not_found", sha != null && code(f).equals("not_found"), sha + " " + code(f));
        }
    }

    /** Hashes of the bundled pack (the same content as the server's). */
    static final class KnowledgeFiles {
        final Map<String, String> m = new java.util.HashMap<>();

        KnowledgeFiles() {
            for (var e : net.nestworld.inspector.sdk.knowledge.KnowledgeStore.builtInCorePack().pack().entries()) m.put(e.path(), e.sha256());
        }

        String sha(String p) { return m.get(p); }
    }

    static void mixin(Bot a, Inspector c) throws Exception {
        ok("switch kept over the restart: tps refused", one(a, "tps").equals("permission"), one(a, "tps"));
        set(c, "persistent", "inspector.public.tps", "true");
        ok("tps on again", one(a, "tps").equals("v3.res"), one(a, "tps"));
        Map<String, Object> d = pub(a);
        ok("a mod changes the player-list packet: no number, a reason, no mod name", !d.containsKey("players")
                && Nbt.str(Nbt.compound(d, "unavailable"), "players").equals("cannot be determined on this server"), d);
        ok("asked alone → unavailable", one(a, "players").equals("unavailable"), one(a, "players"));
        ok("the other values stay", d.containsKey("tps") && d.containsKey("mspt"), d);
        String r = set(c, "persistent", "inspector.public.playersRule", "tracker");
        d = pub(a);
        ok("the owner vouches for the rule → number", Nbt.i(d, "players", -1) == 3, d + " " + r);
        r = set(c, "session", "inspector.public.playersRule", "sometimes");
        ok("a wrong rule value is refused", Nbt.i(pub(a), "players", -1) == 3 && !r.startsWith("AVAILABLE null"), r);
    }
}
