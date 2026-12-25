package net.nestworld.inspector.model;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.nestworld.inspector.net.Wire;

/**
 * Client-side protocol state machine and data store (docs/contracts/InspectorProtocol.md "Client"). Pure: talks to
 * the network only through {@link Sender}, takes the clock as a parameter — unit-tested without a game.
 *
 * <pre>
 * DISCONNECTED --join, server has channel--&gt; WAITING --welcome canView--&gt; READY
 *                  \--join, no channel--&gt; NO_SERVER_CHANNEL          \--welcome !canView--&gt; NO_PERMISSION
 *                                                     WAITING --error incompatible--&gt; INCOMPATIBLE
 *                                                     WAITING --no answer 10 s--&gt; NO_ANSWER
 * READY --error permission (lost op)--&gt; NO_PERMISSION; a later welcome levelChanged with canView --&gt; READY
 * </pre>
 * Not thread-safe: the client main thread owns it (packets are handled with consumerMainThread).
 */
public final class InspectorModel {
    public enum State { DISCONNECTED, NO_SERVER_CHANNEL, WAITING, NO_ANSWER, INCOMPATIBLE, NO_PERMISSION, READY }

    /** Sends one C2S frame (type + NBT body); false when it could not be sent. */
    public interface Sender { boolean send(String type, CompoundTag body); }

    public static final String CLIENT_VERSION = "0.7.0";
    public static final long HELLO_TIMEOUT_MS = 10_000;
    public static final long AUTO_RETRY_MS = 30_000;
    public static final int AUTO_RETRIES = 3;
    /** Two join signals for the same connection (login event + player entity) within this window send one hello. */
    public static final long JOIN_DEDUPE_MS = 2_000;

    private final Sender sender;
    private State state = State.DISCONNECTED;
    private long helloSentMs;
    private boolean announced;
    private int autoRetries;
    private int op, protocol, serverMin, serverMax, needView = 2, needChange = 4;
    private boolean canWrite;
    private String core = "";
    private final Set<String> writes = new HashSet<>();
    private int nextRid = 1;
    private final Map<Integer, String> pending = new HashMap<>();
    private final Set<String> subscribed = new HashSet<>();

    // data
    private Views.Overview overview;
    private long overviewAtMs;
    private List<Views.DimRegions> regions = List.of();
    private long regionsAtMs;
    private final Views.History[] history = new Views.History[3];
    private Views.Mods mods;
    private Views.Pins pins;
    private List<String> domains = List.of();
    private Views.Spikes spikes;
    private CompoundTag addons;
    private Views.Near near;
    private long nearAtMs;
    private final ArrayDeque<Views.Alert> newAlerts = new ArrayDeque<>();
    private String lastResult = "";
    private boolean lastResultOk;
    private String lastError = "";
    private long lastErrorMs;

    public InspectorModel(Sender sender) {
        this.sender = sender;
    }

    // ------------------------------------------------------------------ lifecycle

    /**
     * Join of a remote server. {@code serverAnnouncedChannel} is only a HINT (Forge handshake channel list): behind a
     * proxy that switches backends without a full reconnect the client keeps the channel list of the FIRST backend, so
     * the hello is always sent and the answer (welcome) decides. No answer within the timeout: NO_SERVER_CHANNEL when the
     * channel was not announced (ordinary server without the inspector), NO_ANSWER when it was.
     */
    public void onJoin(boolean serverAnnouncedChannel, long nowMs) {
        if (state == State.WAITING && helloSentMs != 0 && nowMs - helloSentMs < JOIN_DEDUPE_MS) return;
        reset();
        announced = serverAnnouncedChannel;
        autoRetries = 0;
        sendHello(nowMs);
    }

    private void sendHello(long nowMs) {
        CompoundTag h = new CompoundTag();
        h.putInt("protocol", Wire.PROTOCOL);
        h.putInt("minProtocol", Wire.PROTOCOL_MIN);
        h.putString("client", CLIENT_VERSION);
        h.putInt("rid", nextRid++);
        state = sender.send("hello", h) ? State.WAITING : State.NO_SERVER_CHANNEL;
        helloSentMs = nowMs;
    }

    /** Ask again (screen opened, or the periodic retry): only when no session is established and none is pending. */
    public void retryHello(long nowMs) {
        if (state == State.NO_ANSWER || state == State.NO_SERVER_CHANNEL) sendHello(nowMs);
    }

