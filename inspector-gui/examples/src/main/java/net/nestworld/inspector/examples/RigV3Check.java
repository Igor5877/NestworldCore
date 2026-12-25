package net.nestworld.inspector.examples;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.nestworld.inspector.sdk.network.Frames;
import net.nestworld.inspector.sdk.network.Nbt;

/**
 * TEST TOOLING (not part of the SDK API): attacks and checks protocol v3 on a REAL Core through frame bridges (protocol
 * bots logged in as modded clients). Three bots: A and B (op 0, ordinary players) and C (op 4). Raw frames, so it can
 * send what a modified client would send. Needs the test ownership adapter mod (nwowntest) on the server.
 * usage: RigV3Check &lt;portA&gt; &lt;portB&gt; &lt;portC&gt;
 */
public final class RigV3Check {
    static int pass, fail;

    static void check(String name, boolean ok, Object detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + " — " + detail);
    }

    /** One bot connection (raw frames + control). */
    static final class Bot {
        final String label;
        final Socket sock;
        final DataOutputStream out;
        final LinkedBlockingQueue<Frames.Frame> frames = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<String> controls = new LinkedBlockingQueue<>();
        volatile String name = "";
        int rid = 1 << 20;
        /** Bytes of frames received (payload + 5 header bytes), for traffic measurements. */
        final java.util.concurrent.atomic.AtomicLong bytes = new java.util.concurrent.atomic.AtomicLong();

        Bot(String label, int port) throws IOException {
            this.label = label;
            this.sock = new Socket("127.0.0.1", port);
            this.out = new DataOutputStream(sock.getOutputStream());
            Thread t = new Thread(this::read, "bot-" + label);
            t.setDaemon(true);
            t.start();
        }

        void read() {
            try (DataInputStream in = new DataInputStream(sock.getInputStream())) {
                while (true) {
                    int kind = in.readUnsignedByte();
                    int len = in.readInt();
                    byte[] p = in.readNBytes(len);
                    if (kind == 0) {
                        bytes.addAndGet(len + 5L);
                        try { frames.add(Frames.decode(p, Frames.MAX_S2C_NBT)); } catch (IOException e) { System.out.println("[" + label + "] undecodable frame"); }
                    } else if (kind == 1) {
                        String c = new String(p, StandardCharsets.UTF_8);
                        if (c.startsWith("NAME ")) name = c.substring(5);
                        controls.add(c);
                    }
                }
            } catch (IOException e) {
                System.out.println("[" + label + "] bridge closed");
            }
        }

        synchronized void raw(int kind, byte[] p) throws IOException {
            out.writeByte(kind);
            out.writeInt(p.length);
            out.write(p);
            out.flush();
        }

        void control(String c) throws IOException { raw(1, c.getBytes(StandardCharsets.UTF_8)); }

        String rcon(String cmd) throws Exception {
            controls.clear();
            control("RCON " + cmd);
            long end = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < end) {
                String c = controls.poll(500, TimeUnit.MILLISECONDS);
                if (c != null && c.startsWith("RCONOUT ")) return c.substring(8);
            }
            return "(no rcon answer)";
        }

        int send(String type, Map<String, Object> body) throws IOException {
            int r = ++rid;
            body.put("rid", r);
            raw(0, Frames.encode(type, 1, body, 1 << 20));
            return r;
        }

        Frames.Frame call(String type, Map<String, Object> body) throws Exception {
            Thread.sleep(130);
            int r = send(type, body);
            return waitRid(r, 15_000);
        }

        Frames.Frame waitRid(int r, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) {
                Frames.Frame f = frames.poll(200, TimeUnit.MILLISECONDS);
                if (f != null && Nbt.i(f.body(), "rid", Integer.MIN_VALUE) == r) return f;
            }
            return new Frames.Frame("timeout", 0, Map.of());
        }

        Frames.Frame waitType(String type, int sid, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) {
                Frames.Frame f = frames.poll(200, TimeUnit.MILLISECONDS);
                if (f != null && f.type().equals(type) && (sid < 0 || Nbt.i(f.body(), "sid", -1) == sid)) return f;
            }
            return null;
        }
    }

    static Map<String, Object> m(Object... kv) {
        Map<String, Object> x = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) x.put((String) kv[i], kv[i + 1]);
        return x;
    }

    static Frames.Frame hello(Bot b) throws Exception { return b.call("hello", m("protocol", 3, "minProtocol", 1, "client", "rig-v3check")); }

    static Frames.Frame q(Bot b, String sec, Map<String, Object> a) throws Exception { return b.call("v3.q", m("sec", sec, "a", a)); }

    static String code(Frames.Frame f) { return f.type().equals("v3.err") ? Nbt.str(f.body(), "code") : f.type().equals("error") ? Nbt.str(f.body(), "error") : f.type(); }

    static List<String> sections(Frames.Frame w) {
        List<String> l = new ArrayList<>();
        for (Map<String, Object> s : Nbt.compounds(w.body(), "sections")) l.add(Nbt.str(s, "id"));
        return l;
    }

    public static void main(String[] args) throws Exception {
        Bot a = new Bot("A", Integer.parseInt(args[0])), b = new Bot("B", Integer.parseInt(args[1])), c = new Bot("C", Integer.parseInt(args[2]));
        Thread.sleep(1500);
        System.out.println("[rig] bots A=" + a.name + " B=" + b.name + " C=" + c.name);
        c.rcon("op " + c.name);
        c.rcon("deop " + a.name);
        c.rcon("deop " + b.name);
        Thread.sleep(1500);

        // ---- 1. handshake with real PermissionAPI nodes (default handler = op levels)
        Frames.Frame wa = hello(a), wb = hello(b), wc = hello(c);
        check("v3 handshake (real network, real permission nodes): A/B PLAYER, C ADMINISTRATOR",
                wa.type().equals("v3.welcome") && Nbt.str(Nbt.compound(wa.body(), "access"), "profile").equals("PLAYER")
                        && Nbt.str(Nbt.compound(wb.body(), "access"), "profile").equals("PLAYER")
                        && Nbt.str(Nbt.compound(wc.body(), "access"), "profile").equals("ADMINISTRATOR"),
                Nbt.str(Nbt.compound(wa.body(), "access"), "profile") + "/" + Nbt.str(Nbt.compound(wc.body(), "access"), "profile"));
        check("player catalog has no server/admin sections", !sections(wa).contains("core.overview") && !sections(wa).contains("core.audit")
                && sections(wa).contains("core.public"), sections(wa));
        check("player welcome carries no core version", !wa.body().containsKey("core"), wa.body().keySet());

        // ---- 2. forged requests from a modified client (A, op 0)
        for (String sec : List.of("core.overview", "core.players", "core.regions", "core.audit", "core.settings", "core.mods", "core.near")) {
            Frames.Frame f = q(a, sec, m());
            check("forged v3.q " + sec + " by a player → permission", code(f).equals("permission"), code(f));
        }
        Frames.Frame lg = a.call("get", m("q", "pins"));
        check("forged legacy get pins by a player → error, no data", lg.type().equals("error"), code(lg));
        Frames.Frame fpv = a.call("v3.preview", m("id", "core.pin.mod.session", "p", m("namespace", "minecraft", "op", "add")));
        check("forged admin action preview by a player → unknown_action", code(fpv).equals("unknown_action"), code(fpv));
        Frames.Frame pub = q(a, "core.public", m());
        check("public numbers for a player: no names / positions", !Nbt.compound(pub.body(), "d").containsKey("players"), Nbt.compound(pub.body(), "d").keySet());

        // ---- 3. ownership: no adapter
        c.rcon("nwowntest disable");
        Thread.sleep(1500);
        Frames.Frame na = q(a, "core.own.blocks", m("radius", 2));
        check("server without an ownership adapter → ownership_unknown", code(na).equals("ownership_unknown"), code(na));

        // ---- 4. two players in one region, different claims, shared team chest
        Frames.Frame pl = q(c, "core.players", m());
        Map<String, Object> pc = Nbt.compound(Nbt.compound(pl.body(), "d"), "p:" + c.name);
        int[] pos = Nbt.ints(pc, "pos");
        int sx = pos.length == 3 ? pos[0] : 0, sy = pos.length == 3 ? pos[1] : 80, sz = pos.length == 3 ? pos[2] : 0;
        c.rcon("tp " + a.name + " " + (sx + 4) + " " + sy + " " + sz);
        c.rcon("tp " + b.name + " " + (sx - 4) + " " + sy + " " + sz);
        int cy = sy + 3;
        String chestA = (sx + 6) + " " + cy + " " + sz, chestB = (sx - 6) + " " + cy + " " + sz, chestT = sx + " " + cy + " " + (sz + 6), chestU = sx + " " + cy + " " + (sz - 6);
        for (String p : List.of(chestA, chestB, chestT, chestU)) c.rcon("setblock " + p + " minecraft:chest");
        c.rcon("nwowntest enable");
        c.rcon("nwowntest claim ca " + (sx + 2) + " " + (sz - 20) + " " + (sx + 20) + " " + (sz + 20) + " " + a.name);
        c.rcon("nwowntest claim cb " + (sx - 20) + " " + (sz - 20) + " " + (sx - 2) + " " + (sz + 20) + " " + b.name);
        c.rcon("nwowntest claim ct " + (sx - 1) + " " + (sz + 5) + " " + (sx + 1) + " " + (sz + 7) + " team:t1");
        c.rcon("nwowntest team t1 add " + a.name);
        c.rcon("nwowntest team t1 add " + b.name);
        Thread.sleep(2500);
        a.frames.clear();
        b.frames.clear();
        Frames.Frame pl2 = q(c, "core.players", m());
        Map<String, Object> pd = Nbt.compound(pl2.body(), "d");
        int ra = Nbt.i(Nbt.compound(pd, "p:" + a.name), "region", -9), rb = Nbt.i(Nbt.compound(pd, "p:" + b.name), "region", -8);
        System.out.println("[rig] simulation region of A=" + ra + " B=" + rb + " (same region: " + (ra == rb) + ")");
        String kA = "b:" + chestA.replace(' ', ','), kB = "b:" + chestB.replace(' ', ','), kT = "b:" + chestT.replace(' ', ','), kU = "b:" + chestU.replace(' ', ',');
        Map<String, Object> oa = Nbt.compound(q(a, "core.own.blocks", m("radius", 2)).body(), "d");
        Map<String, Object> ob = Nbt.compound(q(b, "core.own.blocks", m("radius", 2)).body(), "d");
        Map<String, Object> oc = Nbt.compound(q(c, "core.own.blocks", m("radius", 2)).body(), "d");
        check("A sees own chest + team chest, not B's, not the unowned one", oa.containsKey(kA) && oa.containsKey(kT) && !oa.containsKey(kB) && !oa.containsKey(kU),
                "A keys " + oa.keySet().stream().filter(k -> k.startsWith("b:")).toList() + " hidden=" + Nbt.i(oa, "hidden", -1) + " regionA=" + ra + " regionB=" + rb);
        check("B sees own chest + team chest, not A's", ob.containsKey(kB) && ob.containsKey(kT) && !ob.containsKey(kA) && !ob.containsKey(kU),
                "B keys " + ob.keySet().stream().filter(k -> k.startsWith("b:")).toList());
        check("admin (VIEW_ALL_MACHINES) sees all four", oc.containsKey(kA) && oc.containsKey(kB) && oc.containsKey(kT) && oc.containsKey(kU), "visible=" + Nbt.i(oc, "visible", -1));
        boolean noLeak = true;
        for (Map.Entry<String, Object> e : oa.entrySet()) if (e.getKey().startsWith("b:") && String.valueOf(e.getValue()).contains(b.name)) noLeak = false;
        check("A's answer mentions nothing of B (no names, nothing hidden is counted)", noLeak && !oa.containsKey("hidden") && !String.valueOf(oa).contains(b.name), "hidden=" + Nbt.i(oa, "hidden", -1));

        // ---- 5. team membership change during an active subscription
        Frames.Frame sa = a.call("v3.sub", m("sec", "core.own.blocks", "a", m("radius", 2), "per", 2000L));
        int sid = Nbt.i(sa.body(), "sid", -1);
        check("A subscribed to own blocks (snapshot has the team chest)", sa.type().equals("v3.res") && Nbt.compound(sa.body(), "d").containsKey(kT), sa.type());
        c.rcon("nwowntest team t1 remove " + a.name);
        Frames.Frame acc = a.waitType("v3.access", -1, 5000);
        Frames.Frame end = a.waitType("v3.end", sid, 5000);
        check("team change → v3.access ownershipChanged + stream ended ownership_changed (invalidate)",
                acc != null && Nbt.bool(acc.body(), "ownershipChanged") && end != null && Nbt.str(end.body(), "reason").equals("ownership_changed") && Nbt.bool(end.body(), "invalidate"),
                (acc == null ? "no access" : "access") + " / " + (end == null ? "no end" : end.body()));
        Map<String, Object> oa2 = Nbt.compound(q(a, "core.own.blocks", m("radius", 2)).body(), "d");
        check("after leaving the team A no longer sees the team chest", !oa2.containsKey(kT) && oa2.containsKey(kA), oa2.keySet().stream().filter(k -> k.startsWith("b:")).toList());

        // ---- 6. permission revoked mid-stream (real de-op through RCON)
        Frames.Frame cr = c.call("v3.sub", m("sec", "core.regions", "a", m(), "per", 2000L));
        int csid = Nbt.i(cr.body(), "sid", -1);
        c.frames.clear();
        c.send("v3.resync", m("sid", csid));
        Frames.Frame csn = c.waitType("v3.snap", csid, 5000);
        check("v3.resync → full v3.snap of the regions stream", csn != null && Nbt.compound(csn.body(), "d").keySet().stream().anyMatch(k -> k.startsWith("dim:")),
                csn == null ? "none" : "rev " + Nbt.l(csn.body(), "rev", -1));
        c.rcon("deop " + c.name);
        Frames.Frame cacc = c.waitType("v3.access", -1, 5000);
        Frames.Frame cend = c.waitType("v3.end", csid, 5000);
        check("de-op → v3.access PLAYER + regions stream ended revoked (invalidate)",
                cacc != null && Nbt.str(Nbt.compound(cacc.body(), "access"), "profile").equals("PLAYER") && cend != null && Nbt.str(cend.body(), "reason").equals("revoked"),
                (cacc == null ? "no access" : Nbt.str(Nbt.compound(cacc.body(), "access"), "profile")) + " / " + (cend == null ? "no end" : cend.body()));
        Thread.sleep(3000);
        boolean silent = true;
        for (Frames.Frame f : c.frames) if (Nbt.i(f.body(), "sid", -1) == csid && (f.type().equals("v3.delta") || f.type().equals("v3.snap"))) silent = false;
        check("no regions frame after revocation", silent, c.frames.size() + " frames");
        c.rcon("op " + c.name);
        Frames.Frame cacc2 = c.waitType("v3.access", -1, 5000);
        check("re-op → v3.access ADMINISTRATOR", cacc2 != null && Nbt.str(Nbt.compound(cacc2.body(), "access"), "profile").equals("ADMINISTRATOR"),
                cacc2 == null ? "none" : Nbt.str(Nbt.compound(cacc2.body(), "access"), "profile"));

        // ---- 7. dangerous action: server-issued confirmation, replay
        Map<String, Object> pin = m("namespace", "minecraft", "op", "add");
        Frames.Frame pv = c.call("v3.preview", m("id", "core.pin.mod.session", "p", pin));
        String tok = Nbt.str(pv.body(), "tok");
        Thread.sleep(2100);
        Frames.Frame r1 = c.call("v3.run", m("id", "core.pin.mod.session", "p", pin, "tok", tok, "req", "rig-1"));
        check("confirmed action runs", r1.type().equals("v3.result") && Nbt.bool(r1.body(), "ok"), r1.body());
        Thread.sleep(2100);
        Frames.Frame r2 = c.call("v3.run", m("id", "core.pin.mod.session", "p", pin, "tok", tok, "req", "rig-2"));
        check("replayed confirmation token (new requestId) → confirmation_invalid used", code(r2).equals("confirmation_invalid")
                && "used".equals(Nbt.str(Nbt.compound(r2.body(), "d"), "reason")), r2.body());
        Thread.sleep(2100);
        Frames.Frame r3 = c.call("v3.run", m("id", "core.pin.mod.session", "p", pin, "req", "rig-1"));
        check("replayed requestId → remembered result dup, not executed twice", Nbt.bool(r3.body(), "dup"), r3.body());
        Frames.Frame stolen = a.call("v3.run", m("id", "core.pin.mod.session", "p", pin, "tok", tok, "req", "rig-a1"));
        check("player replays the admin's token → refused (unknown_action)", code(stolen).equals("unknown_action"), code(stolen));
        Map<String, Object> unpin = m("namespace", "minecraft", "op", "remove");
        String tok2 = Nbt.str(c.call("v3.preview", m("id", "core.pin.mod.session", "p", unpin)).body(), "tok");
        Thread.sleep(2100);
        Frames.Frame r4 = c.call("v3.run", m("id", "core.pin.mod.session", "p", unpin, "tok", tok2, "req", "rig-3"));
        check("cleanup: pin released", Nbt.bool(r4.body(), "ok"), r4.body());

        // ---- 8. oversized / malformed / flood
        a.raw(0, new byte[9000]);
        Frames.Frame big = a.waitType("error", -1, 4000);
        check("oversized frame (9000 B) → error too_large", big != null && Nbt.str(big.body(), "error").equals("too_large"), big == null ? "none" : big.body());
        a.raw(0, new byte[] {1, 0, 0, 4, 'v', '3', '.', 'q', 0, 0, 0, 1, 77, 77, 77, 77});
        Frames.Frame mal = a.waitType("error", -1, 4000);
        check("malformed frame → error malformed", mal != null && Nbt.str(mal.body(), "error").equals("malformed"), mal == null ? "none" : mal.body());
        Thread.sleep(2500);
        a.frames.clear();
        for (int i = 0; i < 80; i++) a.send("v3.q", m("sec", "core.public", "a", m()));
        Thread.sleep(2500);
        int rate = 0, answered = 0;
        for (Frames.Frame f : a.frames) {
            if (f.type().equals("error") && Nbt.str(f.body(), "error").equals("rate_limited")) rate++;
            if (f.type().equals("v3.res")) answered++;
        }
        check("request flood (80 at once): bounded answers, rate_limited reported, server alive", rate > 0 && answered <= 25, "answered=" + answered + " rateLimited=" + rate);
        Thread.sleep(3000);
        Frames.Frame alive = q(a, "core.public", m());
        check("after the flood the session still works", alive.type().equals("v3.res"), alive.type());

        // ---- 9. subscription flood
        List<Integer> sids = new ArrayList<>();
        String ninth = "";
        for (String sec : List.of("core.public", "core.metrics", "core.alerts", "core.pins", "core.spikes", "core.overview", "core.regions", "core.actions", "core.access")) {
            Frames.Frame f = c.call("v3.sub", m("sec", sec, "a", m(), "per", 5000L));
            if (f.type().equals("v3.res")) sids.add(Nbt.i(f.body(), "sid", -1)); else ninth = code(f);
            Thread.sleep(400);
        }
        check("9th subscription → too_many_subscriptions", sids.size() == 8 && ninth.equals("too_many_subscriptions"), sids.size() + " / " + ninth);
        c.send("v3.unsub", m("sid", 0));
        Thread.sleep(1000);

        // ---- 10. slow reader: C stops reading for 12 s with three 1 s streams
        Map<Integer, Long> lastRev = new LinkedHashMap<>();
        for (String sec : List.of("core.overview", "core.metrics", "core.public")) {
            Frames.Frame f = c.call("v3.sub", m("sec", sec, "a", m(), "per", 1000L));
            lastRev.put(Nbt.i(f.body(), "sid", -1), Nbt.l(f.body(), "rev", 1));
        }
        c.frames.clear();
        c.control("PAUSE 12000");
        Thread.sleep(9000);
        String st = a.rcon("nestworld inspector");
        String line = st.lines().filter(l -> l.contains("v3 " + c.name)).findFirst().orElse(st.length() > 300 ? st.substring(0, 300) : st);
        System.out.println("[rig] server status during the pause: " + line);
        check("server side during the pause: outbound bounded (status line present)", line.contains("outFrames="), line);
        Thread.sleep(6000);
        boolean chainOk = true;
        int seen = 0;
        for (Frames.Frame f : new ArrayList<>(c.frames)) {
            int s2 = Nbt.i(f.body(), "sid", -1);
            if (!lastRev.containsKey(s2)) continue;
            if (f.type().equals("v3.delta")) { chainOk &= Nbt.l(f.body(), "base", -1) == lastRev.get(s2); lastRev.put(s2, Nbt.l(f.body(), "rev", -1)); seen++; }
            else if (f.type().equals("v3.snap")) { lastRev.put(s2, Nbt.l(f.body(), "rev", -1)); seen++; }
        }
        check("after the pause: streams continue, every delta applies to the client's revision", chainOk && seen > 0, "frames=" + seen + " chainOk=" + chainOk);
        c.send("v3.unsub", m("sid", 0));

        // ---- cleanup
        for (String p : List.of(chestA, chestB, chestT, chestU)) c.rcon("setblock " + p + " minecraft:air");
        c.rcon("nwowntest unclaim ca");
        c.rcon("nwowntest unclaim cb");
        c.rcon("nwowntest unclaim ct");
        c.rcon("nwowntest disable");
        System.out.println("[rig] RESULT " + (fail == 0 ? "PASS" : "FAIL") + " (" + pass + " pass, " + fail + " fail)");
        System.exit(fail == 0 ? 0 : 1);
    }
}
