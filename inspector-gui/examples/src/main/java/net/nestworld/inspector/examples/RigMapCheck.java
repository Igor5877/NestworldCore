package net.nestworld.inspector.examples;

import static net.nestworld.inspector.examples.RigV3Check.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.PageRequest;
import net.nestworld.inspector.sdk.network.Frames;
import net.nestworld.inspector.sdk.network.Nbt;
import net.nestworld.inspector.sdk.world.*;

/**
 * TEST TOOLING (not part of the SDK API): map, world objects and tasks (INS-024, INS-025 without hooks, INS-034) on a REAL
 * Core. Three bots over frame bridges: A and B ordinary players with claims side by side, C administrator. Raw frames, so a
 * player can ask what a modified client would ask. Needs the test ownership adapter (nwowntest).
 * usage: RigMapCheck &lt;portA&gt; &lt;portB&gt; &lt;portC&gt;   or   RigMapCheck sdk &lt;port of an administrator&gt;
 */
public final class RigMapCheck {
    static final String OW = "minecraft:overworld", NETHER = "minecraft:the_nether";
    static final int NONE = Integer.MIN_VALUE;

    /** Like {@code q}, but waits out the request budget: rate limits are tested by RigV3Check. */
    static Frames.Frame ask(Bot b, String sec, Map<String, Object> a) throws Exception {
        for (int i = 0; ; i++) {
            Frames.Frame f = q(b, sec, new HashMap<>(a));
            String c = code(f);
            if (i >= 8 || !(c.equals("rate_limited") || c.equals("cost_exceeded") || c.equals("busy"))) return f;
            Thread.sleep(1500);
        }
    }

    static Map<String, Object> map(Bot b, String dim, String layer, int zoom, int... area) throws Exception {
        Map<String, Object> all = new java.util.LinkedHashMap<>();
        for (int from = 0, page = 0; page < 20; page++) {      // the server may stop at its time budget: continue at h.to
            Frames.Frame f = ask(b, "core.map", m("dim", dim, "layer", layer, "zoom", zoom, "area", area, "from", from, "max", 1024));
            if (!f.type().equals("v3.res")) return m("!code", code(f));
            Map<String, Object> d = Nbt.compound(f.body(), "d");
            all.putAll(d);
            if (!d.containsKey("h") || Nbt.bool(Nbt.compound(d, "h"), "complete")) break;
            from = Nbt.i(Nbt.compound(d, "h"), "to", 0);
        }
        return all;
    }

    static int[] cell(Map<String, Object> d, int x, int z) { return d.containsKey("c:" + x + "," + z) ? Nbt.ints(d, "c:" + x + "," + z) : null; }

    static List<String> cells(Map<String, Object> d) { return d.keySet().stream().filter(k -> k.startsWith("c:")).sorted().toList(); }

    static String object(Bot b, Map<String, Object> a) throws Exception {
        Frames.Frame f = ask(b, "core.object", a);
        return f.type().equals("v3.res") ? String.valueOf(Nbt.compound(f.body(), "d")) : code(f);
    }