    public void onLeave() {
        reset();
        state = State.DISCONNECTED;
    }

    private void reset() {
        op = protocol = 0;
        canWrite = false;
        core = "";
        writes.clear();
        caps.clear(); settings=null; zeroSince=-1; waitingSince=-1; watch=false; activeSample=null;
        pending.clear();
        subscribed.clear();
        overview = null;
        regions = List.of();
        java.util.Arrays.fill(history, null);
        mods = null;
        pins = null;
        domains = List.of();
        spikes = null;
        addons = null;
        near = null;
        newAlerts.clear();
        lastResult = "";
        lastError = "";
    }

    /** Call regularly (client tick) for timeouts. */
    public void tick(long nowMs) {
        if (state == State.WAITING && nowMs - helloSentMs > HELLO_TIMEOUT_MS) {
            state = announced ? State.NO_ANSWER : State.NO_SERVER_CHANNEL;
        } else if ((state == State.NO_ANSWER || state == State.NO_SERVER_CHANNEL) && autoRetries < AUTO_RETRIES
                && nowMs - helloSentMs > AUTO_RETRY_MS) {
            // a proxy may have moved the player to another backend without a new login: ask a few more times
            autoRetries++;
            sendHello(nowMs);
        }
    }

    // ------------------------------------------------------------------ incoming

    /** One decoded S2C frame. */
    public void onFrame(String type, int schema, CompoundTag body, long nowMs) {
        int rid = body.contains("rid") ? body.getInt("rid") : -1;
        String what = pending.remove(rid);
        switch (type) {
            case "welcome" -> {
                protocol = body.getInt("protocol");
                op = body.getInt("op");
                if (body.contains("needView")) needView = body.getInt("needView");
                if (body.contains("needChange")) needChange = body.getInt("needChange");
                canWrite = body.getBoolean("canWrite");
                if (body.contains("core")) core = body.getString("core");
                caps.clear();
                caps.addAll(strings(body,"capabilities"));
                writes.clear();
                if (body.contains("writes")) {
                    writes.clear();
                    ListTag w = body.getList("writes", Tag.TAG_STRING);
                    for (int i = 0; i < w.size(); i++) writes.add(w.getString(i));
                }
                boolean view = body.getBoolean("canView");
                if (!view) {
                    state = State.NO_PERMISSION;
                    subscribed.clear();
                } else {
                    boolean regained = state == State.NO_PERMISSION;
                    state = State.READY;
                    if (regained) subscribed.clear();   // the server dropped them; ensureSubscribed re-sends
                }
            }
            case "error" -> {
                String code = body.getString("error");
                lastError = code + (what == null ? "" : " (" + what + ")");
                lastErrorMs = nowMs;
                if ("incompatible".equals(code)) {
                    serverMin = body.getInt("serverMin");
                    serverMax = body.getInt("serverMax");
                    state = State.INCOMPATIBLE;
                } else if ("permission".equals(code) && body.getInt("need") <= needView) {
                    op = body.getInt("have");
                    state = State.NO_PERMISSION;
                    subscribed.clear();
                } else if ("no_hello".equals(code)) {
                    state = State.WAITING;
                }
            }
            case "data" -> {
                if ("settings.list".equals(what) && what.equals(body.getString("what")) && supports(what))
                    settings=body.getCompound("d").copy();
                else onData(body.getString("what"), body.getCompound("d"), nowMs);
            }
            case "settingsResult" -> {
                if (what==null || !what.startsWith("settings.")) return;
                lastResultOk=body.getBoolean("ok");
                CompoundTag row=body.getList("results",Tag.TAG_COMPOUND).getCompound(0);
                lastResult=what+" "+row.getString("key")+" · "+(lastResultOk ?
                        "OK "+row.getString("effective")+(row.contains("pending")?" → "+row.getString("pending"):"")
                        : body.getString("error")+" "+body.getString("detail")+" "+row.getString("detail"));
                lastErrorMs=0;
                if (!"settings.validate".equals(what) || "conflict".equals(body.getString("error"))) listSettings();
            }
            case "alert" -> {
                if (newAlerts.size() < 16) newAlerts.add(Views.Alert.of(body));
            }
            case "result" -> {
                lastResultOk = body.getBoolean("ok");
                lastResult = body.getString("action") + " " + body.getString("target") + ": " + body.getString("reason")
                        + " (" + body.getString("old") + " -> " + body.getString("new") + ")";
                if ("pinSession.add".equals(body.getString("action")) || "pinSession.remove".equals(body.getString("action"))) {
                    request("pins", new CompoundTag());   // refresh the list after a change
                }
            }
            default -> { }   // unknown message type from a newer Core: ignored
        }
    }

