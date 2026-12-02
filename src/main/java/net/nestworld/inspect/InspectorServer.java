package net.nestworld.inspect;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Per-player inspector sessions: handshake, permission, rate limits, subscriptions, request dispatch and the one
 * write action (docs/contracts/InspectorProtocol.md "Requests", "Permissions", "Limits").
 *
 * <pre>
 * InspectorServer
 * Responsibility:
 *   Decide, for every frame and every push, whether THIS player may get THIS data now, and route the work.
 * Does:
 *   - ignores frames from a player whose client did not announce the channel (nothing is ever sent to them);
 *   - permission per request with the player's CURRENT op level (server.getProfilePermissions, read on MAIN for
 *     every request; for pushes, the level cached by {@link #refreshOps} at most 1 s old): view = op 2, change = op 4;
 *     the client's claims are never used;
 *   - token-bucket rate limit per player (requests and writes separately) and size caps (InspectorProtocol);
 *   - routes reads to the collector thread (history, mods, pins, domains, spikes, alerts) or runs them on MAIN with
 *     a budget when they must read game state (addons, near);
 *   - the write "pinSession" (op 4): add/remove a SESSION pin of a mod namespace, audit-logged, refusal reasons sent.
 * Does NOT:
 *   - send another player's inventory, any file path, RCON or config data (no such payload exists);
 *   - keep sessions across a logout or a server stop.
 * Threading:
 *   onFrame / refreshOps / write action -&gt; MAIN; push / collector-routed replies -&gt; collector thread;
 *   SESSIONS is a ConcurrentHashMap, Session fields read cross-thread are volatile or concurrent.
 * Failure:
 *   malformed frame -&gt; error "malformed"; unknown type/topic -&gt; error "unknown"; no hello -&gt; error "no_hello";
 *   permission -&gt; error "permission" (with need/have, nothing else); rate -&gt; error "rate_limited" (at most one per
 *   second, further frames dropped silently); reply too large -&gt; error "too_large".
 * </pre>
 */
public final class InspectorServer {
    private InspectorServer() {}

    private static final Logger LOGGER = LogManager.getLogger("NestWorld/Inspector");
    /** Reason prefix of the session pins this tool creates (only those may be removed through it). */
    static final String PIN_REASON_PREFIX = "inspector:";

    static final AtomicLong framesIn = new AtomicLong(), framesOut = new AtomicLong(), bytesOut = new AtomicLong(),
            refusedPermission = new AtomicLong(), refusedRate = new AtomicLong(), ignoredNoChannel = new AtomicLong(),
            malformed = new AtomicLong(), oversized = new AtomicLong(), writes = new AtomicLong();

    /** Token bucket; pure, the caller passes the clock. Not thread-safe (one per session, used on MAIN). */
    static final class TokenBucket {
        final double capacity, perMs;
        double tokens;
        long lastMs;

        TokenBucket(double capacity, double perSecond, long nowMs) {
            this.capacity = capacity;
            this.perMs = perSecond / 1000.0;
            this.tokens = capacity;
            this.lastMs = nowMs;
        }

        boolean tryTake(long nowMs) {
            if (nowMs > lastMs) {
                tokens = Math.min(capacity, tokens + (nowMs - lastMs) * perMs);
                lastMs = nowMs;
            }
            if (tokens >= 1) {
                tokens -= 1;
                return true;
            }
            return false;
        }
    }

    static final class Session {
        final UUID id;
        final String name;
        volatile ServerPlayer player;
        volatile int op;
        volatile int protocol;            // 0 until hello negotiated
        volatile String clientVersion = "";
        final Map<String, Long> subs = new ConcurrentHashMap<>();         // topic -> period ms
        final Map<String, Long> lastPushMs = new ConcurrentHashMap<>();   // collector thread
        final TokenBucket req, write;
        long lastLimitReplyMs, lastNearMs, lastAddonsMs;
        /** A view session is open (welcome with canView sent) and its opening is in the audit log. */
        volatile boolean viewing;
        volatile boolean refusalAudited;

        Session(ServerPlayer p, long now) {
            this.id = p.getUUID();
            this.name = p.getGameProfile().getName();
            this.player = p;
            this.req = new TokenBucket(InspectorProtocol.REQ_BURST, InspectorProtocol.REQ_PER_SECOND, now);
            this.write = new TokenBucket(InspectorProtocol.WRITE_BURST, 1000.0 / InspectorProtocol.WRITE_EVERY_MS, now);
        }
    }

    static final Map<UUID, Session> SESSIONS = new ConcurrentHashMap<>();

    static Collection<Session> sessions() { return SESSIONS.values(); }

    /** Audit trail of WHO looked: one line when a viewer session opens, one when it ends (off-thread append). */
    private static void auditViewOpen(Session s) {
        if (s.viewing) return;
        s.viewing = true;
        InspectorAudit.record(s.name, s.id.toString(), s.op, "view-open", "client:" + s.clientVersion, "", "", "ok");
    }

    private static void auditViewClose(Session s, String reason) {
        if (!s.viewing) return;
        s.viewing = false;
        InspectorAudit.record(s.name, s.id.toString(), s.op, "view-close", "client:" + s.clientVersion, "", "", reason);
    }

    static void clear() {
        for (Session s : SESSIONS.values()) auditViewClose(s, "server-stop");
        SESSIONS.clear();
        InspectorMainCost.ACTIVE = false;
    }

    static void onLogout(UUID id) {
        Session s = SESSIONS.remove(id);
        if (s != null) auditViewClose(s, "logout");
    }

    // ------------------------------------------------------------------ MAIN: one C2S frame

    static void onFrame(ServerPlayer p, byte[] data) {
        InspectorService svc = InspectorService.get();
        if (svc == null) return;                                   // no server running the inspector
        if (!InspectorChannel.present(p)) {                        // never answer a client that did not announce us
            ignoredNoChannel.incrementAndGet();
            return;
        }
        MinecraftServer server = svc.server;
        long now = System.currentTimeMillis();
        Session s = SESSIONS.computeIfAbsent(p.getUUID(), k -> new Session(p, now));
        s.player = p;
        if (!s.req.tryTake(now)) {
            refusedRate.incrementAndGet();
            if (now - s.lastLimitReplyMs >= 1000) {
                s.lastLimitReplyMs = now;
                reply(s, InspectorProtocol.S_ERROR, error(-1, "rate_limited"));
            }
            return;
        }
        framesIn.incrementAndGet();
        if (data == null) {
            oversized.incrementAndGet();
            reply(s, InspectorProtocol.S_ERROR, error(-1, "too_large"));
            return;
        }
        InspectorWire.Frame f;
        try {
            f = InspectorWire.decode(data, InspectorProtocol.MAX_C2S_NBT);
        } catch (IOException | RuntimeException e) {
            malformed.incrementAndGet();
            reply(s, InspectorProtocol.S_ERROR, error(-1, "malformed"));
            return;
        }
        int rid = f.body().contains("rid") ? f.body().getInt("rid") : -1;
        s.op = server.getProfilePermissions(p.getGameProfile());
        try {
            handle(svc, s, f.type(), f.body(), rid, now);
        } catch (Throwable t) {
            LOGGER.warn("[INSPECTOR] request {} from {} failed: {}", f.type(), s.name, t.toString());
            reply(s, InspectorProtocol.S_ERROR, error(rid, "failed"));
        }
    }

    private static void handle(InspectorService svc, Session s, String type, CompoundTag body, int rid, long now) {
        if (InspectorProtocol.C_HELLO.equals(type)) {
            hello(s, body, rid);
            return;
        }
        if (s.protocol == 0) {
            reply(s, InspectorProtocol.S_ERROR, error(rid, "no_hello"));
            return;
        }
        switch (type) {
            case InspectorProtocol.C_SUBSCRIBE -> {
                if (!allowed(s, InspectorProtocol.OP_VIEW, rid)) return;
                String topic = body.getString("topic");
                if (!InspectorProtocol.T_OVERVIEW.equals(topic) && !InspectorProtocol.T_REGIONS.equals(topic)) {
                    reply(s, InspectorProtocol.S_ERROR, error(rid, "unknown"));
                    return;
                }
                if (!s.subs.containsKey(topic) && s.subs.size() >= InspectorProtocol.MAX_SUBSCRIPTIONS) {
                    reply(s, InspectorProtocol.S_ERROR, error(rid, "too_many"));
                    return;
                }
                long period = Math.max(InspectorProtocol.MIN_PERIOD_MS, body.contains("periodMs") ? body.getLong("periodMs")
                        : InspectorProtocol.T_REGIONS.equals(topic) ? 2000 : 1000);
                s.subs.put(topic, period);
                s.lastPushMs.remove(topic);
                svc.pushNow(s, topic);                       // collector thread sends the latest cached frame
            }
            case InspectorProtocol.C_UNSUBSCRIBE -> {
                String topic = body.getString("topic");
                if (topic.isEmpty()) s.subs.clear(); else s.subs.remove(topic);
            }
            case InspectorProtocol.C_GET -> {
                if (!allowed(s, InspectorProtocol.OP_VIEW, rid)) return;
                String q = body.getString("q");
                switch (q) {
                    case InspectorProtocol.Q_HISTORY, InspectorProtocol.Q_MODS, InspectorProtocol.Q_PINS,
                            InspectorProtocol.Q_DOMAINS, InspectorProtocol.Q_SPIKES, InspectorProtocol.Q_ALERTS ->
                            svc.answerOffThread(s, q, body.copy(), rid);
                    case InspectorProtocol.Q_ADDONS -> {
                        if (now - s.lastAddonsMs < 1000) { reply(s, InspectorProtocol.S_ERROR, error(rid, "rate_limited")); return; }
                        s.lastAddonsMs = now;
                        sendData(s, q, rid, InspectorQueries.addons(svc.server, s.player, s.op));
                    }
                    case InspectorProtocol.Q_NEAR -> {
                        if (now - s.lastNearMs < 1000) { reply(s, InspectorProtocol.S_ERROR, error(rid, "rate_limited")); return; }
                        s.lastNearMs = now;
                        sendData(s, q, rid, InspectorNear.collect(s.player, body.getInt("radius")));
                    }
                    default -> reply(s, InspectorProtocol.S_ERROR, error(rid, "unknown"));
                }
            }
            case InspectorProtocol.C_PIN_SESSION -> pinSession(s, body, rid, now);
            default -> reply(s, InspectorProtocol.S_ERROR, error(rid, "unknown"));
        }
    }

    private static void hello(Session s, CompoundTag body, int rid) {
        int cMax = body.contains("protocol") ? body.getInt("protocol") : 1;
        int cMin = body.contains("minProtocol") ? body.getInt("minProtocol") : cMax;
        s.clientVersion = body.getString("client");
        int chosen = negotiate(cMin, cMax, InspectorProtocol.PROTOCOL_MIN, InspectorProtocol.PROTOCOL);
        CompoundTag w = new CompoundTag();
        w.putInt("rid", rid);
        w.putInt("serverMin", InspectorProtocol.PROTOCOL_MIN);
        w.putInt("serverMax", InspectorProtocol.PROTOCOL);
        if (chosen == 0) {
            s.protocol = 0;
            w.putString("error", "incompatible");
            reply(s, InspectorProtocol.S_ERROR, w);
            return;
        }
        s.protocol = chosen;
        if (s.op >= InspectorProtocol.OP_VIEW) {
            auditViewOpen(s);
        } else if (!s.refusalAudited) {
            s.refusalAudited = true;
            InspectorAudit.record(s.name, s.id.toString(), s.op, "view-refused", "client:" + s.clientVersion, "", "",
                    "permission need=" + InspectorProtocol.OP_VIEW);
        }
        w.putInt("protocol", chosen);
        w.putInt("op", s.op);
        w.putInt("needView", InspectorProtocol.OP_VIEW);
        w.putInt("needChange", InspectorProtocol.OP_CHANGE);
        w.putBoolean("canView", s.op >= InspectorProtocol.OP_VIEW);
        w.putBoolean("canWrite", s.op >= InspectorProtocol.OP_CHANGE);
        if (s.op >= InspectorProtocol.OP_VIEW) {
            w.putString("core", coreVersion());
            ListTag topics = new ListTag();
            topics.add(StringTag.valueOf(InspectorProtocol.T_OVERVIEW));
            topics.add(StringTag.valueOf(InspectorProtocol.T_REGIONS));
            w.put("topics", topics);
            ListTag qs = new ListTag();
            for (String q : new String[] {InspectorProtocol.Q_HISTORY, InspectorProtocol.Q_MODS, InspectorProtocol.Q_PINS,
                    InspectorProtocol.Q_DOMAINS, InspectorProtocol.Q_SPIKES, InspectorProtocol.Q_ADDONS, InspectorProtocol.Q_NEAR,
                    InspectorProtocol.Q_ALERTS}) qs.add(StringTag.valueOf(q));
            w.put("queries", qs);
            ListTag writes = new ListTag();
            if (s.op >= InspectorProtocol.OP_CHANGE) writes.add(StringTag.valueOf(InspectorProtocol.C_PIN_SESSION));
            w.put("writes", writes);
            CompoundTag lim = new CompoundTag();
            lim.putInt("maxC2S", InspectorProtocol.MAX_C2S_BYTES);
            lim.putInt("maxS2C", InspectorProtocol.MAX_S2C_BYTES);
            lim.putInt("reqPerSecond", InspectorProtocol.REQ_PER_SECOND);
            lim.putInt("reqBurst", InspectorProtocol.REQ_BURST);
            lim.putInt("writeEveryMs", InspectorProtocol.WRITE_EVERY_MS);
            lim.putInt("minPeriodMs", InspectorProtocol.MIN_PERIOD_MS);
            w.put("limits", lim);
        }
        reply(s, InspectorProtocol.S_WELCOME, w);
    }

    /** Highest protocol both sides speak, or 0 when the ranges do not overlap. Pure. */
    static int negotiate(int clientMin, int clientMax, int serverMin, int serverMax) {
        int chosen = Math.min(clientMax, serverMax);
        return chosen >= Math.max(clientMin, serverMin) ? chosen : 0;
    }

    private static boolean allowed(Session s, int need, int rid) {
        if (s.op >= need) return true;
        refusedPermission.incrementAndGet();
        CompoundTag e = error(rid, "permission");
        e.putInt("need", need);
        e.putInt("have", s.op);
        reply(s, InspectorProtocol.S_ERROR, e);
        return false;
    }

    // ------------------------------------------------------------------ MAIN: the one write action

    private static void pinSession(Session s, CompoundTag body, int rid, long now) {
        String ns = body.getString("ns").trim();
        String op = body.getString("op");
        String action = "pinSession." + (op.isEmpty() ? "?" : op);
        ServerPlayer p = s.player;
        String uuid = s.id.toString();
        if (s.op < InspectorProtocol.OP_CHANGE) {
            refusedPermission.incrementAndGet();
            InspectorAudit.record(s.name, uuid, s.op, action, ns, "-", "-", "refused:permission");
            CompoundTag e = error(rid, "permission");
            e.putInt("need", InspectorProtocol.OP_CHANGE);
            e.putInt("have", s.op);
            reply(s, InspectorProtocol.S_ERROR, e);
            return;
        }
        if (!s.write.tryTake(now)) {
            refusedRate.incrementAndGet();
            InspectorAudit.record(s.name, uuid, s.op, action, ns, "-", "-", "refused:rate_limited");
            reply(s, InspectorProtocol.S_RESULT, result(rid, action, ns, false, "rate_limited", "", ""));
            return;
        }
        writes.incrementAndGet();
        net.nestworld.region.NestworldRegionSystem sys = net.nestworld.region.NestworldRegionSystem.isInitialised()
                ? net.nestworld.region.NestworldRegionSystem.get() : null;
        net.nestworld.region.NestworldPins pins = sys == null ? null : sys.getPins();
        String before = pins == null ? "" : pins.modPinOrigins(ns.isEmpty() ? " " : ns);
        String reason;
        boolean ok = false;
        if (pins == null) {
            reason = "pins_not_loaded";
        } else if (ns.isEmpty() || !ResourceLocation.isValidNamespace(ns)) {
            reason = "invalid_namespace";
        } else if ("add".equals(op)) {
            if (!net.minecraftforge.fml.ModList.get().isLoaded(ns) && !"minecraft".equals(ns)) {
                reason = "unknown_mod";
            } else if (!before.isEmpty()) {
                reason = "already_pinned";
            } else if (net.nestworld.region.NestworldPins.requestSessionModPin(ns, PIN_REASON_PREFIX + " " + s.name)) {
                ok = true;
                reason = "ok";
            } else {
                reason = "refused_by_core";
            }
        } else if ("remove".equals(op)) {
            var r = net.nestworld.region.NestworldPins.releaseSessionModPin(ns, PIN_REASON_PREFIX);
            switch (r) {
                case RELEASED -> { ok = true; reason = "ok"; }
                case RELEASED_STILL_PINNED -> { ok = true; reason = "ok_still_pinned"; }
                case NOT_OWNER -> reason = "not_inspector_session_pin";
                default -> reason = "not_a_session_pin";
            }
        } else {
            reason = "unknown_op";
        }
        String after = pins == null ? "" : pins.modPinOrigins(ns.isEmpty() ? " " : ns);
        InspectorAudit.record(s.name, uuid, s.op, action, ns, before.isEmpty() ? "none" : before,
                after.isEmpty() ? "none" : after, ok ? reason : "refused:" + reason);
        LOGGER.info("[INSPECTOR] {} {} {} by {} (op {}): {} ({} -> {})", action, ns, ok ? "done" : "refused", s.name, s.op,
                reason, before.isEmpty() ? "none" : before, after.isEmpty() ? "none" : after);
        reply(s, InspectorProtocol.S_RESULT, result(rid, action, ns, ok, reason, before, after));
    }

    private static CompoundTag result(int rid, String action, String target, boolean ok, String reason, String before, String after) {
        CompoundTag r = new CompoundTag();
        r.putInt("rid", rid);
        r.putString("action", action);
        r.putString("target", target);
        r.putBoolean("ok", ok);
        r.putString("reason", reason);
        r.putString("old", before.isEmpty() ? "none" : before);
        r.putString("new", after.isEmpty() ? "none" : after);
        return r;
    }

    // ------------------------------------------------------------------ MAIN: op refresh (scheduled by the collector)

    /** Re-reads every session's op level; drops subscriptions of players that lost view permission or left. */
    static void refreshOps(MinecraftServer server) {
        for (Session s : SESSIONS.values()) {
            ServerPlayer p = server.getPlayerList().getPlayer(s.id);
            if (p == null || !InspectorChannel.present(p)) {
                SESSIONS.remove(s.id);
                auditViewClose(s, "gone");
                continue;
            }
            s.player = p;
            int op = server.getProfilePermissions(p.getGameProfile());
            int was = s.op;
            s.op = op;
            if (op < InspectorProtocol.OP_VIEW) auditViewClose(s, "permission-lost");
            else if (s.protocol > 0) auditViewOpen(s);           // level raised while connected
            if (op < InspectorProtocol.OP_VIEW && !s.subs.isEmpty()) {
                s.subs.clear();
                CompoundTag e = error(-1, "permission");
                e.putInt("need", InspectorProtocol.OP_VIEW);
                e.putInt("have", op);
                reply(s, InspectorProtocol.S_ERROR, e);
            } else if (op != was && s.protocol > 0) {
                CompoundTag w = new CompoundTag();   // level changed: tell the client what it may do now
                w.putInt("rid", -1);
                w.putInt("protocol", s.protocol);
                w.putInt("op", op);
                w.putBoolean("canView", op >= InspectorProtocol.OP_VIEW);
                w.putBoolean("canWrite", op >= InspectorProtocol.OP_CHANGE);
                w.putBoolean("levelChanged", true);
                reply(s, InspectorProtocol.S_WELCOME, w);
            }
        }
    }

    // ------------------------------------------------------------------ sending

    static CompoundTag error(int rid, String code) {
        CompoundTag e = new CompoundTag();
        e.putInt("rid", rid);
        e.putString("error", code);
        return e;
    }

    /** Encode + send; any thread. A body above the S2C cap is replaced by error too_large. */
    static void reply(Session s, String type, CompoundTag body) {
        ServerPlayer p = s.player;
        if (p == null) return;
        byte[] frame = encode(type, body);
        if (frame == null) {
            CompoundTag e = error(body.contains("rid") ? body.getInt("rid") : -1, "too_large");
            frame = encode(InspectorProtocol.S_ERROR, e);
        }
        sendFrame(s, frame);
    }

    static void sendData(Session s, String what, int rid, CompoundTag payload) {
        CompoundTag d = new CompoundTag();
        d.putInt("rid", rid);
        d.putString("what", what);
        d.put("d", payload == null ? new CompoundTag() : payload);
        reply(s, InspectorProtocol.S_DATA, d);
    }

    static void sendFrame(Session s, byte[] frame) {
        ServerPlayer p = s.player;
        if (p != null && frame != null && InspectorChannel.send(p, frame)) {
            framesOut.incrementAndGet();
            bytesOut.addAndGet(frame.length);
        }
    }

    /** Encoded frame or null when above the S2C cap. */
    static byte[] encode(String type, CompoundTag body) {
        try {
            return InspectorWire.encode(type, InspectorProtocol.SCHEMA, body, InspectorProtocol.MAX_S2C_BYTES);
        } catch (IOException e) {
            return null;
        }
    }

    static String coreVersion() {
        try {
            return net.minecraftforge.versions.forge.ForgeVersion.getVersion();
        } catch (Throwable t) {
            return "?";
        }
    }

    static List<String> status() {
        List<String> out = new ArrayList<>();
        out.add("sessions=" + SESSIONS.size() + " framesIn=" + framesIn.get() + " framesOut=" + framesOut.get()
                + " bytesOut=" + bytesOut.get() + " refusedPermission=" + refusedPermission.get() + " refusedRate="
                + refusedRate.get() + " ignoredNoChannel=" + ignoredNoChannel.get() + " malformed=" + malformed.get()
                + " oversized=" + oversized.get() + " writes=" + writes.get());
        for (Session s : SESSIONS.values()) {
            out.add("  " + s.name + " op=" + s.op + " protocol=" + s.protocol + " client=" + s.clientVersion + " viewing=" + s.viewing + " subs=" + s.subs.keySet());
        }
        return out;
    }
}