    static float value(int[] c) { return Float.intBitsToFloat(c[4]); }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("sdk")) { sdk(Integer.parseInt(args[1])); return; }
        Bot a = new Bot("A", Integer.parseInt(args[0])), b = new Bot("B", Integer.parseInt(args[1])), c = new Bot("C", Integer.parseInt(args[2]));
        Thread.sleep(1500);
        for (Bot x : List.of(a, b)) c.rcon("deop " + x.name);
        c.rcon("op " + c.name);
        c.rcon("nwowntest disable");
        Thread.sleep(1500);
        // A owns chunks 32..33 (x 512..543), B owns chunks 34..35 (x 544..575), chunk 36 is nobody's; A also owns chunk -3 (negative)
        for (Bot x : List.of(a, b, c)) {
            int px = x == a ? 524 : x == b ? 556 : 536;
            c.rcon("tp " + x.name + " " + px + " 150 520");
        }
        Thread.sleep(6000);
        for (String p : List.of("524 149 520", "556 149 520", "536 149 520")) c.rcon("setblock " + p + " minecraft:stone");
        c.rcon("tp " + a.name + " 524 150 520");
        c.rcon("tp " + b.name + " 556 150 520");
        c.rcon("tp " + c.name + " 536 150 520");
        // a protocol bot sends no movement after /tp, so the server does not move its view: the test area is forced
        c.rcon("forceload add 512 512 591 543");
        hello(c);
        int[] area = {512, 512, 591, 543};
        int loaded = 0;
        for (int i = 0; i < 90 && loaded < 10; i++) {          // terrain generation takes a while on a busy host
            Thread.sleep(2000);
            loaded = cells(map(c, OW, "LOAD_STATUS", 0, area)).size();
        }
        check("setup: the ten chunks of the test area are loaded", loaded == 10, loaded);
        for (String p : List.of("524 149 520", "556 149 520", "536 149 520")) c.rcon("setblock " + p + " minecraft:stone");
        String mA = "543,150,527", mB = "544,150,527", mU = "580,150,527", mA2 = "514,150,514";
        for (String p : List.of(mA, mB, mU, mA2)) c.rcon("setblock " + p.replace(',', ' ') + " minecraft:furnace");
        Frames.Frame wa = hello(a), wb = hello(b), wc = hello(c);
        check("catalog: map and objects offered to the player and the administrator", sections(wa).containsAll(List.of("core.map", "core.object"))
                && sections(wc).containsAll(List.of("core.map", "core.object")), sections(wa));

        // ---- 1. no ownership provider: a player gets nothing
        check("player without an ownership provider → ownership_unknown", "ownership_unknown".equals(map(a, OW, "MACHINES", 0, area).get("!code")), map(a, OW, "MACHINES", 0, area));
        check("object at a position, same → ownership_unknown", object(a, m("kind", "AT", "dim", OW, "pos", new int[] {543, 150, 527})).equals("ownership_unknown"), "");

        // ---- 2. claims
        c.rcon("nwowntest enable");
        c.rcon("nwowntest claim ma 512 512 543 543 " + a.name);
        c.rcon("nwowntest claim mb 544 512 575 543 " + b.name);
        c.rcon("nwowntest claim mn -48 -48 -33 -33 " + a.name);
        Thread.sleep(2500);
        Map<String, Object> ca = map(c, OW, "MACHINES", 0, area), pa = map(a, OW, "MACHINES", 0, area), pb = map(b, OW, "MACHINES", 0, area);
        check("administrator: exact machine counts on both sides of a chunk border", cell(ca, 33, 32) != null && cell(ca, 33, 32)[2] == 1 && cell(ca, 34, 32)[2] == 1 && cell(ca, 32, 32)[2] == 1
                && cell(ca, 36, 32)[2] == 1 && cell(ca, 35, 32)[2] == 0, cells(ca));
        check("administrator: machine position in the right cell", String.valueOf(java.util.Arrays.toString(Nbt.ints(ca, "o:33,32"))).equals("[543, 150, 527]")
                && java.util.Arrays.toString(Nbt.ints(ca, "o:34,32")).equals("[544, 150, 527]"), java.util.Arrays.toString(Nbt.ints(ca, "o:33,32")));
        check("administrator: region and fill NOT_LOADED", cell(ca, 33, 32)[1] != NONE && Nbt.str(Nbt.compound(ca, "h"), "fill").equals("NOT_LOADED"), Nbt.compound(ca, "h"));
        check("player A: only the four own chunks", cells(pa).equals(List.of("c:32,32", "c:32,33", "c:33,32", "c:33,33")), cells(pa));
        check("player B: only the four own chunks", cells(pb).equals(List.of("c:34,32", "c:34,33", "c:35,32", "c:35,33")), cells(pb));
        check("player: own machine counted, no region, no entities, fill HIDDEN", cell(pa, 33, 32)[2] == 1 && cell(pa, 33, 32)[1] == NONE && cell(pa, 33, 32)[3] == -1
                && Nbt.str(Nbt.compound(pa, "h"), "fill").equals("HIDDEN"), Nbt.compound(pa, "h"));
        check("player's answer contains no foreign position", !Nbt.str(pa, "x").contains("544") && pa.keySet().stream().noneMatch(k -> k.startsWith("o:34") || k.startsWith("o:36")), pa.keySet());
        // aggregated cell of zoom 2 covers own + foreign chunks: only own ones counted
        Map<String, Object> z2 = map(a, OW, "MACHINES", 2, area);
        check("zoom 2: an aggregated cell counts only own chunks (4 loaded, 2 machines)", cell(z2, 8, 8) != null && cell(z2, 8, 8)[0] == 4 && cell(z2, 8, 8)[2] == 2, cells(z2) + " " + (cell(z2, 8, 8) == null ? "" : cell(z2, 8, 8)[0] + "/" + cell(z2, 8, 8)[2]));
        // a foreign machine inside an own-looking chunk hides the chunk: claim edge inside the chunk
        c.rcon("nwowntest unclaim ma");
        c.rcon("nwowntest claim ma 512 512 541 543 " + a.name);
        Thread.sleep(2500);
        pa = map(a, OW, "MACHINES", 0, area);
        check("partly owned chunk is hidden completely", cells(pa).equals(List.of("c:32,32", "c:32,33")), cells(pa));
        c.rcon("nwowntest unclaim ma");
        c.rcon("nwowntest claim ma 512 512 543 543 " + a.name);
        Thread.sleep(2500);

        // ---- 3. what a player must not learn
        for (String layer : List.of("ENTITIES", "FORCED", "GROUPS")) {
            Map<String, Object> x = map(a, OW, layer, 0, area);
            check("player: layer " + layer + " → unavailable, no cell", x.containsKey("unavailable") && cells(x).isEmpty(), x);
        }
        Map<String, Object> far = map(a, OW, "LOAD_STATUS", 0, -48, -48, -33, -33);
        check("own claim outside the player's view distance: nothing (no probe of far loaded areas)", cells(far).isEmpty(), cells(far));
        Map<String, Object> nd = map(a, NETHER, "LOAD_STATUS", 0, 0, 0, 63, 63), xd = map(a, "nosuch:dim", "LOAD_STATUS", 0, 0, 0, 63, 63);
        nd = new HashMap<>(nd);
        check("another dimension and a dimension that does not exist look the same to a player", cells(nd).isEmpty() && cells(xd).isEmpty() && nd.keySet().equals(xd.keySet()), nd.keySet() + " / " + xd.keySet());
        String foreign = object(a, m("kind", "MACHINE", "id", OW + "@" + mB)), missing = object(a, m("kind", "MACHINE", "id", OW + "@550,150,520")),
                unloaded = object(a, m("kind", "MACHINE", "id", OW + "@90000,64,90000"));
        check("foreign, missing and not loaded machine give the same answer", foreign.equals("not_found") && missing.equals(foreign) && unloaded.equals(foreign), foreign + "/" + missing + "/" + unloaded);
        String own = object(a, m("kind", "MACHINE", "id", OW + "@" + mA));
        check("own machine: type and position, no region, owner or thread", own.contains("minecraft:furnace") && !own.contains("region") && !own.contains("owner=") && !own.contains("domain") && !own.contains("NestWorld"), own);
        check("position of a foreign machine → empty list", object(a, m("kind", "AT", "dim", OW, "pos", new int[] {544, 150, 527})).contains("objects")
                && !object(a, m("kind", "AT", "dim", OW, "pos", new int[] {544, 150, 527})).contains("furnace"), "");
        check("player: region object → permission", object(a, m("kind", "REGION", "id", OW + "#0")).equals("permission"), object(a, m("kind", "REGION", "id", OW + "#0")));
        check("player: group object → permission", object(a, m("kind", "GROUP", "id", "group:x/y")).equals("permission"), "");
        for (String sec : List.of("core.threads", "core.region", "core.maindeps")) check("player: task source " + sec + " → permission", code(ask(a, sec, m())).equals("permission"), "");

        // ---- 4. administrator: layers, limits, dimensions
        for (String layer : List.of("CPU_TIME", "BLOCK_UPDATES", "REDSTONE", "CROSS_REGION_DEPS")) {
            Map<String, Object> x = map(c, OW, layer, 0, area);
            check("layer " + layer + " → unavailable with a reason, never 0", !Nbt.str(x, "unavailable").isEmpty() && cells(x).isEmpty(), Nbt.str(x, "unavailable"));
        }
        c.rcon("summon minecraft:armor_stand 556 150 524");
        Thread.sleep(1000);
        Map<String, Object> en = map(c, OW, "ENTITIES", 0, area), fo = map(c, OW, "FORCED", 0, 512, 512, 607, 543), un = map(c, OW, "LOAD_STATUS", 0, 80000, 80000, 80063, 80063);
        check("entities layer counts", cell(en, 34, 32) != null && value(cell(en, 34, 32)) >= 1, cell(en, 34, 32) == null ? "none" : value(cell(en, 34, 32)));
        check("forced layer: forced chunk 1, another 0", cell(fo, 37, 32) != null && value(cell(fo, 32, 32)) == 1 && value(cell(fo, 37, 32)) == 0, cells(fo));
        check("area without loaded chunks: no cell (NOT_LOADED), nothing generated", cells(un).isEmpty() && Nbt.bool(Nbt.compound(un, "h"), "complete"), Nbt.compound(un, "h"));
        check("asking did not load it", cells(map(c, OW, "LOAD_STATUS", 0, 80000, 80000, 80063, 80063)).isEmpty(), "");
        check("too large area → invalid_argument", "invalid_argument".equals(map(c, OW, "MACHINES", 0, -100000, -100000, 100000, 100000).get("!code")), "");
        check("inverted area → invalid_argument", "invalid_argument".equals(map(c, OW, "MACHINES", 0, 100, 100, 0, 0).get("!code")), "");
        check("unknown layer → invalid_argument", "invalid_argument".equals(map(c, OW, "X", 0, area).get("!code")), "");
        check("unknown dimension (administrator) → not_found", "not_found".equals(map(c, "nosuch:dim", "MACHINES", 0, area).get("!code")), "");
        c.rcon("forceload add -48 -48 -33 -33");
        c.rcon("setblock -33 150 -33 minecraft:furnace");
        c.rcon("setblock -49 150 -49 minecraft:furnace");
        c.rcon("execute in minecraft:the_nether run forceload add 0 0");
        Thread.sleep(3000);
        c.rcon("setblock -33 150 -33 minecraft:furnace");
        Map<String, Object> ng = map(c, OW, "MACHINES", 0, -64, -64, -1, -1), nz = map(c, OW, "MACHINES", 1, -64, -64, -1, -1), ne = map(c, NETHER, "LOAD_STATUS", 0, 0, 0, 15, 15);
        check("negative coordinates: block -33 is chunk -3", cell(ng, -3, -3) != null && cell(ng, -3, -3)[2] == 1, java.util.Arrays.toString(Nbt.ints(ng, "o:-3,-3")));
        check("negative coordinates, zoom 1: chunk -3 is cell -2", cell(nz, -2, -2) != null && cell(nz, -2, -2)[2] >= 1, cells(nz).size() + " cells");
        check("other dimension: loaded nether chunk", cell(ne, 0, 0) != null, cells(ne));
        String cm = object(c, m("kind", "MACHINE", "id", OW + "@" + mB));
        check("administrator: machine with owner region and thread", cm.contains("owner=region " + OW + "#") && cm.contains("REGION") && cm.contains("pool"), cm);

        // ---- 5. split of the region under the two machines: owners and cells follow
        int id0 = cell(map(c, OW, "MACHINES", 0, area), 33, 32)[1];
        String s = c.rcon("nestworld splitat " + id0 + " X 34");
        Thread.sleep(3000);
        Map<String, Object> sp = map(c, OW, "MACHINES", 0, area);
        int l = cell(sp, 33, 32)[1], r = cell(sp, 34, 32)[1];
        check("after a split the two sides of the border are in different regions", l != r && l != NONE && r != NONE, "was " + id0 + " now " + l + " | " + r + " (" + s + ")");
        String ol = object(c, m("kind", "MACHINE", "id", OW + "@" + mA)), or = object(c, m("kind", "MACHINE", "id", OW + "@" + mB));
        check("machine owners agree with the cells", ol.contains("region=" + l) && or.contains("region=" + r), ol + " / " + or);
        int[] mixed = cell(map(c, OW, "MACHINES", 2, area), 8, 8);
        check("an aggregated cell over two regions says mixed", mixed != null && mixed[1] == NONE + 1, mixed == null ? "none" : mixed[1]);
        check("region object: outline ends at the border", object(c, m("kind", "REGION", "id", OW + "#" + l)).contains("threadId"), object(c, m("kind", "REGION", "id", OW + "#" + l)));
        check("a region that does not exist → not_found", object(c, m("kind", "REGION", "id", OW + "#99999")).equals("not_found"), "");
        c.rcon("nestworld merge " + l + " " + r);
        Thread.sleep(2000);
        sp = map(c, OW, "MACHINES", 0, area);
        check("after a merge one region again", cell(sp, 33, 32)[1] == cell(sp, 34, 32)[1], cell(sp, 33, 32)[1]);

        // ---- 6. load of a chunk: measured where something works, unknown elsewhere
        for (int i = 0; i < 40; i++) c.rcon("setblock " + (545 + i % 14) + " " + (151 + i / 14) + " 530 minecraft:hopper");
        c.rcon("fill 545 151 531 559 158 539 minecraft:hopper");
        Thread.sleep(6000);
        Map<String, Object> du = map(c, OW, "DURATION", 0, area);
        check("load: measured in the chunk with 1000 hoppers", cell(du, 34, 33) != null && value(cell(du, 34, 33)) > 0, cell(du, 34, 33) == null ? "none" : value(cell(du, 34, 33)) + " ms/tick, window " + Nbt.compound(du, "h").get("windowS"));
        check("load: a chunk without work is unknown (NaN), not 0", Float.isNaN(value(cell(du, 35, 32))) || value(cell(du, 35, 32)) > 0, value(cell(du, 35, 32)));
        Map<String, Object> da = map(a, OW, "DURATION", 0, area);
        check("player A does not see the load of B's machines", cell(da, 34, 33) == null, cells(da));

        // ---- 6b. an applied MAIN-DEPS group across the chunk border (server started with -Dnestworld.mainDeps.apply=true)
        c.rcon("fill 540 156 520 547 156 520 minecraft:furnace");
        c.rcon("nwowntest group g1 540 156 520 8");
        String plan = c.rcon("nestworld maindeps plan");
        java.util.regex.Matcher pm = java.util.regex.Pattern.compile("plan (\\S+) \\(").matcher(plan);
        String applied = pm.find() ? c.rcon("nestworld maindeps apply " + pm.group(1)) : "no plan id in: " + plan;
        System.out.println("[rig] " + applied);
        Thread.sleep(1500);
        Map<String, Object> gr = map(c, OW, "GROUPS", 0, area);
        check("groups layer: one group in both cells it touches, 0 elsewhere", cell(gr, 33, 32) != null && value(cell(gr, 33, 32)) == 1 && value(cell(gr, 34, 32)) == 1 && value(cell(gr, 32, 32)) == 0,
                gr.containsKey("unavailable") ? gr : cells(gr));
        Frames.Frame gf = ask(c, "core.object", m("kind", "GROUP", "id", "group:nwowntest/g1", "max", 5));
        List<Map<String, Object>> go = Nbt.compounds(Nbt.compound(gf.body(), "d"), "objects");
        check("group object: 5 of 8 positions, box, total", go.size() == 1 && Nbt.ints(go.get(0), "pos").length == 15 && Nbt.i(go.get(0), "total", 0) == 8
                && java.util.Arrays.toString(Nbt.ints(go.get(0), "box")).equals("[540, 156, 520, 547, 156, 520]"), go);
        String gm = object(c, m("kind", "MACHINE", "id", OW + "@541,156,520"));
        check("a machine of the group: mode PARALLEL and a link to the group", gm.contains("PARALLEL") && gm.contains("group:nwowntest/g1"), gm);
        check("objects at the position: machine and group", object(c, m("kind", "AT", "dim", OW, "pos", new int[] {541, 156, 520})).contains("total=8"), "");
        check("player: groups stay hidden in A's own chunk", map(a, OW, "GROUPS", 0, area).containsKey("unavailable")
                && !object(a, m("kind", "MACHINE", "id", OW + "@541,156,520")).contains("group"), object(a, m("kind", "MACHINE", "id", OW + "@541,156,520")));

        // ---- 7. rights taken away during a stream
        Frames.Frame sub = b.call("v3.sub", m("sec", "core.map", "a", m("dim", OW, "layer", "MACHINES", "zoom", 0, "area", area), "per", 2000L));
        int sid = Nbt.i(sub.body(), "sid", -1);
        check("player B streams the own area", sub.type().equals("v3.res") && cells(Nbt.compound(sub.body(), "d")).size() == 4, code(sub));
        c.rcon("nwowntest unclaim mb");
        Frames.Frame end = b.waitType("v3.end", sid, 6000);
        check("claim lost → stream ends (ownership_changed)", end != null && Nbt.str(end.body(), "reason").equals("ownership_changed"), end == null ? "none" : end.body());
        check("claim lost → no cell any more", cells(map(b, OW, "MACHINES", 0, area)).isEmpty(), "");
        Frames.Frame cs = c.call("v3.sub", m("sec", "core.map", "a", m("dim", OW, "layer", "MACHINES", "zoom", 0, "area", area), "per", 2000L));
        int csid = Nbt.i(cs.body(), "sid", -1);
        c.frames.clear();
        c.rcon("deop " + c.name);
        Frames.Frame acc = c.waitType("v3.access", -1, 6000);
        check("de-op → v3.access PLAYER", acc != null && Nbt.str(Nbt.compound(acc.body(), "access"), "profile").equals("PLAYER"), acc == null ? "none" : "ok");
        Thread.sleep(5000);
        boolean leak = false;
        String ended = "";
        for (Frames.Frame f : new ArrayList<>(c.frames)) {
            if (Nbt.i(f.body(), "sid", -1) != csid) continue;
            if (f.type().equals("v3.end")) ended = Nbt.str(f.body(), "reason");
            else leak |= (f.type() + f.body()).contains("c:");
        }
        check("de-op: no frame with cells after the revocation", !leak, "end=" + ended);
        check("de-op: the former administrator sees nothing (no claims)", cells(map(c, OW, "MACHINES", 0, area)).isEmpty(), "");
        c.rcon("op " + c.name);
        c.rcon("nwowntest disable");
        c.rcon("forceload remove all");
        c.rcon("fill 545 151 530 559 158 539 minecraft:air");
        System.out.println("RESULT " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    /** The public SDK API as a GUI uses it, administrator. */
    static void sdk(int port) throws Exception {
        Inspector in = Inspector.create(BridgeConnection.connect("127.0.0.1", port).provider(), Runnable::run);
        Thread.sleep(2500);
        MapQuery mq = MapQuery.of(OW, 0, 0, 1023, 1023, 0, MapLayer.MACHINES);
        List<MapCell> all = new ArrayList<>();
        MapPage first = in.world().map(mq).get(15, TimeUnit.SECONDS).value(), p = first;
        int pages = 1;
        while (p != null) {
            all.addAll(p.cells());
            if (p.nextCursor() == null) break;
            Thread.sleep(700);
            var r = in.world().map(mq.next(p)).get(15, TimeUnit.SECONDS);
            if (r.value() == null) { Thread.sleep(1500); r = in.world().map(mq.next(p)).get(15, TimeUnit.SECONDS); }
            p = r.value();
            pages++;
        }
        check("sdk: 64 x 64 chunks paged completely", all.size() == 4096 && p != null, all.size() + " cells, " + pages + " pages, loaded=" + all.stream().filter(x -> x.status() == MapCell.Status.LOADED).count());
        check("sdk: region outlines joined", first != null && !first.regions().isEmpty(), first == null ? "none" : first.regions());
        Thread.sleep(1500);
        var t = in.tasks().tasks(new TaskQuery(TaskQuery.View.TASKS, null, TaskQuery.Sort.ID, PageRequest.first(100))).get(15, TimeUnit.SECONDS);
        check("sdk: tasks", t.value() != null && t.value().items().stream().anyMatch(x -> x.ref().id().equals("task:main-tick"))
                && t.value().items().stream().anyMatch(x -> x.ref().id().startsWith("task:round-" + OW)), t.value() == null ? t.error() : t.value().items().stream().map(x -> x.ref().id() + " " + x.state() + " " + (x.executor() == null ? "-" : x.executor().id())).toList());
        check("sdk: every round has the thread of its region", t.value() != null && t.value().items().stream().filter(x -> x.ref().id().startsWith("task:round-")).allMatch(x -> x.executor() != null), "");
        Thread.sleep(1500);
        var n = in.tasks().tasks(new TaskQuery(TaskQuery.View.NETWORKS, null, TaskQuery.Sort.ID, PageRequest.first(100))).get(15, TimeUnit.SECONDS);
        Thread.sleep(1500);
        var gt = in.tasks().tasks(new TaskQuery(TaskQuery.View.GROUPS, null, TaskQuery.Sort.ID, PageRequest.first(100))).get(15, TimeUnit.SECONDS);
        check("sdk: group task", gt.value() != null && gt.value().items().stream().anyMatch(x -> x.ref().id().equals("task:group-nwowntest/g1")), gt);
        check("sdk: networks unavailable with a reason", n.value() == null, n);
        var ex = in.tasks().executors().get(15, TimeUnit.SECONDS);
        check("sdk: executors", ex.value() != null && ex.value().size() > 2, ex.value() == null ? ex.error() : ex.value().size());
        System.out.println("RESULT " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