    private void onData(String what, CompoundTag d, long nowMs) {
        if (d.contains("error", Tag.TAG_STRING) && !"overview".equals(what)) {
            lastError = what + ": " + d.getString("error");
            lastErrorMs = nowMs;
        }
        switch (what) {
            case "overview" -> { Views.Overview next=Views.overview(d);
                if (overview==null || next.time()==0 || overview.time()!=next.time()) {
                    if (next.tps()==0) {
                        if (zeroSince<0) zeroSince=nowMs;
                    } else {zeroSince=-1; if(next.tps()>0)activeSample=next;}
                    overview = next;
                    overviewAtMs = nowMs;
                } }
            case "regions" -> { regions = Views.regions(d); regionsAtMs = nowMs; }
            case "history" -> {
                Views.History h = Views.history(d);
                if (h.tier() >= 0 && h.tier() < history.length) history[h.tier()] = h;
            }
            case "mods" -> mods = Views.mods(d);
            case "pins" -> pins = Views.pins(d);
            case "domains" -> {
                List<String> l = new ArrayList<>();
                ListTag t = d.getList("lines", Tag.TAG_STRING);
                for (int i = 0; i < t.size(); i++) l.add(t.getString(i));
                domains = l;
            }
            case "spikes" -> spikes = Views.spikes(d);
            case "addons" -> addons = d;
            case "near" -> { near = Views.near(d); nearAtMs = nowMs; }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ outgoing

    /** Subscribe exactly to {@code topics} (sends only the difference). No-op unless READY. */
    public void ensureSubscribed(Set<String> topics) {
        if (state != State.READY) return;
        for (String t : new ArrayList<>(subscribed)) {
            if (!topics.contains(t)) {
                CompoundTag b = new CompoundTag();
                b.putString("topic", t);
                b.putInt("rid", nextRid++);
                sender.send("unsub", b);
                subscribed.remove(t);
            }
        }
        for (String t : topics) {
            if (subscribed.contains(t)) continue;
            CompoundTag b = new CompoundTag();
            b.putString("topic", t);
            b.putLong("periodMs", "regions".equals(t) ? 2000 : 1000);
            int rid = nextRid++;
            b.putInt("rid", rid);
            if (sender.send("sub", b)) {
                if ("overview".equals(t)) {waitingSince=System.currentTimeMillis();zeroSince=-1;}
                subscribed.add(t);
                pending.put(rid, "sub " + t);
            }
        }
    }

    /** One on-demand query; returns false when not READY or not sent. */
    public boolean request(String q, CompoundTag args) {
        if (state != State.READY) return false;
        CompoundTag b = args == null ? new CompoundTag() : args.copy();
        b.putString("q", q);
        int rid = nextRid++;
        b.putInt("rid", rid);
        boolean ok = sender.send("get", b);
        if (ok) pending.put(rid, q);
        return ok;
    }

    public boolean requestHistory(int tier) {
        CompoundTag a = new CompoundTag();
        a.putInt("tier", tier);
        a.putInt("max", 1440);
        return request("history", a);
    }

    public boolean requestNear(int radius) {
        CompoundTag a = new CompoundTag();
        a.putInt("radius", radius);
        return request("near", a);
    }

    /** The one write action (op 4 on the server; the button is shown only when {@link #canWrite()}). */
    public boolean pinSession(String namespace, boolean add) {
        if (state != State.READY || !canWrite) return false;
        CompoundTag b = new CompoundTag();
        b.putString("ns", namespace);
        b.putString("op", add ? "add" : "remove");
        int rid = nextRid++;
        b.putInt("rid", rid);
        boolean ok = sender.send("pinSession", b);
        if (ok) pending.put(rid, "pinSession");
        return ok;
    }

    // ------------------------------------------------------------------ getters

    private final Set<String> caps = new HashSet<>();
    public boolean watch;
    private long zeroSince=-1;
    private long waitingSince=-1;
    private Views.Overview activeSample;
    public Views.Overview lastActive() {return activeSample;}
    public long silence(long now){
        if (waitingSince>=0 && (overview==null || overviewAtMs<waitingSince)) return now-waitingSince;
        return overview==null ? 0 : overviewAgeMs(now);
    }
    public boolean interrupted(long now) {
        return state==State.READY && (silence(now)>3500 || zeroAge(now)>=3000);
    }
    public long zeroAge(long now) {return zeroSince<0 ? 0 : now-zeroSince;}
    private CompoundTag settings;
    public CompoundTag settings() { return settings; }
    public boolean supports(String key) { return state==State.READY && protocol>=2 && caps.contains(key); }
    public boolean may(String key) { return supports(key) && canWrite && op>=needChange && writes.contains(key); }

    public static List<String> strings(CompoundTag t,String key) {
        var values=t.getList(key,Tag.TAG_STRING);
        List<String> out=new ArrayList<>();
        for (int i=0;i<values.size();i++) out.add(values.getString(i));
        return out;
    }

    private boolean sendV2(String type,CompoundTag request) {
        if (!supports(type)) return false;
        int rid=nextRid++;
        request.putInt("rid",rid);
        if (!type.equals("settings.list")) request.putString("requestId",java.util.UUID.randomUUID().toString());
        if (!sender.send(type,request)) return false;
        pending.put(rid,type);
        return true;
    }
    public boolean listSettings() { return sendV2("settings.list",new CompoundTag()); }

    public void localError(String message) {
        lastError=message;lastErrorMs=System.currentTimeMillis();
    }

    public boolean change(String action, CompoundTag item, String value, String scope, long revision) {
        if (settings==null || settings.getLong("revision")!=revision || item.getBoolean("readOnly")
                || !strings(item,"modes").contains(scope) || !Set.of("session","persistent").contains(scope)) return false;
        String type="settings."+action;
        if (!Set.of("validate","apply","reset").contains(action) ||
                !(action.equals("validate") ? may("settings.apply") && supports(type) : may(type))) return false;
        CompoundTag b=new CompoundTag(), change=new CompoundTag();
        b.putLong("expectedRevision",revision);
        b.putString("scope",scope);
        change.putString("key",item.getString("key"));
        change.putLong("rev",item.getLong("rev"));
        if (!action.equals("reset")) change.putString("value",value);
        ListTag changes=new ListTag();
        changes.add(change);
        b.put("changes",changes);
        return sendV2(type,b);
    }

    public boolean pinPosition(String dim,int x,int y,int z,String type,boolean remove) {
        if (!may("pinPos")) return false;
        CompoundTag b=new CompoundTag();
        b.putString("dim",dim);
        b.putString("op",remove?"remove":"add");
        b.putString("expectType",type);
        b.putInt("x",x); b.putInt("y",y); b.putInt("z",z);
        return sendV2("pinPos",b);
    }

    public State state() { return state; }
    public int op() { return op; }
    public int needView() { return needView; }
    public int needChange() { return needChange; }
    public boolean canWrite() { return canWrite && writes.contains("pinSession"); }
    public int protocol() { return protocol; }
    public int serverMin() { return serverMin; }
    public int serverMax() { return serverMax; }
    public String core() { return core; }
    public Set<String> subscribed() { return Set.copyOf(subscribed); }
    public Views.Overview overview() { return overview; }
    public long overviewAgeMs(long nowMs) { return overview == null ? Long.MAX_VALUE : nowMs - overviewAtMs; }
    public List<Views.DimRegions> regions() { return regions; }
    public long regionsAgeMs(long nowMs) { return regionsAtMs == 0 ? Long.MAX_VALUE : nowMs - regionsAtMs; }
    public Views.History history(int tier) { return tier >= 0 && tier < history.length ? history[tier] : null; }
    public Views.Mods mods() { return mods; }
    public Views.Pins pins() { return pins; }
    public List<String> domains() { return domains; }
    public Views.Spikes spikes() { return spikes; }
    public CompoundTag addons() { return addons; }
    public Views.Near near() { return near; }
    public long nearAgeMs(long nowMs) { return near == null ? Long.MAX_VALUE : nowMs - nearAtMs; }
    public Views.Alert pollNewAlert() { return newAlerts.poll(); }
    public String lastResult() { return lastResult; }
    public boolean lastResultOk() { return lastResultOk; }
    public String lastError(long nowMs) { return nowMs - lastErrorMs < 10_000 ? lastError : ""; }
}
