package net.nestworld.inspector.sdk;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.network.Frames;
import net.nestworld.inspector.sdk.network.Nbt;
import net.nestworld.inspector.sdk.spi.Transport;

/**
 * Test fixture: a tiny in-memory imitation of the Core's Inspector server side (protocol v1/v2 subset, same message
 * shapes as InspectorServer/InspectorService). Answers on its own thread like a network would.
 */
final class FakeCoreServer implements Transport {
    private final ExecutorService net = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "fake-core"); t.setDaemon(true); return t; });
    private volatile Consumer<byte[]> receiver = b -> { };
    volatile int op = 4, serverMax = 2;
    volatile boolean answerHello = true, dropAll;
    volatile long settingsRevision = 1000;
    volatile boolean overviewOmitsTps;
    final List<String> received = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.Set<String> subs = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @Override
    public boolean send(byte[] frame) {
        net.execute(() -> {
            try {
                Frames.Frame f = Frames.decode(frame, 64 * 1024);
                received.add(f.type());
                if (!dropAll) handle(f);
            } catch (IOException e) {
                reply("error", map("rid", -1, "error", "malformed"));
            }
        });
        return true;
    }

    @Override
    public void setReceiver(Consumer<byte[]> r) { receiver = r; }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    void reply(String type, Map<String, Object> body) {
        try {
            receiver.accept(Frames.encode(type, 1, body, 1 << 20));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void handle(Frames.Frame f) {
        Map<String, Object> b = f.body();
        int rid = Nbt.i(b, "rid", -1);
        switch (f.type()) {
            case "hello" -> {
                if (!answerHello) return;
                int chosen = Math.min(serverMax, Nbt.i(b, "protocol", 1));
                if (chosen >= 3) { V3.hello(this, rid); return; }
                reply("welcome", welcome(rid, chosen, false));
            }
            case "v3.q", "v3.sub", "v3.unsub", "v3.resync", "v3.cancel", "v3.preview", "v3.run" -> V3.handle(this, f.type(), b, rid);
            case "sub" -> {
                if (op < 2) { reply("error", map("rid", rid, "error", "permission", "need", 2, "have", op)); return; }
                String t = Nbt.str(b, "topic");
                subs.add(t);
                push(t);
            }
            case "unsub" -> subs.remove(Nbt.str(b, "topic"));
            case "get" -> {
                if (op < 2) { reply("error", map("rid", rid, "error", "permission", "need", 2, "have", op)); return; }
                String q = Nbt.str(b, "q");
                switch (q) {
                    case "history" -> reply("data", map("rid", rid, "what", q, "d", map("tier", Nbt.i(b, "tier", 0), "step", 1, "end", 1_766_400_000L,
                            "n", 3, "s", map("tps", new int[] {Integer.MIN_VALUE, 2000, 1950}))));
                    case "mods" -> reply("data", map("rid", rid, "what", q, "d", map("mainActive", (byte) 1, "main", map("seconds", 10, "mainTickMs", 200f,
                            "types", Nbt.NbtList.ofCompounds(List.of(map("k", "ae2:drive", "ms", 50f, "share", 0.25f), map("k", "minecraft:hopper", "ms", 10f, "share", 0.05f))),
                            "mods", Nbt.NbtList.ofCompounds(List.of(map("k", "ae2", "ms", 60f, "share", 0.3f)))))));
                    case "lookAt" -> reply("data", map("rid", rid, "what", q, "d", map("dim", "minecraft:overworld", "hit", (byte) 1, "source", "server",
                            "pos", new int[] {1, 64, 2}, "block", "minecraft:furnace", "be", "minecraft:furnace", "owner", map("kind", "REGION", "region", 3, "thread", "Region-3"),
                            "chunk", map("cx", 0, "cz", 0, "region", 3, "kind", "REGION"), "reason", 0, "reasonName", "interior", "group", 1, "pins", map("position", (byte) 0))));
                    case "pins" -> reply("data", map("rid", rid, "what", q, "d", map("mods", Nbt.NbtList.ofCompounds(List.of(map("id", "ae2", "origin", "session",
                            "session", "inspector: x", "inspectorOwned", (byte) 1))), "positionPins", 0)));
                    default -> reply("error", map("rid", rid, "error", "unknown"));
                }
            }
            case "settings.list" -> {
                if (serverMax < 2) { reply("error", map("rid", rid, "error", "unknown")); return; }
                reply("data", map("rid", rid, "what", "settings.list", "d", map("revision", settingsRevision, "keys", Nbt.NbtList.ofCompounds(List.of(
                        map("key", "autoPinThreshold", "provider", "core", "section", "safety", "type", "int", "min", "1", "max", "100000", "value", "20",
                                "default", "20", "source", "default", "modes", Nbt.NbtList.ofStrings(List.of("session", "persistent")), "live", (byte) 1,
                                "restartOnly", (byte) 0, "readOnly", (byte) 0, "rev", settingsRevision))), "store", map("available", (byte) 1))));
            }
            case "settings.apply", "settings.validate" -> {
                if (v3 != null) v3.settingsHistory.add(map("t", 1L, "actor", "TestPlayer", "key", "autoPinThreshold", "old", "20", "new", "10",
                        "scope", Nbt.str(b, "scope"), "op", f.type().substring(9), "requestId", Nbt.str(b, "requestId")));
                if (op < 4) { reply("error", map("rid", rid, "error", "permission", "need", 4, "have", op)); return; }
                long exp = Nbt.l(b, "expectedRevision", -1);
                boolean conflict = exp != settingsRevision;
                List<Map<String, Object>> ch = Nbt.compounds(b, "changes");
                String key = ch.isEmpty() ? "" : Nbt.str(ch.get(0), "key");
                if (!conflict && f.type().equals("settings.apply")) settingsRevision++;
                reply("settingsResult", map("rid", rid, "requestId", Nbt.str(b, "requestId"), "op", f.type().substring(9), "scope", Nbt.str(b, "scope"),
                        "ok", (byte) (conflict ? 0 : 1), "error", conflict ? "conflict" : null, "revision", settingsRevision,
                        "results", Nbt.NbtList.ofCompounds(List.of(map("key", key, "ok", (byte) (conflict ? 0 : 1), "old", "20", "effective", conflict ? "20" : "10",
                                "rev", settingsRevision, "requiresRestart", (byte) 0)))));
            }
            case "pinSession" -> {
                if (op < 4) { reply("error", map("rid", rid, "error", "permission", "need", 4, "have", op)); return; }
                reply("result", map("rid", rid, "action", "pinSession." + Nbt.str(b, "op"), "target", Nbt.str(b, "ns"), "ok", (byte) 1, "reason", "ok",
                        "old", "none", "new", "session"));
            }
            default -> reply("error", map("rid", rid, "error", "unknown"));
        }
    }

    Map<String, Object> welcome(int rid, int protocol, boolean levelChanged) {
        Map<String, Object> w = map("rid", rid, "protocol", protocol, "serverMin", 1, "serverMax", serverMax, "op", op, "needView", 2, "needChange", 4,
                "canView", (byte) (op >= 2 ? 1 : 0), "canWrite", (byte) (op >= 4 ? 1 : 0));
        if (levelChanged) w.put("levelChanged", (byte) 1);
        if (op >= 2) {
            w.put("core", "47.4.665-test");
            w.put("topics", Nbt.NbtList.ofStrings(List.of("overview", "regions")));
            w.put("queries", Nbt.NbtList.ofStrings(List.of("history", "mods", "pins", "alerts")));
            List<String> writes = new ArrayList<>();
            if (op >= 4) writes.add("pinSession");
            if (op >= 4 && protocol >= 2) { writes.add("settings.apply"); writes.add("settings.reset"); writes.add("pinPos"); }
            w.put("writes", Nbt.NbtList.ofStrings(writes));
            if (protocol >= 2) w.put("capabilities", Nbt.NbtList.ofStrings(List.of("settings.list", "settings.get", "settings.validate", "settings.apply",
                    "settings.reset", "pinPos", "near.page", "lookAt")));
        }
        return w;
    }

    void push(String topic) {
        if ("overview".equals(topic)) {
            Map<String, Object> d = map("t", 1_766_400_000_000L, "tick", 100L, "mspt", 12.5f, "msptMax", 30f, "core", "47.4.665-test", "uptimeS", 60L,
                    "kpi", map("serialMs", 5f, "parallelMs", 7f), "heap", map("usedMb", 1000, "maxMb", 4096, "afterGcHeapOnly", (byte) 1),
                    "players", Nbt.NbtList.ofCompounds(List.of(map("name", "TestPlayer", "dim", "minecraft:overworld", "pos", new int[] {1, 2, 3}, "region", 3))),
                    "dims", Nbt.NbtList.ofCompounds(List.of(map("id", "minecraft:overworld", "ms", 9f, "players", 1, "chunks", 400, "managed", (byte) 1,
                            "regions", 4, "freeRunning", 0, "phases", map("entities", 3f)))),
                    "alerts", Nbt.NbtList.ofCompounds(List.of(map("id", "lowTps", "key", "lowTps", "args", Nbt.NbtList.ofStrings(List.of("12.0")),
                            "text", "TPS low", "since", 1L, "event", (byte) 0))), "longTicks10m", 0);
            if (!overviewOmitsTps) d.put("tps", 20f);
            reply("data", map("rid", -1, "what", "overview", "d", d));
        } else if ("regions".equals(topic)) {
            reply("data", map("rid", -1, "what", "regions", "d", map("dims", Nbt.NbtList.ofCompounds(List.of(map("id", "minecraft:overworld", "band", 2,
                    "regions", Nbt.NbtList.ofCompounds(List.of(map("id", 3, "b", new int[] {0, 0, 15, 15}, "ms", 4f, "fr", (byte) 0, "ents", 10),
                            map("id", 4, "b", new int[] {16, 0, 31, 15}, "ms", 30f, "fr", (byte) 1, "ents", 50)))))))));
        }
    }

    /** Server-side op change: unsolicited welcome (and the permission error pushes get after a de-op). */
    void changeOp(int newOp, int protocol) {
        net.execute(() -> {
            op = newOp;
            reply("welcome", welcome(-1, protocol, true));
            if (newOp < 2) { subs.clear(); reply("error", map("rid", -1, "error", "permission", "need", 2, "have", newOp)); }
        });
    }

    void pushAll() { net.execute(() -> { for (String t : subs) push(t); if (v3 != null) v3.pushAll(this); }); }

    // ---- protocol v3 imitation (same message shapes as the Core's InspectorV3)
    volatile V3 v3;
    /** Test-defined payloads (section → args → payload; {"!code": x} = v3.err x) and sections an older Core does not have. */
    final Map<String, java.util.function.Function<Map<String, Object>, Map<String, Object>>> custom = new java.util.concurrent.ConcurrentHashMap<>();
    final java.util.Set<String> absent = java.util.concurrent.ConcurrentHashMap.newKeySet();
    volatile boolean dropNextDelta;

    /** Server-side permission change in v3: v3.access, then v3.end revoked for streams that lost their permission. */
    void changeAccessV3(int newOp) {
        net.execute(() -> {
            op = newOp;
            if (v3 != null) v3.accessChanged(this);
        });
    }

    static final class V3 {
        final java.util.Map<Integer, Object[]> streams = new java.util.concurrent.ConcurrentHashMap<>();   // sid -> {sec, rev, state}
        final java.util.Map<String, String[]> tokens = new java.util.concurrent.ConcurrentHashMap<>();     // tok -> {action, params}
        final java.util.Set<String> usedTokens = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final java.util.Map<String, Map<String, Object>> runs = new java.util.concurrent.ConcurrentHashMap<>();
        final List<Map<String, Object>> settingsHistory = new java.util.concurrent.CopyOnWriteArrayList<>();
        int nextSid = 1;
        long tick = 100;
        final List<String> log = new java.util.concurrent.CopyOnWriteArrayList<>();

        static final List<String[]> SECTIONS = List.of(new String[] {"core.access", "VIEW_SELF", "0"}, new String[] {"core.public", "VIEW_PUBLIC_METRICS", "0"},
                new String[] {"core.metrics", "VIEW_PUBLIC_METRICS", "0"}, new String[] {"core.actions", "VIEW_SELF", "0"},
                new String[] {"core.overview", "VIEW_SERVER", "2"}, new String[] {"core.players", "VIEW_PLAYER_POSITIONS", "2"},
                new String[] {"core.regions", "VIEW_SERVER", "2"}, new String[] {"core.alerts", "VIEW_SERVER", "2"}, new String[] {"core.history", "VIEW_SERVER", "2"},
                new String[] {"core.pins", "VIEW_SERVER", "2"}, new String[] {"core.mods", "VIEW_ALL_MACHINES", "2"},
                new String[] {"core.settings", "VIEW_SETTINGS", "2"}, new String[] {"core.settings.history", "VIEW_SETTINGS", "2"},
                new String[] {"core.lookat", "VIEW_SELF", "0"}, new String[] {"core.audit", "VIEW_ADMIN_LOGS", "4"},
                // SDK 0.3.0: Core telemetry sections (payload shapes in FakeTelemetry, mirrored from the Core)
                new String[] {"core.server", "VIEW_SERVER", "2"}, new String[] {"core.region", "VIEW_SERVER", "2"},
                new String[] {"core.rounds", "VIEW_SERVER", "2"}, new String[] {"core.threads", "VIEW_EXECUTORS", "4"},
                new String[] {"core.maindeps", "VIEW_ALL_MACHINES", "2"}, new String[] {"core.machines", "VIEW_ALL_MACHINES", "2"},
                new String[] {"core.block", "VIEW_SELF", "0"}, new String[] {"core.sleep", "VIEW_SERVER", "2"},
                new String[] {"core.quarantine", "VIEW_SERVER", "2"}, new String[] {"core.telemetry", "VIEW_SERVER", "2"},
                new String[] {"core.diagnostics", "VIEW_SERVER", "2"}, new String[] {"core.incidents", "VIEW_SERVER", "2"},
                // SDK 0.4.0
                new String[] {"core.map", "VIEW_SELF", "0"}, new String[] {"core.object", "VIEW_SELF", "0"});

        @SuppressWarnings("unchecked")
        static Map<String, Object> args(Object[] stream) { return (Map<String, Object>) stream[3]; }

        static boolean allowed(FakeCoreServer srv, String sec) {
            for (String[] x : SECTIONS) if (x[0].equals(sec)) return srv.op >= Integer.parseInt(x[2]);
            return false;
        }

        static Map<String, Object> access(FakeCoreServer srv) {
            List<String> perms = new ArrayList<>(List.of("VIEW_SELF", "VIEW_PUBLIC_METRICS", "VIEW_OWN_MACHINES", "VIEW_TEAM_MACHINES"));
            if (srv.op >= 2) perms.addAll(List.of("VIEW_SERVER", "VIEW_PLAYER_POSITIONS", "VIEW_ALL_MACHINES", "VIEW_SETTINGS"));
            if (srv.op >= 4) perms.addAll(List.of("CHANGE_SETTINGS", "PIN_SESSION", "PIN_POSITION", "MANAGE_QUARANTINE", "VIEW_EXECUTORS", "VIEW_NETWORK_PROFILES", "VIEW_ADMIN_LOGS"));
            return map("player", "TestPlayer", "profile", srv.op >= 4 ? "ADMINISTRATOR" : srv.op >= 2 ? "MODERATOR" : "PLAYER", "op", srv.op,
                    "permissions", Nbt.NbtList.ofStrings(perms), "scopes", Nbt.NbtList.ofStrings(List.of("SELF")), "revision", (long) srv.op,
                    "derivation", "fake");
        }

        static Nbt.NbtList catalog(FakeCoreServer srv) {
            List<Map<String, Object>> l = new ArrayList<>();
            for (String[] x : SECTIONS) {
                if (srv.op < Integer.parseInt(x[2]) || srv.absent.contains(x[0])) continue;
                l.add(map("id", x[0], "v", 1, "perm", x[1], "sub", (byte) (x[0].equals("core.lookat") || x[0].equals("core.block") ? 0 : 1), "cost", 1, "minPeriodMs", 1000L,
                        "personal", (byte) (x[0].equals("core.access") || x[0].equals("core.actions") || x[0].equals("core.lookat") || x[0].equals("core.block") ? 1 : 0)));
            }
            return Nbt.NbtList.ofCompounds(l);
        }

        static void hello(FakeCoreServer srv, int rid) {
            srv.v3 = new V3();
            srv.reply("v3.welcome", map("rid", rid, "protocol", 3, "serverMin", 1, "serverMax", 3, "session", "s-test", "access", access(srv),
                    "core", "47.4.680-test", "sections", catalog(srv), "capabilities", Nbt.NbtList.ofStrings(List.of("v3.q", "v3.sub", "v3.preview", "v3.run",
                            "settings.validate", "settings.apply", "settings.reset")),
                    "limits", map("maxStreams", 8, "reqPerSecond", 10, "confirmTtlMs", 60000L), "settingsRevision", srv.settingsRevision));
        }

        Map<String, Object> data(FakeCoreServer srv, String sec, Map<String, Object> a) {
            if (srv.custom.containsKey(sec)) return srv.custom.get(sec).apply(a);
            return switch (sec) {
                case "core.public" -> map("t", tick, "tps", 20f, "mspt", 12.5f, "ping", 35, "players", 3);
                case "core.overview" -> map("t", tick, "tick", tick, "tps", 20f, "mspt", 12.5f, "msptMax", 30f, "core", "47.4.680-test", "uptimeS", 60L,
                        "kpi", map("serialMs", 5f, "parallelMs", 7f), "heap", map("usedMb", 1000, "maxMb", 4096, "afterGcHeapOnly", (byte) 1),
                        "dims", Nbt.NbtList.ofCompounds(List.of(map("id", "minecraft:overworld", "ms", 9f, "players", 1, "chunks", 400, "managed", (byte) 1,
                                "regions", 4, "freeRunning", 0))), "longTicks10m", 0);
                case "core.players" -> map("p:TestPlayer", map("name", "TestPlayer", "dim", "minecraft:overworld", "pos", new int[] {1, 2, 3}, "region", 3));
                case "core.regions" -> map("t", tick, "dim:minecraft:overworld", map("id", "minecraft:overworld", "band", 2,
                        "regions", Nbt.NbtList.ofCompounds(List.of(map("id", 3, "b", new int[] {0, 0, 15, 15}, "ms", 4f, "fr", (byte) 0, "ents", 10),
                                map("id", 4, "b", new int[] {16, 0, 31, 15}, "ms", 30f, "fr", (byte) 1, "ents", 50)))));
                case "core.alerts" -> map("a:lowTps", map("id", "lowTps", "key", "lowTps", "args", Nbt.NbtList.ofStrings(List.of("12.0")), "text", "TPS low",
                        "since", 1L, "event", (byte) 0));
                case "core.metrics" -> map("core.tick.mspt", map("id", "core.tick.mspt", "name", "Milliseconds per tick", "unit", "ms", "source", "vanilla",
                        "method", "mean", "accuracy", "±0.1 ms", "window", 5, "measuredAt", 1L, "value", 12.5, "norm", "≤ 50 ms",
                        "thresholds", map("direction", "high", "warn", 40.0, "crit", 50.0, "sustainS", 10), "related", Nbt.NbtList.ofStrings(List.of()),
                        "articles", Nbt.NbtList.ofStrings(List.of()), "state", "NORMAL", "spike", (byte) 0, "raw", "NORMAL"),
                        "core.cpu.process", map("id", "core.cpu.process", "name", "Process CPU load", "unit", "percent", "source", "mx", "method", "load",
                                "accuracy", "", "window", 1, "measuredAt", 1L, "related", Nbt.NbtList.ofStrings(List.of()),
                                "articles", Nbt.NbtList.ofStrings(List.of()), "state", "UNKNOWN", "spike", (byte) 0, "raw", "UNKNOWN"));
                case "core.history" -> map("tier", Nbt.i(a, "tier", 0), "step", 1, "end", 1_766_400_000L, "n", 3,
                        "s", map("tps", new int[] {Integer.MIN_VALUE, 2000, 1950}));
                case "core.pins" -> map("mods", Nbt.NbtList.ofCompounds(List.of(map("id", "ae2", "origin", "session"))), "positionPins", 0);
                case "core.mods" -> map("mainActive", (byte) 1, "main", map("seconds", 10, "mainTickMs", 200f,
                        "types", Nbt.NbtList.ofCompounds(List.of(map("k", "ae2:drive", "ms", 50f, "share", 0.25f))),
                        "mods", Nbt.NbtList.ofCompounds(List.of(map("k", "ae2", "ms", 60f, "share", 0.3f)))));
                case "core.settings" -> map("revision", srv.settingsRevision, "store", map("available", (byte) 1), "k:autoPinThreshold", map("key", "autoPinThreshold",
                        "provider", "core", "section", "safety", "type", "int", "min", "1", "max", "100000", "value", "20", "default", "20", "source", "default",
                        "modes", Nbt.NbtList.ofStrings(srv.op >= 4 ? List.of("session", "persistent") : List.of()), "live", (byte) 1, "restartOnly", (byte) 0,
                        "readOnly", (byte) 0, "rev", srv.settingsRevision, "impact", "How many errors are tolerated before auto-pin acts.",
                        "risks", Nbt.NbtList.ofStrings(List.of("too low")), "perm", "CHANGE_SETTINGS"));
                case "core.settings.history" -> map("entries", Nbt.NbtList.ofCompounds(new ArrayList<>(settingsHistory)), "total", settingsHistory.size());
                case "core.actions" -> map("core.pin.mod.session", map("id", "core.pin.mod.session", "cat", "pins", "params", Nbt.NbtList.ofCompounds(List.of(
                        map("name", "namespace", "type", "namespace", "req", (byte) 1, "values", Nbt.NbtList.ofStrings(List.of()), "hint", ""),
                        map("name", "op", "type", "enum", "req", (byte) 1, "values", Nbt.NbtList.ofStrings(List.of("add", "remove")), "hint", ""))),
                        "perm", "PIN_SESSION", "risk", "MODIFY", "impact", "pins a mod", "available", (byte) (srv.op >= 4 ? 1 : 0)));
                case "core.lookat" -> map("dim", "minecraft:overworld", "hit", (byte) 1, "pos", new int[] {1, 64, 2}, "block", "minecraft:furnace", "be", "minecraft:furnace");
                case "core.access" -> access(srv);
                default -> FakeTelemetry.data(sec, a, srv.op);
            };
        }

        static void handle(FakeCoreServer srv, String type, Map<String, Object> b, int rid) {
            V3 v = srv.v3;
            if (v == null) { srv.reply("v3.err", map("rid", rid, "code", "no_hello", "msg", "", "retry", (byte) 0, "d", map())); return; }
            v.log.add(type);
            switch (type) {
                case "v3.q", "v3.sub" -> {
                    String sec = Nbt.str(b, "sec");
                    Map<String, Object> d = v.data(srv, sec, Nbt.compound(b, "a"));
                    if (d == null) { srv.reply("v3.err", map("rid", rid, "code", "unknown_section", "msg", "", "retry", (byte) 0, "d", map())); return; }
                    if (!allowed(srv, sec)) { srv.reply("v3.err", map("rid", rid, "code", "permission", "msg", "", "retry", (byte) 0, "d", map("need", sec))); return; }
                    if (d.containsKey("!code")) { srv.reply("v3.err", map("rid", rid, "code", d.get("!code"), "msg", "", "retry", (byte) 1, "d", map())); return; }
                    if (type.equals("v3.q")) { srv.reply("v3.res", map("rid", rid, "sec", sec, "v", 1, "d", d)); return; }
                    int sid = v.nextSid++;
                    v.streams.put(sid, new Object[] {sec, 1L, d, Nbt.compound(b, "a")});
                    srv.reply("v3.res", map("rid", rid, "sec", sec, "v", 1, "sid", sid, "rev", 1L, "snap", (byte) 1, "d", d));
                }
                case "v3.unsub" -> {
                    int sid = Nbt.i(b, "sid", 0);
                    if (v.streams.remove(sid) != null) srv.reply("v3.end", map("sid", sid, "reason", "unsubscribed", "invalidate", (byte) 0));
                }
                case "v3.resync" -> {
                    int sid = Nbt.i(b, "sid", 0);
                    Object[] st = v.streams.get(sid);
                    if (st == null) return;
                    long rev = (Long) st[1] + 1;
                    st[1] = rev;
                    @SuppressWarnings("unchecked") Map<String, Object> d = v.data(srv, (String) st[0], args(st));
                    st[2] = d;
                    srv.reply("v3.snap", map("sid", sid, "rev", rev, "d", d));
                }
                case "v3.preview" -> {
                    String id = Nbt.str(b, "id");
                    boolean ok = srv.op >= 4;
                    String tok = "ct-" + java.util.UUID.randomUUID();
                    if (ok) v.tokens.put(tok, new String[] {id, new java.util.TreeMap<>(Nbt.compound(b, "p")).toString()});
                    srv.reply("v3.preview", map("rid", rid, "id", id, "risk", "MODIFY", "allowed", (byte) (ok ? 1 : 0), "refusal", ok ? null : "permission",
                            "effects", Nbt.NbtList.ofStrings(List.of("pins")), "tok", ok ? tok : null, "exp", 60_000L));
                }
                case "v3.run" -> {
                    String req = Nbt.str(b, "req");
                    Map<String, Object> prev = v.runs.get(req);
                    if (prev != null) { Map<String, Object> again = new LinkedHashMap<>(prev); again.put("rid", rid); again.put("dup", (byte) 1); srv.reply("v3.result", again); return; }
                    if (srv.op < 4) { srv.reply("v3.err", map("rid", rid, "code", "permission", "msg", "", "retry", (byte) 0, "d", map())); return; }
                    String tok = Nbt.str(b, "tok");
                    if (tok.isEmpty()) { srv.reply("v3.err", map("rid", rid, "code", "confirmation_required", "msg", "", "retry", (byte) 0, "d", map("reason", "missing"))); return; }
                    String[] t = v.tokens.remove(tok);
                    String why = t == null ? (v.usedTokens.contains(tok) ? "used" : "unknown")
                            : !t[0].equals(Nbt.str(b, "id")) || !t[1].equals(new java.util.TreeMap<>(Nbt.compound(b, "p")).toString()) ? "mismatch" : null;
                    v.usedTokens.add(tok);
                    if (why != null) { srv.reply("v3.err", map("rid", rid, "code", "confirmation_invalid", "msg", "", "retry", (byte) 0, "d", map("reason", why))); return; }
                    Map<String, Object> res = map("rid", rid, "id", Nbt.str(b, "id"), "req", req, "ok", (byte) 1, "reason", "ok", "old", "none", "new", "session");
                    v.runs.put(req, res);
                    srv.reply("v3.result", res);
                }
                default -> { }
            }
        }

        /** One collector second: changed state → delta (or skip one rev when dropNextDelta: the client must resync). */
        void pushAll(FakeCoreServer srv) {
            tick++;
            for (Map.Entry<Integer, Object[]> e : streams.entrySet()) {
                Object[] st = e.getValue();
                @SuppressWarnings("unchecked") Map<String, Object> old = (Map<String, Object>) st[2];
                Map<String, Object> now = data(srv, (String) st[0], args(st));
                Map<String, Object> put = new LinkedHashMap<>();
                for (Map.Entry<String, Object> x : now.entrySet()) if (!java.util.Objects.deepEquals(x.getValue(), old.get(x.getKey()))) put.put(x.getKey(), x.getValue());
                List<String> del = new ArrayList<>();
                for (String k : old.keySet()) if (!now.containsKey(k)) del.add(k);
                if (put.isEmpty() && del.isEmpty()) continue;
                long base = (Long) st[1], rev = base + 1;
                st[1] = rev;
                st[2] = now;
                if (srv.dropNextDelta) { srv.dropNextDelta = false; continue; }   // lost on the way
                srv.reply("v3.delta", map("sid", e.getKey(), "base", base, "rev", rev, "put", put, "del", Nbt.NbtList.ofStrings(del)));
            }
        }

        void accessChanged(FakeCoreServer srv) {
            srv.reply("v3.access", map("access", access(srv), "invalidate", Nbt.NbtList.ofStrings(List.of("*")), "sections", catalog(srv)));
            tokens.clear();
            for (Map.Entry<Integer, Object[]> e : List.copyOf(streams.entrySet())) {
                if (!allowed(srv, (String) e.getValue()[0])) {
                    streams.remove(e.getKey());
                    srv.reply("v3.end", map("sid", e.getKey(), "reason", "revoked", "invalidate", (byte) 1));
                }
            }
        }
    }

    void close() { net.shutdownNow(); }
}
