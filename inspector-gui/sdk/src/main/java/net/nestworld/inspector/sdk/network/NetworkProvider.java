package net.nestworld.inspector.sdk.network;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import net.nestworld.inspector.sdk.SdkVersion;
import net.nestworld.inspector.sdk.commands.CommandCatalog;
import net.nestworld.inspector.sdk.commands.CommandDoc;
import net.nestworld.inspector.sdk.commands.CommandDocs;
import net.nestworld.inspector.sdk.commands.CommandForms;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.internal.ConfirmationTokens;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.CommandSender;
import net.nestworld.inspector.sdk.spi.CommandTreeSource;
import net.nestworld.inspector.sdk.spi.InspectorProvider;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;
import net.nestworld.inspector.sdk.spi.Transport;

/**
 * Data source backed by a NestWorld Core over the EXISTING Inspector protocol (v1 + v2: overview, regions, history,
 * mods/types cost, pins, alerts, settings, pinSession, pinPos, near/lookAt). Everything the Core does not serve yet
 * answers UNAVAILABLE with the reason — never demo data. Permissions are enforced by the server per request; this
 * class only mirrors the server's answer.
 *
 * <p>Lifecycle (driven by the client mod, or by a tool): {@link #onJoin} → hello → welcome (READY / DENIED /
 * INCOMPATIBLE) or no answer (NO_INSPECTOR); {@link #onLeave}, {@link #onWorldChange}; a de-op / op change arrives as
 * an unsolicited welcome or permission error → new epoch (old data dropped).
 *
 * <p>Threading: one daemon worker thread "NestWorld-Inspector-SDK" owns all state, decodes frames and completes
 * futures; transport callbacks and public methods only enqueue. Nothing blocks the caller.
 */
public final class NetworkProvider implements InspectorProvider {
    /** Construction options. */
    public static final class Options {
        public String clientName = "nestworld-inspector-sdk/" + SdkVersion.VERSION;
        public long timeoutMillis = 10_000;
        public long helloTimeoutMillis = 10_000;
        public CommandTreeSource commandTree;
        public CommandSender commandSender;
        public CommandDocs docs = CommandDocs.empty();
        /** INS-014 / INS-021 level 2: server knowledge packs (null = built-in help only). Since SDK 0.2.0. */
        public net.nestworld.inspector.sdk.spi.KnowledgeSync knowledgeSync;
        /** Cache for synced knowledge files (null = 32 MiB in memory). Since SDK 0.2.0. */
        public net.nestworld.inspector.sdk.spi.ByteCache knowledgeCache;
        /** INS-021: server-side suggestions as the player (null = local suggestions only). Since SDK 0.2.0. */
        public net.nestworld.inspector.sdk.spi.SuggestionSource suggestionSource;
        public LongSupplier clock = System::currentTimeMillis;
        /** Max protocol to offer (tests may force 1 to check v1 behaviour). */
        public int protocolMax = SdkVersion.PROTOCOL_MAX;
    }

    private static final int RID_BASE = 1 << 20;

    private final Transport transport;
    private final Options opt;
    private final ScheduledExecutorService exec;
    private final CopyOnWriteArrayList<Consumer<ConnectionState>> sessionListeners = new CopyOnWriteArrayList<>();
    private final ConfirmationTokens tokens = new ConfirmationTokens(60_000);
    /** Built-in help (offline) + server packs; also the merged command docs (bundled Core + level-2 metadata). */
    private final net.nestworld.inspector.sdk.knowledge.KnowledgeStore knowledge;

    // ---- state owned by the worker thread
    private ConnectionState.Status status = ConnectionState.Status.DISCONNECTED;
    private volatile ConnectionState snapshot = new ConnectionState(ConnectionState.Status.DISCONNECTED, 1, "", "", "not joined");
    private final java.util.concurrent.atomic.AtomicLong epochCounter = new java.util.concurrent.atomic.AtomicLong(1);
    private String server = "", world = "";
    private boolean announced;
    private int nextRid = RID_BASE, protocol, op = -1;
    private String core = "", playerName = "";
    private Set<String> caps = Set.of(), writes = Set.of();
    private ScheduledFuture<?> helloTimeout;
    private final Map<Integer, Pending> pending = new HashMap<>();
    private final List<Runnable> waitingForWelcome = new ArrayList<>();
    private final Map<String, Topic> topics = new HashMap<>();
    private final List<NetSub<?>> subs = new ArrayList<>();
    private volatile boolean closed;

    // ---- protocol v3 state (worker thread)
    private boolean v3;
    private AccessProfile v3Access;
    private Map<String, SectionInfo> catalog = Map.of();
    private Map<String, Long> v3Limits = Map.of();
    private final Map<String, V3Stream> streams = new HashMap<>();      // section|args -> stream
    private final Map<Integer, V3Stream> streamsBySid = new HashMap<>();
    private final Map<Integer, V3Stream> streamsByRid = new HashMap<>();
    /** INS-024: last map answers, for deltas; dropped on every session or access change. */
    private final WorldMapping.MapStore mapStore = new WorldMapping.MapStore();

    /** One v3 server stream; the state is the materialised section payload (snap + deltas). */
    private static final class V3Stream {
        final String sec, key;
        final Map<String, Object> args;
        int sid, subRid;
        long rev;
        Map<String, Object> state;
        boolean resyncing, ended, denied;
        InspectorError lastError;

        V3Stream(String sec, Map<String, Object> args, String key) {
            this.sec = sec;
            this.args = args;
            this.key = key;
        }
    }

    private record Pending(String what, Function<Frames.Frame, Result<?>> handler, CompletableFuture<Result<?>> future, ScheduledFuture<?> timeout,
                           boolean write) {}

    private static final class Topic {
        Map<String, Object> last;
        long lastAt;
        boolean onServer;
        final List<Consumer<Map<String, Object>>> waiters = new ArrayList<>();
    }

    private final class NetSub<T> implements Subscription {
        final Request<T> req;
        final Consumer<Result<T>> listener;
        volatile boolean closedSub;

        NetSub(Request<T> req, Consumer<Result<T>> l) {
            this.req = req;
            this.listener = l;
        }

        void emit(Result<T> r) { if (!closedSub && !closed) listener.accept(r); }

        @Override
        public void close() {
            if (closedSub) return;
            closedSub = true;
            exec.execute(() -> { subs.remove(this); releaseTopics(); releaseStreams(); });
        }

        @Override
        public boolean isClosed() { return closedSub; }
    }

    public NetworkProvider(Transport transport, Options options) {
        this.transport = transport;
        this.opt = options == null ? new Options() : options;
        this.knowledge = new net.nestworld.inspector.sdk.knowledge.KnowledgeStore(opt.knowledgeCache, opt.docs);
        var builtIn = net.nestworld.inspector.sdk.knowledge.KnowledgeStore.builtInCorePack();
        if (builtIn.ok()) knowledge.addBuiltIn(builtIn.pack());
        this.exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "NestWorld-Inspector-SDK");
            t.setDaemon(true);
            return t;
        });
        transport.setReceiver(bytes -> { if (!closed) exec.execute(() -> onBytes(bytes)); });
        // pushes stop if another client of the same player session (e.g. the legacy screen) unsubscribed the topic, or a
        // push was lost: re-subscribe a wanted topic that has been silent for 3 periods (bounded: 1 sub per topic per s)
        exec.scheduleWithFixedDelay(() -> {
            if (status != ConnectionState.Status.READY) return;
            long now = now();
            for (Map.Entry<String, Topic> e : topics.entrySet()) {
                Topic t = e.getValue();
                long period = "regions".equals(e.getKey()) ? 2000 : 1000;
                if (t.onServer && t.lastAt > 0 && now - t.lastAt > 3 * period && wanted(e.getKey())) {
                    t.onServer = false;
                    ensureTopic(e.getKey(), null);
                }
            }
        }, 1, 1, TimeUnit.SECONDS);
        if (opt.knowledgeSync != null) {
            opt.knowledgeSync.onIndexChange(idx -> exec.execute(() -> {
                if (status == ConnectionState.Status.READY) knowledge.apply(idx, opt.knowledgeSync);
            }));
        }
        if (opt.commandTree != null) {
            opt.commandTree.onChange(t -> exec.execute(() -> {
                for (NetSub<?> s : List.copyOf(subs)) if (s.req instanceof Request.Tree) emitTree(s, t);
            }));
        }
    }

    @SuppressWarnings("unchecked")
    private <T> void emitTree(NetSub<T> s, CommandTree t) { s.emit((Result<T>) Result.available(t, now(), t.revision(), Source.CLIENT)); }

    private long now() { return opt.clock.getAsLong(); }

    // ------------------------------------------------------------------ lifecycle (any thread)

    /** The player joined a server. {@code channelAnnounced}: the server listed nestworld:inspect in the handshake (a hint). */
    public void onJoin(String serverId, String worldId, boolean channelAnnounced) {
        long e = bumpNow(ConnectionState.Status.CONNECTING, serverId, worldId, "joining");
        exec.execute(() -> {
            resetSession("joined", e);
            server = serverId == null ? "" : serverId;
            world = worldId == null ? "" : worldId;
            announced = channelAnnounced;
            sendHello();
        });
    }

    public void onLeave() {
        long e = bumpNow(ConnectionState.Status.DISCONNECTED, "", "", "left");
        exec.execute(() -> {
            resetSession("left", e);
            setStatus(ConnectionState.Status.DISCONNECTED, "not joined");
        });
    }

    public void onWorldChange(String worldId) {
        ConnectionState c = snapshot;
        long e = bumpNow(c.status(), c.server(), worldId, "world changed");
        exec.execute(() -> {
            world = worldId == null ? "" : worldId;
            announceEpoch("world changed", e);
        });
    }

    /** Bumps the epoch on the CALLER's thread, so a request issued right after this call belongs to the new session. */
    private long bumpNow(ConnectionState.Status st, String srv, String w, String detail) {
        long e = epochCounter.incrementAndGet();
        snapshot = new ConnectionState(st, e, srv == null ? "" : srv, w == null ? "" : w, detail);
        return e;
    }

    private void resetSession(String why, long newEpoch) {
        for (Pending p : pending.values()) {
            if (p.timeout != null) p.timeout.cancel(false);
            p.future.complete(Result.error(InspectorError.of(ErrorCode.STALE_SESSION, "session " + why), Source.SERVER));
        }
        pending.clear();
        for (Topic t : topics.values()) {
            t.last = null;
            t.onServer = false;
        }
        protocol = 0;
        op = -1;
        knowledge.clearServer();
        v3 = false;
        v3Access = null;
        catalog = Map.of();
        v3Limits = Map.of();
        streams.clear();
        streamsBySid.clear();
        streamsByRid.clear();
        mapStore.clear();
        partCache.clear();
        caps = Set.of();
        writes = Set.of();
        core = "";
        if (helloTimeout != null) helloTimeout.cancel(false);
        announceEpoch(why, newEpoch);
    }

    private void announceEpoch(String why, long e) {
        for (Topic t : topics.values()) t.last = null;
        if (snapshot.epoch() <= e) publishSnapshot(why);
        ConnectionState s = snapshot;
        for (Consumer<ConnectionState> l : sessionListeners) l.accept(s);
    }

    private void newEpoch(String why) {
        long e = epochCounter.incrementAndGet();
        for (Topic t : topics.values()) t.last = null;
        snapshot = new ConnectionState(status, e, server, world, why);
        ConnectionState s = snapshot;
        for (Consumer<ConnectionState> l : sessionListeners) l.accept(s);
    }

    private void setStatus(ConnectionState.Status st, String detail) {
        status = st;
        publishSnapshot(detail);
    }

    private void publishSnapshot(String detail) { snapshot = new ConnectionState(status, epochCounter.get(), server, world, detail); }

    private void sendHello() {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("protocol", opt.protocolMax);
        h.put("minProtocol", SdkVersion.PROTOCOL_MIN);
        h.put("client", opt.clientName);
        h.put("rid", nextRid++);
        boolean sent = send("hello", h);
        setStatus(ConnectionState.Status.CONNECTING, sent ? "hello sent" : "channel not available");
        if (helloTimeout != null) helloTimeout.cancel(false);
        helloTimeout = exec.schedule(() -> {
            if (status == ConnectionState.Status.CONNECTING) {
                setStatus(ConnectionState.Status.NO_INSPECTOR, announced ? "server announced the channel but did not answer" : "server has no NestWorld Inspector");
                flushWaiting();
            }
        }, opt.helloTimeoutMillis, TimeUnit.MILLISECONDS);
    }

    private boolean send(String type, Map<String, Object> body) {
        try {
            return transport.send(Frames.encode(type, Frames.SCHEMA, body, Frames.MAX_C2S_BYTES));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ incoming (worker)

    private void onBytes(byte[] bytes) {
        Frames.Frame f;
        try {
            f = Frames.decode(bytes, Frames.MAX_S2C_NBT);
        } catch (IOException e) {
            return;   // malformed frame from the server: dropped (counted by nobody; the Core never sends those)
        }
        Map<String, Object> b = f.body();
        int rid = Nbt.i(b, "rid", -1);
        switch (f.type()) {
            case "v3.welcome" -> onWelcomeV3(b);
            case "v3.res", "v3.preview", "v3.result" -> { if (!onStreamRes(rid, b)) complete(rid, f); }
            case "v3.err" -> onErrV3(rid, b);
            case "v3.snap", "v3.delta" -> onStreamFrame(f.type(), b);
            case "v3.end" -> onStreamEnd(b);
            case "v3.access" -> onAccessV3(b);
            case "welcome" -> { if (!v3) onWelcome(b); }      // in v3 mode a legacy welcome belongs to the legacy screen
            case "error" -> {
                String code = Nbt.str(b, "error");
                if (v3 && rid < 0) return;                    // legacy push errors are for the legacy screen
                if ("incompatible".equals(code) && (status == ConnectionState.Status.CONNECTING)) {
                    setStatus(ConnectionState.Status.INCOMPATIBLE, "server protocol " + Nbt.i(b, "serverMin", 0) + ".." + Nbt.i(b, "serverMax", 0));
                    flushWaiting();
                    return;
                }
                if ("permission".equals(code) && rid < 0) {   // pushes stopped after a de-op
                    lostView(Nbt.i(b, "have", -1));
                    return;
                }
                if ("no_hello".equals(code)) {
                    sendHello();
                }
                Pending p = pending.remove(rid);
                if (p != null) {
                    if (p.timeout != null) p.timeout.cancel(false);
                    Map<String, String> det = new LinkedHashMap<>();
                    det.put("serverError", code);
                    if (Nbt.has(b, "need")) det.put("need", Integer.toString(Nbt.i(b, "need", -1)));
                    if (Nbt.has(b, "have")) det.put("have", Integer.toString(Nbt.i(b, "have", -1)));
                    InspectorError err = InspectorError.of(NetworkMapping.errorCode(code), "server: " + code, det);
                    p.future.complete("permission".equals(code) ? Result.denied(err, Source.SERVER) : Result.error(err, Source.SERVER));
                    if ("permission".equals(code) && p.what.startsWith("sub ")) failTopicWaiters(p.what.substring(4), err);
                }
            }
            case "data" -> {
                String what = Nbt.str(b, "what");
                Map<String, Object> d = Nbt.compound(b, "d");
                if (rid < 0) {
                    onPush(what, d);
                    return;
                }
                complete(rid, f);
            }
            case "settingsResult", "result" -> complete(rid, f);
            case "alert" -> { /* alerts also arrive in overview.alerts; nothing else to do in P0 */ }
            default -> { /* unknown message type from a newer Core: ignored */ }
        }
    }

    private void complete(int rid, Frames.Frame f) {
        Pending p = pending.remove(rid);
        if (p == null) return;   // cancelled, timed out or from an older session
        if (p.timeout != null) p.timeout.cancel(false);
        Result<?> r;
        try {
            r = p.handler.apply(f);
        } catch (MappedError e) {
            r = e.result;
        } catch (RuntimeException e) {
            r = Result.error(InspectorError.of(ErrorCode.MALFORMED, "cannot map " + p.what + ": " + e), Source.SERVER);
        }
        p.future.complete(r);
    }

    private void onWelcome(Map<String, Object> b) {
        if (helloTimeout != null) helloTimeout.cancel(false);
        int newOp = Nbt.i(b, "op", -1);
        boolean view = Nbt.bool(b, "canView");
        boolean changed = status == ConnectionState.Status.READY || status == ConnectionState.Status.DENIED;
        changed = changed && (newOp != op || view != (status == ConnectionState.Status.READY));
        protocol = Nbt.i(b, "protocol", 1);
        op = newOp;
        if (Nbt.has(b, "core")) core = Nbt.str(b, "core");
        Set<String> c = new HashSet<>(Nbt.strings(b, "capabilities"));
        for (String q : Nbt.strings(b, "queries")) c.add("get." + q);
        for (String t : Nbt.strings(b, "topics")) c.add("sub." + t);
        caps = Set.copyOf(c);
        writes = Set.copyOf(Nbt.strings(b, "writes"));
        if (changed) {
            for (Topic t : topics.values()) t.onServer = false;
            newEpoch("permissions changed (op " + op + ")");
        }
        setStatus(view ? ConnectionState.Status.READY : ConnectionState.Status.DENIED, "protocol " + protocol + ", op " + op);
        if (view) resubscribeTopics();
        if (view && knowledgeSync() != null) knowledge.sync(knowledgeSync());   // only changed files are fetched
        flushWaiting();
        for (NetSub<?> s : List.copyOf(subs)) if (s.req instanceof Request.Access) emitAccess(s);
        if (!view) for (NetSub<?> s : List.copyOf(subs)) emitDenied(s);
    }

    private void lostView(int have) {
        op = have;
        for (Topic t : topics.values()) t.onServer = false;
        newEpoch("view permission lost");
        setStatus(ConnectionState.Status.DENIED, "op " + have);
        for (NetSub<?> s : List.copyOf(subs)) {
            if (s.req instanceof Request.Access) emitAccess(s); else emitDenied(s);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> void emitDenied(NetSub<T> s) {
        if (s.req instanceof Request.Tree || s.req instanceof Request.Access) return;
        s.emit((Result<T>) Result.denied(InspectorError.of(ErrorCode.PERMISSION, "server: view permission (op 2) required"), Source.SERVER));
    }

    @SuppressWarnings("unchecked")
    private <T> void emitAccess(NetSub<T> s) { s.emit((Result<T>) Result.available(access(), now(), epochCounter.get(), Source.SERVER)); }

    private void flushWaiting() {
        List<Runnable> w = new ArrayList<>(waitingForWelcome);
        waitingForWelcome.clear();
        for (Runnable r : w) r.run();
    }

    // ------------------------------------------------------------------ topics (overview / regions)

    private void onPush(String topic, Map<String, Object> d) {
        Topic t = topics.get(topic);
        if (t == null) return;
        t.last = d;
        t.lastAt = now();
        List<Consumer<Map<String, Object>>> w = new ArrayList<>(t.waiters);
        t.waiters.clear();
        for (Consumer<Map<String, Object>> c : w) c.accept(d);
        for (NetSub<?> s : List.copyOf(subs)) {
            if (topic.equals(topicOf(s.req))) pushTo(s, d);
        }
        releaseTopics();
    }

    private static String topicOf(Request<?> r) {
        if (r instanceof Request.Overview || r instanceof Request.ActiveIssues) return "overview";
        if (r instanceof Request.RegionList) return "regions";
        return null;
    }

    @SuppressWarnings("unchecked")
    private <T> void pushTo(NetSub<T> s, Map<String, Object> d) {
        Result<?> r = mapTopic(s.req, d);
        s.emit((Result<T>) r);
    }

    private Result<?> mapTopic(Request<?> req, Map<String, Object> d) {
        long t = now();
        if (req instanceof Request.Overview) return Result.available(NetworkMapping.overview(d, true), t, Nbt.l(d, "tick", -1), Source.SERVER);
        if (req instanceof Request.ActiveIssues) {
            return Result.available(NetworkMapping.issues(NetworkMapping.alerts(Nbt.compounds(d, "alerts"))), t, -1, Source.SERVER);
        }
        if (req instanceof Request.RegionList rl) return Result.available(regionPage(NetworkMapping.regions(d), rl.query()), t, -1, Source.SERVER);
        return Result.unavailable("not a topic", Source.SERVER);
    }

    private void ensureTopic(String name, String rid) {
        Topic t = topics.computeIfAbsent(name, k -> new Topic());
        if (t.onServer || status != ConnectionState.Status.READY) return;
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("topic", name);
        b.put("periodMs", "regions".equals(name) ? 2000L : 1000L);
        int r = nextRid++;
        b.put("rid", r);
        if (send("sub", b)) {
            t.onServer = true;
            // the server answers a sub only with pushes (rid -1) or an error with this rid: keep the rid briefly for the error
            CompletableFuture<Result<?>> f = new CompletableFuture<>();
            ScheduledFuture<?> forget = exec.schedule(() -> { pending.remove(r); }, opt.timeoutMillis, TimeUnit.MILLISECONDS);
            pending.put(r, new Pending("sub " + name, fr -> Result.unavailable("unexpected", Source.SERVER), f, forget, false));
        }
    }

    private void resubscribeTopics() {
        for (Map.Entry<String, Topic> e : topics.entrySet()) {
            e.getValue().onServer = false;
            if (wanted(e.getKey())) ensureTopic(e.getKey(), null);
        }
    }

    private boolean wanted(String topic) {
        Topic t = topics.get(topic);
        if (t != null && !t.waiters.isEmpty()) return true;
        for (NetSub<?> s : subs) if (topic.equals(topicOf(s.req))) return true;
        return false;
    }

    /** Unsubscribes server topics nobody needs anymore (bounded server work). */
    private void releaseTopics() {
        for (Map.Entry<String, Topic> e : topics.entrySet()) {
            if (e.getValue().onServer && !wanted(e.getKey())) {
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("topic", e.getKey());
                b.put("rid", nextRid++);
                send("unsub", b);
                e.getValue().onServer = false;
            }
        }
    }

    private void failTopicWaiters(String topic, InspectorError err) {
        Topic t = topics.get(topic);
        if (t == null) return;
        t.onServer = false;
        List<Consumer<Map<String, Object>>> w = new ArrayList<>(t.waiters);
        t.waiters.clear();
        for (Consumer<Map<String, Object>> c : w) c.accept(null);
    }

    // ------------------------------------------------------------------ InspectorProvider

    @Override
    public ProviderInfo info() {
        return new ProviderInfo(ProviderInfo.Kind.NETWORK, false, SdkVersion.VERSION, core, protocol, caps);
    }

    @Override
    public ConnectionState connection() { return snapshot; }

    @Override
    public void addSessionListener(Consumer<ConnectionState> listener) { sessionListeners.add(listener); }

    @Override
    public void close() {
        closed = true;
        exec.execute(() -> {
            for (Pending p : pending.values()) p.future.complete(Result.error(InspectorError.of(ErrorCode.DISCONNECTED, "closed"), Source.SERVER));
            pending.clear();
            releaseTopicsAll();
        });
        exec.shutdown();
    }

    private void releaseTopicsAll() {
        subs.clear();
        for (Topic t : topics.values()) t.waiters.clear();
        releaseTopics();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> CompletableFuture<Result<T>> request(Request<T> request) {
        CompletableFuture<Result<?>> f = new CompletableFuture<>();
        if (closed) {
            f.complete(Result.error(InspectorError.of(ErrorCode.DISCONNECTED, "provider closed"), Source.SERVER));
        } else {
            exec.execute(() -> handle(request, f));
        }
        CompletableFuture<Result<T>> out = new CompletableFuture<>();
        f.whenComplete((r, t) -> {
            if (t != null) out.completeExceptionally(t); else out.complete((Result<T>) r);
        });
        out.whenComplete((r, t) -> { if (out.isCancelled()) f.cancel(false); });
        return out;
    }

    @Override
    public <T> Subscription subscribe(Request<T> request, Consumer<Result<T>> listener) {
        NetSub<T> s = new NetSub<>(request, listener);
        exec.execute(() -> {
            if (s.closedSub) return;
            if (request instanceof Request.Access) {
                subs.add(s);
                if (status == ConnectionState.Status.READY || status == ConnectionState.Status.DENIED) emitAccess(s);
                return;
            }
            if (request instanceof Request.Tree) {
                subs.add(s);
                CommandTree t = opt.commandTree == null ? null : opt.commandTree.current();
                if (t != null) emitTree(s, t);
                else s.emit(Result.unavailable(opt.commandTree == null ? "no command tree source" : "no tree synced yet", Source.CLIENT));
                return;
            }
            if (status == ConnectionState.Status.CONNECTING) {
                waitingForWelcome.add(() -> { if (!s.closedSub) subscribeNow(s); });
                return;
            }
            subscribeNow(s);
        });
        return s;
    }

    /** Worker: subscription once the protocol is known. */
    private <T> void subscribeNow(NetSub<T> s) {
        Request<T> request = s.req;
        {
            if (v3) {
                List<String> secs = v3Sections(request);
                if (secs == null) {
                    s.emit(Result.unavailable("subscription not served for " + request.name(), Source.SERVER));
                    return;
                }
                subs.add(s);
                ensureStreams(s);
                return;
            }
            String topic = topicOf(request);
            if (topic == null) {
                s.emit(Result.unavailable("subscription not served for " + request.name() + " (protocol has no push for it)", Source.SERVER));
                return;
            }
            subs.add(s);
            whenReady(() -> {
                if (s.closedSub) return;
                if (status != ConnectionState.Status.READY) { emitNotReady(s); return; }
                Topic t = topics.computeIfAbsent(topic, k -> new Topic());
                if (t.last != null) pushTo(s, t.last);
                ensureTopic(topic, null);
            });
        }
    }

    private <T> void emitNotReady(NetSub<T> s) { s.emit(notReady()); }

    private <T> Result<T> notReady() {
        return switch (status) {
            case DENIED -> Result.denied(InspectorError.of(ErrorCode.PERMISSION, "server: view permission (op 2) required",
                    Map.of("need", "2", "have", Integer.toString(op))), Source.SERVER);
            case NO_INSPECTOR -> Result.unavailable("server has no NestWorld Inspector", Source.SERVER);
            case INCOMPATIBLE -> Result.error(InspectorError.of(ErrorCode.INCOMPATIBLE, snapshot.detail()), Source.SERVER);
            default -> Result.error(InspectorError.of(ErrorCode.DISCONNECTED, "not connected to a server"), Source.SERVER);
        };
    }

    private void whenReady(Runnable r) {
        if (status == ConnectionState.Status.CONNECTING) waitingForWelcome.add(r); else r.run();
    }

    // ------------------------------------------------------------------ request dispatch (worker)

    private void handle(Request<?> req, CompletableFuture<Result<?>> f) {
        if (f.isDone()) return;
        // client-side sections first: they work on any server (also without the Inspector)
        if (req instanceof Request.Suggestions sg && opt.suggestionSource != null && opt.commandTree != null && opt.commandTree.current() != null) {
            // the game's own completion path (server suggestions as the player); local suggestions if it fails
            CommandTree tree = opt.commandTree.current();
            String in = sg.input().startsWith("/") ? sg.input().substring(1) : sg.input();
            int cur = Math.max(0, Math.min(in.length(), sg.cursor() - (sg.input().startsWith("/") ? 1 : 0)));
            opt.suggestionSource.suggest(in, cur).orTimeout(Math.max(1000, opt.timeoutMillis), TimeUnit.MILLISECONDS)
                    .whenComplete((l, x) -> exec.execute(() -> {
                        int off = sg.input().startsWith("/") ? 1 : 0;
                        List<net.nestworld.inspector.sdk.model.Suggestion> out = new ArrayList<>();
                        if (x == null && l != null) for (var su : l) out.add(new net.nestworld.inspector.sdk.model.Suggestion(su.start() + off, su.text(), su.tooltip()));
                        f.complete(x == null && l != null ? Result.available(out, now(), tree.revision(), Source.SERVER) : commands(req));
                    }));
            return;
        }
        if (req instanceof Request.Tree || req instanceof Request.CommandSearch || req instanceof Request.Suggestions
                || req instanceof Request.Form || req instanceof Request.CommandPreview || req instanceof Request.CommandRun) {
            f.complete(commands(req));
            return;
        }
        if (req instanceof Request.ArticleOf || req instanceof Request.ArticleSearch || req instanceof Request.Image
                || req instanceof Request.ArticleCategories) {
            knowledgeRequest(req, f);
            return;
        }
        whenReady(() -> serverRequest(req, f));
    }

    private void serverRequest(Request<?> req, CompletableFuture<Result<?>> f) {
        if (f.isDone()) return;
        if (v3) {
            v3Request(req, f);
            return;
        }
        if (req instanceof Request.Limits || req instanceof Request.Sections || req instanceof Request.Metrics || req instanceof Request.PublicStatusOf
                || req instanceof Request.SettingsHistory || req instanceof Request.Section || req instanceof Request.MapArea
                || req instanceof Request.ObjectOf || req instanceof Request.ObjectsAt || req instanceof Request.Tasks) {
            f.complete(Result.unavailable(status == ConnectionState.Status.READY || status == ConnectionState.Status.DENIED
                    ? "server protocol " + protocol + " (needs protocol v3, Core with Inspector 2.1)" : "not connected", Source.SERVER));
            return;
        }
        if (req instanceof Request.Access) {
            if (status == ConnectionState.Status.READY || status == ConnectionState.Status.DENIED) f.complete(Result.available(access(), now(), epochCounter.get(), Source.SERVER));
            else f.complete(notReady());
            return;
        }
        if (req instanceof Request.Actions) {
            f.complete(Result.available(actions(), now(), epochCounter.get(), Source.SERVER));
            return;
        }
        if (req instanceof Request.ActionPreviewOf ap) {
            f.complete(actionPreview(ap.actionId(), ap.parameters()));
            return;
        }
        if (status != ConnectionState.Status.READY) {
            f.complete(notReady());
            return;
        }
        if (req instanceof Request.Overview || req instanceof Request.ActiveIssues || req instanceof Request.RegionList
                || req instanceof Request.RegionDetailsOf) {
            String topic = req instanceof Request.Overview || req instanceof Request.ActiveIssues ? "overview" : "regions";
            Topic t = topics.computeIfAbsent(topic, k -> new Topic());
            long maxAge = "regions".equals(topic) ? 2500 : 1500;
            if (t.last != null && now() - t.lastAt <= maxAge && t.onServer) {
                f.complete(fromTopic(req, t.last));
                return;
            }
            ScheduledFuture<?> to = exec.schedule(() -> f.complete(Result.error(InspectorError.of(ErrorCode.TIMEOUT, "no " + topic + " push"), Source.SERVER)),
                    opt.timeoutMillis, TimeUnit.MILLISECONDS);
            t.waiters.add(d -> {
                to.cancel(false);
                if (d == null) f.complete(Result.denied(InspectorError.of(ErrorCode.PERMISSION, "server refused " + topic), Source.SERVER));
                else f.complete(fromTopic(req, d));
            });
            ensureTopic(topic, null);
            return;
        }
        if (req instanceof Request.History h) {
            get("history", Map.of("tier", h.tier(), "max", 1440), f, fr -> data(fr, NetworkMapping::history));
            return;
        }
        if (req instanceof Request.Pins) {
            get("pins", Map.of(), f, fr -> data(fr, NetworkMapping::pins));
            return;
        }
        if (req instanceof Request.MachineTop mt) {
            machineTop(mt.query(), f);
            return;
        }
        if (req instanceof Request.LookAt la) {
            if (!caps.contains("lookAt")) { f.complete(Result.unavailable("server protocol " + protocol + " has no lookAt (Core ≥ 621 with protocol v2)", Source.SERVER)); return; }
            Map<String, Object> a = new LinkedHashMap<>();
            if (la.dimension() != null) a.put("pos", new int[] {la.x(), la.y(), la.z()});
            a.put("dist", Math.max(1, Math.min(64, la.maxDistance())));
            get("lookAt", a, f, fr -> data(fr, NetworkMapping::lookAt));
            return;
        }
        if (req instanceof Request.SettingsList sl) {
            if (!caps.contains("settings.list")) { f.complete(Result.unavailable("server has no settings API (protocol v2)", Source.SERVER)); return; }
            Map<String, Object> b = new LinkedHashMap<>();
            if (sl.section() != null) b.put("section", sl.section());
            call("settings.list", b, f, fr -> data(fr, NetworkMapping::settings), false);
            return;
        }
        if (req instanceof Request.SettingsWrite sw) {
            settingsWrite(sw, f);
            return;
        }
        if (req instanceof Request.ActionRun ar) {
            actionRun(ar, f);
            return;
        }
        f.complete(Result.unavailable("not served by the server in this protocol: " + req.name(), Source.SERVER));
    }

    private Result<?> fromTopic(Request<?> req, Map<String, Object> d) {
        if (req instanceof Request.RegionDetailsOf rd) {
            for (RegionSummary r : NetworkMapping.regions(d)) {
                if (r.regionId().equals(rd.id())) {
                    Map<String, String> unav = new LinkedHashMap<>();
                    unav.put("counters", "per-region round counters are not served yet (INS-009, P1)");
                    unav.put("players", "players per region: use the overview player list (region field)");
                    unav.put("neighbours", "not served yet (INS-009, P1)");
                    unav.put("executor", "thread name not served yet (INS-009, P1)");
                    return Result.available(new RegionDetails(r, r.freeRunning() ? "FREE_RUNNING" : "REGION", "", List.of(), Map.of(), List.of(), unav),
                            now(), -1, Source.SERVER);
                }
            }
            return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no region " + rd.id()), Source.SERVER);
        }
        return mapTopic(req, d);
    }

    private Result<?> data(Frames.Frame fr, Function<Map<String, Object>, ?> mapper) {
        Map<String, Object> d = Nbt.compound(fr.body(), "d");
        if (Nbt.has(d, "error")) {
            return Result.error(InspectorError.of(ErrorCode.SERVER_ERROR, "server: " + Nbt.str(d, "error"), Map.of("serverError", Nbt.str(d, "error"))), Source.SERVER);
        }
        return Result.available(mapper.apply(d), now(), -1, Source.SERVER);
    }

    private void get(String q, Map<String, Object> args, CompletableFuture<Result<?>> f, Function<Frames.Frame, Result<?>> h) {
        Map<String, Object> b = new LinkedHashMap<>(args);
        b.put("q", q);
        call("get", b, f, h, false);
    }

    private void call(String type, Map<String, Object> body, CompletableFuture<Result<?>> f, Function<Frames.Frame, Result<?>> h, boolean write) {
        int rid = nextRid++;
        Map<String, Object> b = new LinkedHashMap<>(body);
        b.put("rid", rid);
        if (!send(type, b)) {
            f.complete(Result.error(InspectorError.of(ErrorCode.DISCONNECTED, "cannot send"), Source.SERVER));
            return;
        }
        ScheduledFuture<?> to = exec.schedule(() -> {
            Pending p = pending.remove(rid);
            if (p != null) {
                p.future.complete(Result.error(InspectorError.of(ErrorCode.TIMEOUT, write ? "no answer: the outcome on the server is UNKNOWN; retry with the SAME requestId"
                        : "no answer within " + opt.timeoutMillis + " ms"), Source.SERVER));
            }
        }, opt.timeoutMillis, TimeUnit.MILLISECONDS);
        pending.put(rid, new Pending(type.equals("get") ? String.valueOf(body.get("q")) : type, h, f, to, write));
        f.whenComplete((r, t) -> {
            if (f.isCancelled()) exec.execute(() -> {
                Pending p = pending.remove(rid);
                if (p != null && p.timeout != null) p.timeout.cancel(false);
                if (p != null && v3 && "v3.q".equals(type)) send("v3.cancel", new LinkedHashMap<>(Map.of("rid", rid)));   // the server drops it if not started
            });
        });
    }

    // ------------------------------------------------------------------ sections

    private AccessProfile access() {
        if (v3 && v3Access != null) return v3Access;
        Set<Permission> perms = status == ConnectionState.Status.READY || status == ConnectionState.Status.DENIED
                ? Profiles.fromCoreOpLevel(op) : Set.of(Permission.VIEW_SELF);
        return new AccessProfile(playerName, Profiles.profileForCoreOpLevel(op), op, perms, Set.of(), epochCounter.get(),
                "server op level " + op + " (Core Inspector protocol " + protocol + "); no ownership provider on the server");
    }

    private static Page<RegionSummary> regionPage(List<RegionSummary> all0, RegionQuery q) {
        List<RegionSummary> all = new ArrayList<>();
        for (RegionSummary r : all0) {
            if (q.dimension() != null && !q.dimension().equals(r.dimension())) continue;
            if (q.minTickMs() > 0 && !(r.tickMs().isKnown() && r.tickMs().value() >= q.minTickMs())) continue;
            all.add(r);
        }
        Comparator<RegionSummary> c = switch (q.sort()) {
            case TICK_MS -> Comparator.comparingDouble(r -> r.tickMs().orElse(-1));
            case ENTITIES -> Comparator.comparingInt(RegionSummary::entities);
            case CHUNKS -> Comparator.comparingLong(RegionSummary::chunkCount);
            case ID -> Comparator.comparing(RegionSummary::dimension).thenComparingInt(RegionSummary::id);
        };
        if (q.direction() == SortDirection.DESCENDING) c = c.reversed();
        all.sort(c);
        int from = 0;
        if (q.page().cursor() != null) {
            try { from = Integer.parseInt(q.page().cursor()); } catch (NumberFormatException e) { from = 0; }
        }
        from = Math.max(0, Math.min(from, all.size()));
        int to = Math.min(all.size(), from + q.page().limit());
        return new Page<>(all.subList(from, to), to < all.size() ? Integer.toString(to) : null, all.size());
    }

    private void machineTop(MachineQuery q, CompletableFuture<Result<?>> f) {
        if (q.scope() != OwnershipScope.SERVER) {
            f.complete(Result.unavailable("per-owner machine data needs an OwnershipProvider on the server (INS-023, P1); "
                    + "the Core serves only server-wide aggregates to op 2", Source.SERVER));
            return;
        }
        if (q.groupBy() == MachineSummary.Kind.INDIVIDUAL) {
            f.complete(Result.unavailable("per-machine cost is not served yet (INS-010, P1); use groupBy TYPE or MOD, or lookAt", Source.SERVER));
            return;
        }
        if (q.groupBy() != MachineSummary.Kind.TYPE && q.groupBy() != MachineSummary.Kind.MOD) {
            f.complete(Result.unavailable("grouping " + q.groupBy() + " needs protocol v3 (Core with Inspector 2.1 telemetry)", Source.SERVER));
            return;
        }
        get("mods", Map.of("seconds", 10), f, fr -> {
            Map<String, Object> d = Nbt.compound(fr.body(), "d");
            Map<String, Object> main = Nbt.compound(d, "main");
            if (Nbt.bool(main, "warming") || !Nbt.has(main, "seconds")) {
                return Result.unavailable("warming: MAIN cost counting starts with the first request; ask again in 2 s", Source.SERVER);
            }
            int seconds = Math.max(1, Nbt.i(main, "seconds", 1));
            List<MachineSummary> rows = new ArrayList<>();
            boolean byType = q.groupBy() == MachineSummary.Kind.TYPE;
            for (Map<String, Object> r : Nbt.compounds(main, byType ? "types" : "mods")) {
                String k = Nbt.str(r, "k");
                String mod = byType && k.indexOf(':') > 0 ? k.substring(0, k.indexOf(':')) : k;
                if (q.modFilter() != null && !q.modFilter().equals(mod)) continue;
                if (q.textFilter() != null && !k.toLowerCase(java.util.Locale.ROOT).contains(q.textFilter().toLowerCase(java.util.Locale.ROOT))) continue;
                double ms = Nbt.num(r, "ms");
                Measure perSec = Double.isNaN(ms) ? Measure.unknown("ms/s") : Measure.of(ms / seconds, "ms/s");
                Measure share = NetworkMapping.m(r, "share", "share");
                Health h = !share.isKnown() ? Health.UNKNOWN : share.value() > 0.3 ? Health.CRITICAL : share.value() > 0.1 ? Health.WARNING : Health.NORMAL;
                rows.add(new MachineSummary((byType ? "type:" : "mod:") + k, q.groupBy(), byType ? k : "", mod, null, 0, 0, 0, -1, perSec, share,
                        "MAIN", null, false, h));
            }
            Comparator<MachineSummary> c = switch (q.sort()) {
                case COST, COUNT -> Comparator.comparingDouble(m -> m.msPerTick().orElse(-1));
                case ID -> Comparator.comparing(MachineSummary::id);
            };
            if (q.direction() == SortDirection.DESCENDING) c = c.reversed();
            rows.sort(c);
            int from = 0;
            if (q.page().cursor() != null) {
                try { from = Integer.parseInt(q.page().cursor()); } catch (NumberFormatException e) { from = 0; }
            }
            from = Math.max(0, Math.min(from, rows.size()));
            int to = Math.min(rows.size(), from + q.page().limit());
            return Result.available(new Page<>(rows.subList(from, to), to < rows.size() ? Integer.toString(to) : null, rows.size()), now(), -1, Source.SERVER);
        });
    }

    private List<ActionDescriptor> actions() {
        List<ActionDescriptor> a = new ArrayList<>();
        boolean pinSession = writes.contains("pinSession"), pinPos = writes.contains("pinPos");
        a.add(new ActionDescriptor("core.pin.mod.session", "pins", List.of(
                new ActionDescriptor.Parameter("namespace", "string", true, null, null, List.of(), "loaded mod id"),
                new ActionDescriptor.Parameter("op", "enum", true, null, null, List.of("add", "remove"), null)),
                Permission.PIN_SESSION, RiskClass.MODIFY, pinSession, pinSession ? null : status == ConnectionState.Status.READY ? "permission" : "not_connected",
                "Session pin of a mod namespace: its machines tick on MAIN until restart (thread choice only)"));
        a.add(new ActionDescriptor("core.pin.position", "pins", List.of(
                new ActionDescriptor.Parameter("dimension", "dimension", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("x", "int", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("y", "int", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("z", "int", true, null, null, List.of(), null),
                new ActionDescriptor.Parameter("expectType", "string", true, null, null, List.of(), "block-entity type the user saw"),
                new ActionDescriptor.Parameter("op", "enum", true, null, null, List.of("add", "remove"), null)),
                Permission.PIN_POSITION, RiskClass.MODIFY, pinPos, pinPos ? null : caps.contains("pinPos") ? "permission" : "not_supported",
                "Position pin: one machine ticks on MAIN until restart"));
        return a;
    }

    private Result<?> actionPreview(String id, Map<String, String> params) {
        ActionDescriptor a = null;
        for (ActionDescriptor d : actions()) if (d.id().equals(id)) a = d;
        if (a == null) return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "unknown action " + id), Source.SERVER);
        String refusal = a.available() ? null : a.unavailableReason();
        for (ActionDescriptor.Parameter p : a.parameters()) {
            if (refusal == null && p.required() && !params.containsKey(p.name())) refusal = "missing parameter " + p.name();
            if (refusal == null && !p.values().isEmpty() && !p.values().contains(params.get(p.name()))) refusal = "invalid " + p.name();
        }
        boolean ok = refusal == null;
        String token = ok ? tokens.issue(playerName, id, params, now()) : null;
        return Result.available(new ActionPreview(id, params, a.risk(), ok, refusal, List.of(a.impact(), "the server re-checks permission (op 4) on execute"),
                token, token == null ? 0 : tokens.expiry(now())), now(), epochCounter.get(), Source.SERVER);
    }

    private void actionRun(Request.ActionRun ar, CompletableFuture<Result<?>> f) {
        Map<String, String> p = ar.parameters();
        if (ar.confirmation() == null || !tokens.consume(ar.confirmation().token(), playerName, ar.actionId(), p, now())) {
            f.complete(Result.error(InspectorError.of(ErrorCode.CONFIRMATION_REQUIRED, "preview the action and pass its confirmation"), Source.SERVER));
            return;
        }
        Function<Frames.Frame, Result<?>> h = fr -> {
            Map<String, Object> b = fr.body();
            boolean ok = Nbt.bool(b, "ok");
            return Result.available(new ActionResult(ar.actionId(), ar.requestId(), ok ? ActionResult.Outcome.CONFIRMED : ActionResult.Outcome.REFUSED, ok,
                    Nbt.str(b, "reason"), Nbt.str(b, "old"), Nbt.str(b, "new"), Nbt.bool(b, "duplicate")), now(), -1, Source.SERVER);
        };
        switch (ar.actionId()) {
            case "core.pin.mod.session" -> {
                // v1 pinSession has no requestId: a retry after a timeout may apply twice (the server answers already_pinned)
                call("pinSession", Map.of("ns", p.getOrDefault("namespace", ""), "op", p.getOrDefault("op", "")), f, h, true);
            }
            case "core.pin.position" -> {
                if (!caps.contains("pinPos")) { f.complete(Result.unavailable("server has no pinPos (protocol v2)", Source.SERVER)); return; }
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("requestId", ar.requestId());
                b.put("op", p.getOrDefault("op", ""));
                b.put("dim", p.getOrDefault("dimension", ""));
                try {
                    b.put("x", Integer.parseInt(p.getOrDefault("x", "")));
                    b.put("y", Integer.parseInt(p.getOrDefault("y", "")));
                    b.put("z", Integer.parseInt(p.getOrDefault("z", "")));
                } catch (NumberFormatException e) {
                    f.complete(Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, "x/y/z must be integers"), Source.SERVER));
                    return;
                }
                b.put("expectType", p.getOrDefault("expectType", ""));
                call("pinPos", b, f, h, true);
            }
            default -> f.complete(Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "unknown action " + ar.actionId()), Source.SERVER));
        }
    }

    private void settingsWrite(Request.SettingsWrite sw, CompletableFuture<Result<?>> f) {
        String type = "settings." + sw.operation();
        if (!caps.contains(type)) {
            f.complete(Result.unavailable("server has no " + type + " (protocol v2)", Source.SERVER));
            return;
        }
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("requestId", sw.requestId());
        b.put("scope", sw.scope());
        if (sw.expectedRevision() >= 0) b.put("expectedRevision", sw.expectedRevision());
        List<Map<String, Object>> ch = new ArrayList<>();
        for (SettingChange c : sw.changes()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", c.key());
            if (c.value() != null && !"reset".equals(sw.operation())) m.put("value", c.value());
            if (c.revision() >= 0) m.put("rev", c.revision());
            ch.add(m);
        }
        b.put("changes", Nbt.NbtList.ofCompounds(ch));
        call(type, b, f, fr -> {
            if (!"settingsResult".equals(fr.type())) return Result.error(InspectorError.of(ErrorCode.MALFORMED, "unexpected " + fr.type()), Source.SERVER);
            return Result.available(NetworkMapping.settingsResult(fr.body()), now(), Nbt.l(fr.body(), "revision", -1), Source.SERVER);
        }, !"settings.validate".equals(type));
    }

    // ------------------------------------------------------------------ knowledge (INS-014; built-in offline + server packs)

    /** The knowledge source in use: the one given in the options, else the server's v3 sections when offered. */
    private net.nestworld.inspector.sdk.spi.KnowledgeSync knowledgeSync() {
        if (opt.knowledgeSync != null) return opt.knowledgeSync;
        return v3 && catalog.containsKey("knowledge.index") && catalog.containsKey("knowledge.file") ? v3Knowledge : null;
    }

    /** INS-014 sync over Inspector v3: sections knowledge.index and knowledge.file (server filters by the user's grants). */
    private final net.nestworld.inspector.sdk.spi.KnowledgeSync v3Knowledge = new net.nestworld.inspector.sdk.spi.KnowledgeSync() {
        @Override
        public CompletableFuture<net.nestworld.inspector.sdk.knowledge.PackIndex> index() {
            CompletableFuture<Result<?>> f = new CompletableFuture<>();
            exec.execute(() -> v3Query("knowledge.index", Map.of(), f,
                    m -> net.nestworld.inspector.sdk.knowledge.PackIndex.fromWire(0, plainMap(m))));
            return f.thenApply(r -> {
                if (!r.availability().hasValue()) throw new IllegalStateException("knowledge.index: " + r.availability());
                return (net.nestworld.inspector.sdk.knowledge.PackIndex) r.value();
            });
        }

        @Override
        public CompletableFuture<byte[]> file(String packId, String path, String sha256, long offset, int maxBytes) {
            CompletableFuture<Result<?>> f = new CompletableFuture<>();
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("pack", packId);
            a.put("path", path);
            a.put("sha256", sha256);
            a.put("offset", offset);
            a.put("max", maxBytes);
            exec.execute(() -> v3Query("knowledge.file", a, f, m -> {
                Object d = m.get("data");
                if (!(d instanceof byte[] b)) throw new IllegalStateException("no data");
                return b;
            }));
            return f.thenApply(r -> {
                if (!r.availability().hasValue()) throw new IllegalStateException("knowledge.file: " + r.availability()
                        + (r.error() == null ? "" : " " + r.error().code()));
                return (byte[]) r.value();
            });
        }
    };

    /** NBT-decoded maps (NbtList for lists) → plain maps and lists for the knowledge parsers. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> plainMap(Map<String, Object> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : m.entrySet()) out.put(e.getKey(), plain(e.getValue()));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Object plain(Object v) {
        if (v instanceof Map<?, ?> mm) return plainMap((Map<String, Object>) mm);
        if (v instanceof Nbt.NbtList l) {
            List<Object> out = new ArrayList<>();
            for (Object o : l.items()) out.add(plain(o));
            return out;
        }
        return v;
    }

    private void knowledgeRequest(Request<?> req, CompletableFuture<Result<?>> f) {
        long t = now();
        String profile = status != ConnectionState.Status.READY ? "PLAYER"
                : v3 && v3Access != null ? v3Access.profile().name() : Profiles.profileForCoreOpLevel(op).name();
        if (req instanceof Request.ArticleOf ao) {
            String aud = knowledge.audienceOf(ao.id());
            boolean server = knowledge.fromServer(ao.id());
            // server packs are already filtered by the server; built-in help is filtered the same way here
            var a = aud == null || !(server || net.nestworld.inspector.sdk.knowledge.KnowledgeStore.audienceAllows(profile, aud))
                    ? null : knowledge.article(ao.id(), ao.locale());
            f.complete(a == null ? Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no article " + ao.id()), Source.CLIENT)
                    : Result.available(a, t, knowledge.revision(), server ? Source.SERVER : Source.CLIENT));
        } else if (req instanceof Request.ArticleSearch as) {
            f.complete(Result.available(knowledge.search(as.text(), as.locale(), 100, profile), t, knowledge.revision(), Source.CLIENT));
        } else if (req instanceof Request.ArticleCategories ac) {
            f.complete(Result.available(knowledge.categories(ac.locale(), profile), t, knowledge.revision(), Source.CLIENT));
        } else if (req instanceof Request.Image im) {
            knowledge.image(im.ref(), knowledgeSync(), profile).whenComplete((b, x) -> exec.execute(() -> {
                if (x != null) {
                    f.complete(Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "image unavailable"), Source.CLIENT));
                    return;
                }
                String err = net.nestworld.inspector.sdk.internal.Images.validatePng(b, im.ref());
                f.complete(err != null ? Result.error(InspectorError.of(ErrorCode.MALFORMED, err), Source.CLIENT)
                        : Result.available(b, now(), knowledge.revision(), Source.CLIENT));
            }));
        }
    }

    // ------------------------------------------------------------------ protocol v3 (Inspector 2.1)

    private static final Set<String> CORE_SECTIONS = Set.of("core.access", "core.public", "core.overview", "core.players", "core.regions",
            "core.history", "core.alerts", "core.pins", "core.metrics", "core.actions", "core.settings", "core.settings.history",
            "core.own.blocks", "core.lookat", "core.audit", "core.mods", "core.spikes", "core.domains", "core.near",
            // SDK 0.3.0 telemetry sections (Core INS-009/010/012/013/026)
            "core.server", "core.region", "core.rounds", "core.threads", "core.maindeps", "core.machines", "core.block", "core.sleep",
            "core.quarantine", "core.telemetry", "core.diagnostics", "core.incidents",
            // SDK 0.4.0 (Core INS-024/025)
            "core.map", "core.object");

    private void onWelcomeV3(Map<String, Object> b) {
        if (helloTimeout != null) helloTimeout.cancel(false);
        boolean wasReady = status == ConnectionState.Status.READY;
        v3 = true;
        protocol = Nbt.i(b, "protocol", 3);
        if (Nbt.has(b, "core")) core = Nbt.str(b, "core");
        applyAccess(Nbt.compound(b, "access"), Nbt.compounds(b, "sections"));
        Map<String, Long> lim = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(b, "limits").entrySet()) if (e.getValue() instanceof Number n) lim.put(e.getKey(), n.longValue());
        v3Limits = Map.copyOf(lim);
        Set<String> c = new HashSet<>(Nbt.strings(b, "capabilities"));
        for (String id : catalog.keySet()) c.add("section:" + id);
        caps = Set.copyOf(c);
        if (wasReady) newEpoch("v3 session re-established");
        setStatus(ConnectionState.Status.READY, "protocol 3, profile " + v3Access.profile());
        if (knowledgeSync() != null) knowledge.sync(knowledgeSync());   // INS-014: only changed files are fetched
        flushWaiting();
        for (NetSub<?> s : List.copyOf(subs)) {
            if (s.req instanceof Request.Access) emitAccess(s);
            else if (v3Sections(s.req) != null) ensureStreams(s);
        }
    }

    private void applyAccess(Map<String, Object> a, List<Map<String, Object>> sections) {
        Set<Permission> perms = new HashSet<>();
        for (String p : Nbt.strings(a, "permissions")) {
            Permission x = NetworkMapping.perm(p);
            if (x != null) perms.add(x);
        }
        Set<OwnershipScope> scopes = new HashSet<>();
        for (String sc : Nbt.strings(a, "scopes")) {
            try { scopes.add(OwnershipScope.valueOf(sc)); } catch (IllegalArgumentException ignored) { /* newer scope */ }
        }
        Profile prof;
        try { prof = Profile.valueOf(Nbt.str(a, "profile")); } catch (IllegalArgumentException e) { prof = Profile.PLAYER; }
        op = Nbt.i(a, "op", -1);
        String name = Nbt.str(a, "player");
        if (!name.isEmpty()) playerName = name;
        v3Access = new AccessProfile(playerName, prof, op, perms, scopes, Nbt.l(a, "revision", 0), Nbt.str(a, "derivation"));
        Map<String, SectionInfo> cat = new LinkedHashMap<>();
        for (Map<String, Object> d : sections) {
            Permission perm = NetworkMapping.perm(Nbt.str(d, "perm"));
            cat.put(Nbt.str(d, "id"), new SectionInfo(Nbt.str(d, "id"), Nbt.i(d, "v", 1), perm, Nbt.bool(d, "sub"), Nbt.i(d, "cost", 1),
                    Nbt.l(d, "minPeriodMs", 1000), Nbt.bool(d, "personal")));
        }
        catalog = Map.copyOf(cat);
    }

    /** v3.access: permissions or ownership changed. Drop cached data (new epoch), re-announce access, re-open allowed streams. */
    private void onAccessV3(Map<String, Object> b) {
        applyAccess(Nbt.compound(b, "access"), Nbt.has(b, "sections") ? Nbt.compounds(b, "sections") : sectionsAsNbt());
        mapStore.clear();
        partCache.clear();
        knowledge.clearServer();   // INS-014: what the user may read changed — drop server packs, fetch the new index
        if (knowledgeSync() != null) knowledge.sync(knowledgeSync());
        Set<String> c = new HashSet<>(caps);
        c.removeIf(x -> x.startsWith("section:"));
        for (String id : catalog.keySet()) c.add("section:" + id);
        caps = Set.copyOf(c);
        List<String> inv = Nbt.strings(b, "invalidate");
        for (V3Stream st : streams.values()) {
            if (inv.contains("*") || inv.contains(st.sec)) st.state = null;   // invalidate the stock client's cache
        }
        newEpoch(Nbt.bool(b, "ownershipChanged") ? "ownership changed" : "permissions changed (" + v3Access.profile() + ")");
        for (NetSub<?> s : List.copyOf(subs)) if (s.req instanceof Request.Access) emitAccess(s);
    }

    private List<Map<String, Object>> sectionsAsNbt() {
        List<Map<String, Object>> l = new ArrayList<>();
        for (SectionInfo si : catalog.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", si.id());
            m.put("v", si.version());
            m.put("perm", si.permission() == null ? "" : si.permission().name());
            m.put("sub", si.subscribable() ? (byte) 1 : (byte) 0);
            m.put("cost", si.cost());
            m.put("minPeriodMs", si.minPeriodMillis());
            m.put("personal", si.personal() ? (byte) 1 : (byte) 0);
            l.add(m);
        }
        return l;
    }

    /** Sections a typed request needs in v3 (first = primary; others optional), or null when not a section request. */
    private List<String> v3Sections(Request<?> r) {
        if (r instanceof Request.Overview) {
            if (catalog.containsKey("core.overview")) return catalog.containsKey("core.players") ? List.of("core.overview", "core.players") : List.of("core.overview");
            return List.of("core.public");
        }
        if (r instanceof Request.ActiveIssues) return catalog.containsKey("core.diagnostics") ? List.of("core.diagnostics") : List.of("core.alerts");
        if (r instanceof Request.RegionDetailsOf && catalog.containsKey("core.region")) return List.of("core.region");
        if (r instanceof Request.RegionList || r instanceof Request.RegionDetailsOf) return List.of("core.regions");
        // SDK 0.3.0 telemetry sections
        if (r instanceof Request.ServerDetailsOf) return List.of("core.server");
        if (r instanceof Request.Rounds) return List.of("core.rounds");
        if (r instanceof Request.Threads || r instanceof Request.Executors) return List.of("core.threads");
        if (r instanceof Request.MainDepsOverview || r instanceof Request.MainDepsGraph) return List.of("core.maindeps");
        if (r instanceof Request.SleepState) return List.of("core.sleep");
        if (r instanceof Request.QuarantineState) return List.of("core.quarantine");
        if (r instanceof Request.TelemetryHistory || r instanceof Request.HistoryCompare || r instanceof Request.TelemetryEvents) return List.of("core.telemetry");
        if (r instanceof Request.ExplainState) return List.of("core.diagnostics");
        if (r instanceof Request.Incidents || r instanceof Request.IncidentPartOf) return List.of("core.incidents");
        if (r instanceof Request.BlockContextOf) return List.of("core.block");
        // SDK 0.4.0: joins of served sections (outlines and top groups only on the first page of a map)
        if (r instanceof Request.MapArea m) return m.query().cursor() == null ? withOptional("core.map", "core.region", "core.maindeps") : List.of("core.map");
        if (r instanceof Request.Tasks) return withOptional("core.threads", "core.region", "core.maindeps");
        if (r instanceof Request.ObjectOf || r instanceof Request.ObjectsAt) return List.of("core.object");
        if (r instanceof Request.Metrics) return List.of("core.metrics");
        if (r instanceof Request.PublicStatusOf) return List.of("core.public");
        if (r instanceof Request.Section sec) return List.of(sec.id());
        if (r instanceof Request.SettingsList) return List.of("core.settings");
        if (r instanceof Request.SettingsHistory) return List.of("core.settings.history");
        if (r instanceof Request.Pins) return List.of("core.pins");
        if (r instanceof Request.Actions) return List.of("core.actions");
        return null;
    }

    /** The primary section and those optional ones the server offers to this user. */
    private List<String> withOptional(String primary, String... optional) {
        List<String> l = new ArrayList<>(List.of(primary));
        for (String o : optional) if (catalog.containsKey(o)) l.add(o);
        return l;
    }

    /** Arguments of one section of a request ({@code sec} = primary → {@link #v3Args(Request)}). */
    private Map<String, Object> v3Args(Request<?> r, String sec, boolean primary) {
        if (primary) return v3Args(r);
        if (sec.equals("core.region")) {
            return r instanceof Request.MapArea m ? Map.of("dim", m.query().dimension(), "sort", "id", "size", 256) : Map.of("sort", "id", "size", 256);
        }
        if (sec.equals("core.maindeps")) return Map.of("view", "graph", "page", 0, "size", 256);
        return Map.of();
    }

    private Map<String, Object> v3Args(Request<?> r) {
        if (r instanceof Request.MapArea m) return WorldMapping.mapArgs(m.query());
        if (r instanceof Request.ObjectOf o) {
            return Map.of("kind", o.ref().kind().name(), "id", o.ref().id(), "max", Math.max(1, Math.min(4096, o.maxBlocks())));
        }
        if (r instanceof Request.ObjectsAt at) return Map.of("kind", "AT", "dim", at.dimension(), "pos", new int[] {at.x(), at.y(), at.z()});
        if (r instanceof Request.Section sec) return sec.args();
        if (r instanceof Request.SettingsList sl && sl.section() != null) return Map.of("section", sl.section());
        if (r instanceof Request.SettingsHistory h) return Map.of("max", Math.max(1, Math.min(256, h.max())));
        if (r instanceof Request.RegionDetailsOf rd && catalog.containsKey("core.region")) return Map.of("dim", rd.id().dimension(), "id", rd.id().id());
        if (r instanceof Request.ActiveIssues && catalog.containsKey("core.diagnostics")) return Map.of("windowS", 60);
        if (r instanceof Request.Rounds ro) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("windowS", Math.max(1, Math.min(120, ro.windowSeconds())));
            if (ro.dimension() != null) a.put("dim", ro.dimension());
            if (ro.region() != null) a.put("region", ro.region());
            return a;
        }
        if (r instanceof Request.MainDepsGraph g) return Map.of("view", "graph", "page", Math.max(0, g.page()), "size", Math.max(1, Math.min(256, g.size())));
        if (r instanceof Request.TelemetryHistory th) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("tier", Math.max(0, Math.min(3, th.tier())));
            a.put("max", Math.max(1, Math.min(1440, th.maxPoints())));
            if (!th.series().isEmpty()) a.put("series", String.join(",", th.series()));
            return a;
        }
        if (r instanceof Request.HistoryCompare c) {
            return Map.of("view", "compare", "series", c.series() == null ? "mspt" : c.series(), "a0", c.aFrom(), "a1", c.aTo(), "b0", c.bFrom(), "b1", c.bTo());
        }
        if (r instanceof Request.TelemetryEvents ev) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("view", "events");
            a.put("sinceMs", ev.sinceMillis());
            a.put("max", Math.max(1, Math.min(512, ev.max())));
            if (ev.kind() != null) a.put("kind", ev.kind());
            return a;
        }
        if (r instanceof Request.ExplainState ex) return Map.of("view", "explain", "windowS", Math.max(10, Math.min(300, ex.windowSeconds())));
        if (r instanceof Request.IncidentPartOf ip) return Map.of("id", ip.id() == null ? "" : ip.id(), "part", ip.part() == null ? "summary" : ip.part());
        if (r instanceof Request.BlockContextOf b) {
            Map<String, Object> a = new LinkedHashMap<>();
            if (b.dimension() != null) a.put("pos", new int[] {b.x(), b.y(), b.z()});
            a.put("dist", Math.max(1, Math.min(64, b.maxDistance())));
            return a;
        }
        return Map.of();
    }

    private static Map<String, Object> nbtArgs(Map<String, Object> a) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : a.entrySet()) {
            Object v = e.getValue();
            if (v instanceof Boolean bo) v = bo ? (byte) 1 : (byte) 0;
            else if (v instanceof Map<?, ?> mm) {
                @SuppressWarnings("unchecked") Map<String, Object> sub = (Map<String, Object>) mm;
                v = nbtArgs(sub);
            } else if (v instanceof List<?> l) {
                List<String> strs = new ArrayList<>();
                for (Object o : l) strs.add(String.valueOf(o));
                v = Nbt.NbtList.ofStrings(strs);
            }
            if (v != null) m.put(e.getKey(), v);
        }
        return m;
    }

    private void v3Request(Request<?> req, CompletableFuture<Result<?>> f) {
        long t = now();
        if (req instanceof Request.Access) { f.complete(Result.available(access(), t, epochCounter.get(), Source.SERVER)); return; }
        if (req instanceof Request.Limits) { f.complete(Result.available(new ProtocolLimits(protocol, v3Limits), t, -1, Source.SERVER)); return; }
        if (req instanceof Request.Sections) { f.complete(Result.available(List.copyOf(catalog.values()), t, epochCounter.get(), Source.SERVER)); return; }
        if (req instanceof Request.ActionPreviewOf ap) { v3Preview(ap, f); return; }
        if (req instanceof Request.ActionRun ar) { v3Run(ar, f); return; }
        if (req instanceof Request.SettingsWrite sw) { settingsWrite(sw, f); return; }
        if (req instanceof Request.History h) { v3Query("core.history", Map.of("tier", h.tier(), "max", 1440), f, d -> NetworkMapping.history(d)); return; }
        if (req instanceof Request.MachineTop mt) {
            MachineQuery q = mt.query();
            if (q.scope() == OwnershipScope.SERVER && (q.groupBy() == MachineSummary.Kind.DIMENSION || q.groupBy() == MachineSummary.Kind.REGION
                    || q.groupBy() == MachineSummary.Kind.CHUNK || q.groupBy() == MachineSummary.Kind.GROUP)) {
                if (q.groupBy() == MachineSummary.Kind.GROUP) {
                    f.complete(Result.unavailable("group aggregation: use tasks().mainDeps() (section core.maindeps)", Source.SERVER));
                    return;
                }
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("by", q.groupBy().name().toLowerCase(java.util.Locale.ROOT));
                a.put("size", Math.max(1, Math.min(256, q.page().limit())));
                a.put("page", q.page().cursor() == null ? 0 : parseIntOr(q.page().cursor(), 0));
                if (q.textFilter() != null) a.put("filter", q.textFilter());
                a.put("sort", q.sort() == MachineQuery.Sort.ID ? "key" : "cost");
                v3Query("core.machines", a, f, d -> TelemetryMapping.machines(d, q));
                return;
            }
            if (q.scope() != OwnershipScope.SERVER || q.groupBy() == MachineSummary.Kind.INDIVIDUAL) {
                f.complete(Result.unavailable(q.scope() != OwnershipScope.SERVER ? "per-owner machine lists: use section core.own.blocks (Request.Section)"
                        : "per-machine cost is not served yet (INS-010); use groupBy TYPE or MOD, or lookAt", Source.SERVER));
                return;
            }
            v3Query("core.mods", Map.of("seconds", 10), f, d -> null, fr -> machineTopFrom(q, Nbt.compound(fr, "d")));
            return;
        }
        if (req instanceof Request.LookAt la) {
            Map<String, Object> a = new LinkedHashMap<>();
            if (la.dimension() != null) a.put("pos", new int[] {la.x(), la.y(), la.z()});
            a.put("dist", Math.max(1, Math.min(64, la.maxDistance())));
            v3Query("core.lookat", a, f, NetworkMapping::lookAt);
            return;
        }
        List<String> secs = v3Sections(req);
        if (secs == null) { f.complete(Result.unavailable("not served by the server in this protocol: " + req.name(), Source.SERVER)); return; }
        String primary = secs.get(0);
        if (req instanceof Request.MapArea m && WorldMapping.cursor(m.query()) == null) {
            f.complete(Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, "not a cursor of this map"), Source.SERVER));
            return;
        }
        if (secs.size() == 1) { v3Query(primary, v3Args(req), f, d -> mapSection(req, Map.of(primary, d))); return; }
        join(req, secs, 0, new LinkedHashMap<>(), f);
    }

    /** Answers of optional map/task parts that may be reused for one server period (2 s), so paging does not ask again. */
    private final Map<String, Object[]> partCache = new HashMap<>();
    private static final long PART_REUSE_MS = 2000;

    /**
     * Several sections joined into one answer, asked one after the other (one server request in flight per call). The
     * primary part decides; an optional part the server refuses is left out — except for tasks, where a missing part would
     * look like missing tasks: there the error is the answer.
     */
    private void join(Request<?> req, List<String> secs, int i, Map<String, Map<String, Object>> parts, CompletableFuture<Result<?>> f) {
        if (f.isDone() || closed) return;
        if (i == secs.size()) {
            try {
                f.complete(Result.available(mapSection(req, parts), now(), -1, Source.SERVER));
            } catch (MappedError e) {
                f.complete(e.result);
            } catch (RuntimeException e) {
                f.complete(Result.error(InspectorError.of(ErrorCode.MALFORMED, "cannot map " + req.name() + ": " + e), Source.SERVER));
            }
            return;
        }
        String sec = secs.get(i);
        Map<String, Object> args = v3Args(req, sec, i == 0);
        boolean reusable = i > 0 && (sec.equals("core.region") || sec.equals("core.maindeps"));
        String key = streamKey(sec, args);
        Object[] hit = reusable ? partCache.get(key) : null;
        if (hit != null && now() - (Long) hit[0] < PART_REUSE_MS) {
            @SuppressWarnings("unchecked") Map<String, Object> d = (Map<String, Object>) hit[1];
            parts.put(sec, d);
            join(req, secs, i + 1, parts, f);
            return;
        }
        CompletableFuture<Result<?>> part = new CompletableFuture<>();
        f.whenComplete((r, x) -> { if (f.isCancelled()) part.cancel(false); });
        long epoch = epochCounter.get();
        part.whenComplete((r, x) -> {
            if (x != null || closed) return;                          // cancelled
            exec.execute(() -> {
                if (r.availability().hasValue()) {
                    @SuppressWarnings("unchecked") Map<String, Object> d = (Map<String, Object>) r.value();
                    parts.put(sec, d);
                    if (reusable && epoch == epochCounter.get()) {
                        partCache.values().removeIf(o -> now() - (Long) o[0] >= PART_REUSE_MS);
                        partCache.put(key, new Object[] {now(), d});
                    }
                } else if (i == 0 || req instanceof Request.Tasks && r.availability() == Availability.ERROR) {
                    f.complete(r);
                    return;
                }
                if (epoch != epochCounter.get()) {                    // rights or session changed between two parts
                    f.complete(Result.error(InspectorError.of(ErrorCode.STALE_SESSION, "session changed"), Source.SERVER));
                    return;
                }
                // an unavailable primary needs no further parts
                join(req, secs, i == 0 && Nbt.has(parts.get(sec), "unavailable") ? secs.size() : i + 1, parts, f);
            });
        });
        v3Query(sec, args, part, d -> d);
    }

    private void v3Query(String sec, Map<String, Object> args, CompletableFuture<Result<?>> f, Function<Map<String, Object>, Object> mapper) {
        v3Query(sec, args, f, mapper, null);
    }

    private void v3Query(String sec, Map<String, Object> args, CompletableFuture<Result<?>> f, Function<Map<String, Object>, Object> mapper,
                         Function<Map<String, Object>, Result<?>> raw) {
        if (!catalog.containsKey(sec)) { f.complete(notInCatalog(sec)); return; }
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("sec", sec);
        b.put("a", nbtArgs(args));
        b.put("to", (int) Math.min(30_000, opt.timeoutMillis));
        call("v3.q", b, f, fr -> {
            if (raw != null) return raw.apply(fr.body());
            Object v = mapper.apply(Nbt.compound(fr.body(), "d"));
            return Result.available(v, now(), -1, Source.SERVER);
        }, false);
    }

    private static int parseIntOr(String s, int d) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return d;
        }
    }

    /** SDK 0.3.0 telemetry sections and the permission each needs (to tell "older Core" from "no permission"). */
    private static final Map<String, Permission> TELEMETRY_SECTIONS = Map.ofEntries(Map.entry("core.server", Permission.VIEW_SERVER),
            Map.entry("core.region", Permission.VIEW_SERVER), Map.entry("core.rounds", Permission.VIEW_SERVER),
            Map.entry("core.threads", Permission.VIEW_EXECUTORS), Map.entry("core.maindeps", Permission.VIEW_ALL_MACHINES),
            Map.entry("core.machines", Permission.VIEW_ALL_MACHINES), Map.entry("core.block", Permission.VIEW_SELF),
            Map.entry("core.sleep", Permission.VIEW_SERVER), Map.entry("core.quarantine", Permission.VIEW_SERVER),
            Map.entry("core.telemetry", Permission.VIEW_SERVER), Map.entry("core.diagnostics", Permission.VIEW_SERVER),
            Map.entry("core.incidents", Permission.VIEW_SERVER),
            Map.entry("core.map", Permission.VIEW_SELF), Map.entry("core.object", Permission.VIEW_SELF));

    private Result<?> notInCatalog(String sec) {
        Permission need = TELEMETRY_SECTIONS.get(sec);
        if (need != null && v3Access != null && v3Access.has(need)) {
            return Result.unavailable("the server's Core has no section " + sec + " (Core older than Inspector 2.1 telemetry)", Source.SERVER);
        }
        if (CORE_SECTIONS.contains(sec)) {
            return Result.denied(InspectorError.of(ErrorCode.PERMISSION, "server: no permission for " + sec,
                    Map.of("section", sec, "profile", v3Access == null ? "?" : v3Access.profile().name())), Source.SERVER);
        }
        return Result.unavailable("the server does not offer section " + sec + " to this user", Source.SERVER);
    }

    /** Typed value of a request from section payloads (sec id → materialised payload). */
    private Object mapSection(Request<?> req, Map<String, Map<String, Object>> parts) {
        if (req instanceof Request.Overview) {
            Map<String, Object> o = new LinkedHashMap<>(parts.getOrDefault("core.overview", parts.getOrDefault("core.public", Map.of())));
            Map<String, Object> pl = parts.get("core.players");
            if (pl != null) o.put("players", Nbt.NbtList.ofCompounds(keyed(pl, "p:")));
            if (parts.containsKey("core.public")) {                          // a player never gets names/positions
                o.put("visiblePlayers", Nbt.i(o, "players", -1));
                o.put("players", Nbt.NbtList.ofCompounds(List.of()));
            }
            return NetworkMapping.overview(o, pl != null);
        }
        Map<String, Object> d = parts.values().iterator().next();
        if (req instanceof Request.ActiveIssues && parts.containsKey("core.diagnostics")) return TelemetryMapping.findings(d);
        if (req instanceof Request.ActiveIssues) return NetworkMapping.issues(NetworkMapping.alerts(keyed(d, "a:")));
        if (req instanceof Request.RegionDetailsOf && parts.containsKey("core.region")) return TelemetryMapping.regionDetail(d);
        if (req instanceof Request.ServerDetailsOf) return TelemetryMapping.server(d);
        if (req instanceof Request.Rounds) return TelemetryMapping.rounds(d);
        if (req instanceof Request.Threads) return TelemetryMapping.threads(d);
        if (req instanceof Request.Executors) return WorldMapping.executors(d);
        if ((req instanceof Request.MapArea || req instanceof Request.ObjectOf || req instanceof Request.ObjectsAt) && Nbt.has(d, "unavailable")) {
            throw new MappedError(Result.unavailable(Nbt.str(d, "unavailable"), Source.SERVER));
        }
        if (req instanceof Request.MapArea m) return WorldMapping.map(m.query(), d, parts.get("core.region"), parts.get("core.maindeps"),
                m.query().cursor() == null && catalog.containsKey("core.region") && !parts.containsKey("core.region"), mapStore, now());
        if (req instanceof Request.ObjectsAt) return WorldMapping.objects(d, now());
        if (req instanceof Request.ObjectOf o) {
            List<net.nestworld.inspector.sdk.world.WorldObject> l = WorldMapping.objects(d, now());
            if (l.isEmpty()) throw new MappedError(Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no such object or not visible to you: " + o.ref()), Source.SERVER));
            return l.get(0);
        }
        if (req instanceof Request.Tasks t) {
            var view = t.query().view();
            if (view == net.nestworld.inspector.sdk.world.TaskQuery.View.NETWORKS) {
                throw new MappedError(Result.unavailable("the Core has no register of mod networks; applied groups are in the view GROUPS", Source.SERVER));
            }
            String part = view == net.nestworld.inspector.sdk.world.TaskQuery.View.GROUPS ? "core.maindeps"
                    : view == net.nestworld.inspector.sdk.world.TaskQuery.View.REGIONS ? "core.region" : null;
            if (part != null && !parts.containsKey(part)) throw new MappedError(notInCatalog(part));
            return WorldMapping.tasks(t.query(), d, parts.get("core.region"), parts.get("core.maindeps"));
        }
        if (req instanceof Request.MainDepsOverview) return TelemetryMapping.mainDeps(d);
        if (req instanceof Request.MainDepsGraph) return TelemetryMapping.graph(d);
        if (req instanceof Request.SleepState) return TelemetryMapping.sleep(d);
        if (req instanceof Request.QuarantineState) return TelemetryMapping.quarantine(d);
        if (req instanceof Request.TelemetryHistory) return TelemetryMapping.history(d);
        if (req instanceof Request.HistoryCompare) return TelemetryMapping.compare(d);
        if (req instanceof Request.TelemetryEvents) return TelemetryMapping.events(d);
        if (req instanceof Request.ExplainState) return TelemetryMapping.explain(d);
        if (req instanceof Request.Incidents) return TelemetryMapping.incidents(d);
        if (req instanceof Request.IncidentPartOf) return TelemetryMapping.incidentPart(d);
        if (req instanceof Request.BlockContextOf) return TelemetryMapping.block(d);
        if (req instanceof Request.RegionList rl) return regionPage(NetworkMapping.regions(Map.of("dims", Nbt.NbtList.ofCompounds(keyed(d, "dim:")))), rl.query());
        if (req instanceof Request.RegionDetailsOf) {
            Result<?> r = fromTopic(req, Map.of("dims", Nbt.NbtList.ofCompounds(keyed(d, "dim:"))));
            if (!r.availability().hasValue()) throw new MappedError(r);
            return r.value();
        }
        if (req instanceof Request.Metrics) return metricsFrom(d);
        if (req instanceof Request.PublicStatusOf) return NetworkMapping.publicStatus(d);
        if (req instanceof Request.Section sec) return new SectionData(sec.id(), catalog.containsKey(sec.id()) ? catalog.get(sec.id()).version() : 1, d, -1);
        if (req instanceof Request.SettingsList) {
            Map<String, Object> m = new LinkedHashMap<>(d);
            m.put("keys", Nbt.NbtList.ofCompounds(keyed(d, "k:")));
            return NetworkMapping.settings(m);
        }
        if (req instanceof Request.SettingsHistory) {
            List<SettingHistoryEntry> out = new ArrayList<>();
            for (Map<String, Object> e : Nbt.compounds(d, "entries")) {
                out.add(new SettingHistoryEntry(Nbt.l(e, "t", 0), Nbt.str(e, "actor"), Nbt.str(e, "key"), Nbt.str(e, "old"), Nbt.str(e, "new"),
                        Nbt.str(e, "scope"), Nbt.str(e, "op"), Nbt.str(e, "requestId")));
            }
            return out;
        }
        if (req instanceof Request.Pins) return NetworkMapping.pins(d);
        if (req instanceof Request.Actions) return actionsFrom(d);
        throw new IllegalStateException("unmapped " + req.name());
    }

    /** A mapping that is an error result (e.g. region not found). */
    private static final class MappedError extends RuntimeException {
        final Result<?> result;

        MappedError(Result<?> r) {
            super(null, null, false, false);
            this.result = r;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> keyed(Map<String, Object> d, String prefix) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> keys = new ArrayList<>(d.keySet());
        java.util.Collections.sort(keys);
        for (String k : keys) if (k.startsWith(prefix) && d.get(k) instanceof Map) out.add((Map<String, Object>) d.get(k));
        return out;
    }

    private List<MetricInfo> metricsFrom(Map<String, Object> d) {
        List<MetricInfo> out = new ArrayList<>();
        for (Object o : d.values()) {
            if (!(o instanceof Map<?, ?>)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
            Map<String, Object> th = Nbt.compound(m, "thresholds");
            MetricInfo.Thresholds t = th.isEmpty() ? null : new MetricInfo.Thresholds(Nbt.str(th, "direction"), Nbt.num(th, "warn"), Nbt.num(th, "crit"),
                    Nbt.num(th, "warnRel"), Nbt.num(th, "critRel"), Nbt.i(th, "sustainS", 0));
            String unit = Nbt.str(m, "unit");
            Health h;
            try { h = Health.valueOf(Nbt.str(m, "state")); } catch (IllegalArgumentException e) { h = Health.UNKNOWN; }
            out.add(new MetricInfo(Nbt.str(m, "id"), Nbt.str(m, "name"), unit, Nbt.str(m, "source"), Nbt.str(m, "method"), Nbt.str(m, "accuracy"),
                    Nbt.i(m, "window", 0), Nbt.l(m, "measuredAt", 0), NetworkMapping.m(m, "value", unit), Nbt.has(m, "norm") ? Nbt.str(m, "norm") : null,
                    t, Nbt.has(m, "history") ? Nbt.str(m, "history") : null, NetworkMapping.m(m, "baseline", unit), Nbt.strings(m, "related"),
                    Nbt.strings(m, "articles"), h, Nbt.bool(m, "spike"), Nbt.l(m, "since", 0)));
        }
        out.sort(Comparator.comparing(MetricInfo::id));
        return out;
    }

    private List<ActionDescriptor> actionsFrom(Map<String, Object> d) {
        List<ActionDescriptor> out = new ArrayList<>();
        for (Object o : d.values()) {
            if (!(o instanceof Map<?, ?>)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> a = (Map<String, Object>) o;
            List<ActionDescriptor.Parameter> ps = new ArrayList<>();
            for (Map<String, Object> p : Nbt.compounds(a, "params")) {
                ps.add(new ActionDescriptor.Parameter(Nbt.str(p, "name"), Nbt.str(p, "type"), Nbt.bool(p, "req"),
                        Nbt.has(p, "min") ? Long.toString(Nbt.l(p, "min", 0)) : null, Nbt.has(p, "max") ? Long.toString(Nbt.l(p, "max", 0)) : null,
                        Nbt.strings(p, "values"), Nbt.str(p, "hint")));
            }
            RiskClass risk;
            try { risk = RiskClass.valueOf(Nbt.str(a, "risk")); } catch (IllegalArgumentException e) { risk = RiskClass.UNKNOWN; }
            boolean avail = Nbt.bool(a, "available");
            out.add(new ActionDescriptor(Nbt.str(a, "id"), Nbt.str(a, "cat"), ps, NetworkMapping.perm(Nbt.str(a, "perm")), risk, avail,
                    avail ? null : Nbt.str(a, "reason"), Nbt.str(a, "impact")));
        }
        out.sort(Comparator.comparing(ActionDescriptor::id));
        return out;
    }

    private Result<?> machineTopFrom(MachineQuery q, Map<String, Object> d) {
        Map<String, Object> main = Nbt.compound(d, "main");
        if (Nbt.bool(main, "warming") || !Nbt.has(main, "seconds")) {
            return Result.unavailable("warming: MAIN cost counting starts with the first request; ask again in 2 s", Source.SERVER);
        }
        int seconds = Math.max(1, Nbt.i(main, "seconds", 1));
        List<MachineSummary> rows = new ArrayList<>();
        boolean byType = q.groupBy() == MachineSummary.Kind.TYPE;
        for (Map<String, Object> r : Nbt.compounds(main, byType ? "types" : "mods")) {
            String k = Nbt.str(r, "k");
            String mod = byType && k.indexOf(':') > 0 ? k.substring(0, k.indexOf(':')) : k;
            if (q.modFilter() != null && !q.modFilter().equals(mod)) continue;
            if (q.textFilter() != null && !k.toLowerCase(java.util.Locale.ROOT).contains(q.textFilter().toLowerCase(java.util.Locale.ROOT))) continue;
            double ms = Nbt.num(r, "ms");
            Measure perSec = Double.isNaN(ms) ? Measure.unknown("ms/s") : Measure.of(ms / seconds, "ms/s");
            Measure share = NetworkMapping.m(r, "share", "share");
            Health h = !share.isKnown() ? Health.UNKNOWN : share.value() > 0.3 ? Health.CRITICAL : share.value() > 0.1 ? Health.WARNING : Health.NORMAL;
            rows.add(new MachineSummary((byType ? "type:" : "mod:") + k, q.groupBy(), byType ? k : "", mod, null, 0, 0, 0, -1, perSec, share,
                    "MAIN", null, false, h));
        }
        Comparator<MachineSummary> c = switch (q.sort()) {
            case COST, COUNT -> Comparator.comparingDouble(m -> m.msPerTick().orElse(-1));
            case ID -> Comparator.comparing(MachineSummary::id);
        };
        if (q.direction() == SortDirection.DESCENDING) c = c.reversed();
        rows.sort(c);
        int from = 0;
        if (q.page().cursor() != null) {
            try { from = Integer.parseInt(q.page().cursor()); } catch (NumberFormatException e) { from = 0; }
        }
        from = Math.max(0, Math.min(from, rows.size()));
        int to = Math.min(rows.size(), from + q.page().limit());
        return Result.available(new Page<>(rows.subList(from, to), to < rows.size() ? Integer.toString(to) : null, rows.size()), now(), -1, Source.SERVER);
    }

    // ---- v3 actions: server-issued confirmations (the SDK never mints tokens in v3)

    private void v3Preview(Request.ActionPreviewOf ap, CompletableFuture<Result<?>> f) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", ap.actionId());
        b.put("p", new LinkedHashMap<String, Object>(ap.parameters()));
        call("v3.preview", b, f, fr -> {
            Map<String, Object> r = fr.body();
            RiskClass risk;
            try { risk = RiskClass.valueOf(Nbt.str(r, "risk")); } catch (IllegalArgumentException e) { risk = RiskClass.UNKNOWN; }
            boolean allowed = Nbt.bool(r, "allowed");
            return Result.available(new ActionPreview(ap.actionId(), ap.parameters(), risk, allowed, allowed ? null : Nbt.str(r, "refusal"),
                    Nbt.strings(r, "effects"), Nbt.has(r, "tok") ? Nbt.str(r, "tok") : null, Nbt.l(r, "exp", 0)), now(), -1, Source.SERVER);
        }, false);
    }

    private void v3Run(Request.ActionRun ar, CompletableFuture<Result<?>> f) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", ar.actionId());
        b.put("p", new LinkedHashMap<String, Object>(ar.parameters()));
        if (ar.confirmation() != null && ar.confirmation().present()) b.put("tok", ar.confirmation().token());
        b.put("req", ar.requestId());
        call("v3.run", b, f, fr -> {
            Map<String, Object> r = fr.body();
            boolean ok = Nbt.bool(r, "ok");
            return Result.available(new ActionResult(ar.actionId(), ar.requestId(), ok ? ActionResult.Outcome.CONFIRMED : ActionResult.Outcome.REFUSED, ok,
                    Nbt.str(r, "reason"), Nbt.str(r, "old"), Nbt.str(r, "new"), Nbt.bool(r, "dup")), now(), -1, Source.SERVER);
        }, true);
    }

    // ---- v3 errors

    private void onErrV3(int rid, Map<String, Object> b) {
        String code = Nbt.str(b, "code");
        Map<String, String> det = new LinkedHashMap<>();
        det.put("serverError", code);
        for (Map.Entry<String, Object> e : Nbt.compound(b, "d").entrySet()) det.put(e.getKey(), String.valueOf(e.getValue()));
        InspectorError err = new InspectorError(NetworkMapping.errorCode(code), "server: " + code + (Nbt.str(b, "msg").isEmpty() ? "" : " — " + Nbt.str(b, "msg")),
                det, Nbt.bool(b, "retry"));
        boolean denied = "permission".equals(code) || "ownership_unknown".equals(code);
        V3Stream st = streamsByRid.remove(rid);
        if (st != null) {                                 // the subscription was refused
            st.ended = true;
            st.denied = denied;
            st.lastError = err;
            streams.remove(st.key);
            emitStreamError(st, denied ? Result.denied(err, Source.SERVER) : Result.error(err, Source.SERVER));
            return;
        }
        Pending p = pending.remove(rid);
        if (p == null) return;
        if (p.timeout != null) p.timeout.cancel(false);
        p.future.complete(denied ? Result.denied(err, Source.SERVER) : Result.error(err, Source.SERVER));
    }

    // ---- v3 streams

    private String streamKey(String sec, Map<String, Object> args) {
        java.util.TreeMap<String, Object> k = new java.util.TreeMap<>(args);
        k.replaceAll((n, v) -> v instanceof int[] a ? java.util.Arrays.toString(a) : v);   // arrays by content, not identity
        return sec + "|" + k;
    }

    /** Opens (or reuses) the server streams a subscription needs; emits the current state when already known. */
    private void ensureStreams(NetSub<?> s) {
        List<String> secs = v3Sections(s.req);
        if (secs == null) return;
        Map<String, Object> args = v3Args(s.req);
        boolean any = false;
        for (int i = 0; i < secs.size(); i++) {
            String sec = secs.get(i);
            if (!catalog.containsKey(sec)) {
                if (i == 0) { emitResult(s, notInCatalog(sec)); return; }
                continue;   // optional part (players) not allowed
            }
            SectionInfo si = catalog.get(sec);
            if (!si.subscribable()) { if (i == 0) { emitResult(s, Result.unavailable("section " + sec + " is not subscribable", Source.SERVER)); return; } continue; }
            Map<String, Object> a = i == 0 ? args : v3Args(s.req, sec, false);
            String key = streamKey(sec, a);
            V3Stream st = streams.get(key);
            if (st == null || st.ended) {
                st = new V3Stream(sec, a, key);
                streams.put(key, st);
                openStream(st, si);
            }
            any |= st.state != null;
        }
        if (any) emitMerged(s);
    }

    private void openStream(V3Stream st, SectionInfo si) {
        int rid = nextRid++;
        st.subRid = rid;
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("rid", rid);
        b.put("sec", st.sec);
        b.put("a", nbtArgs(st.args));
        b.put("per", Math.max(1000L, si.minPeriodMillis()));
        streamsByRid.put(rid, st);
        if (!send("v3.sub", b)) {
            streamsByRid.remove(rid);
            st.ended = true;
            streams.remove(st.key);
        }
    }

    private boolean onStreamRes(int rid, Map<String, Object> b) {
        V3Stream st = streamsByRid.remove(rid);
        if (st == null) return false;
        st.sid = Nbt.i(b, "sid", 0);
        st.rev = Nbt.l(b, "rev", 1);
        st.state = new LinkedHashMap<>(Nbt.compound(b, "d"));
        st.resyncing = false;
        streamsBySid.put(st.sid, st);
        if (!wantedStream(st)) { closeStream(st); return true; }
        emitStream(st);
        return true;
    }

    private void onStreamFrame(String type, Map<String, Object> b) {
        V3Stream st = streamsBySid.get(Nbt.i(b, "sid", 0));
        if (st == null || st.ended) return;
        long rev = Nbt.l(b, "rev", -1);
        if ("v3.snap".equals(type)) {
            st.state = new LinkedHashMap<>(Nbt.compound(b, "d"));
            st.rev = rev;
            st.resyncing = false;
        } else {
            if (st.resyncing) return;                         // waiting for the snapshot
            if (st.state == null || Nbt.l(b, "base", -2) != st.rev) {  // lost / duplicated / out-of-order delta
                st.resyncing = true;
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("rid", nextRid++);
                r.put("sid", st.sid);
                send("v3.resync", r);
                return;
            }
            Map<String, Object> next = new LinkedHashMap<>(st.state);
            next.putAll(Nbt.compound(b, "put"));
            for (String k : Nbt.strings(b, "del")) next.remove(k);
            st.state = next;
            st.rev = rev;
        }
        emitStream(st);
    }

    private void onStreamEnd(Map<String, Object> b) {
        V3Stream st = streamsBySid.remove(Nbt.i(b, "sid", 0));
        if (st == null) return;
        st.ended = true;
        streams.remove(st.key);
        String reason = Nbt.str(b, "reason");
        if (Nbt.bool(b, "invalidate")) st.state = null;
        if ("unsubscribed".equals(reason)) return;
        boolean denied = "revoked".equals(reason) || "permission".equals(reason) || "ownership_unknown".equals(reason);
        if (denied) {
            emitStreamError(st, Result.denied(InspectorError.of(ErrorCode.PERMISSION, "server: stream ended (" + reason + ")",
                    Map.of("serverError", reason)), Source.SERVER));
            return;
        }
        // ownership_changed, too_slow, too_large, section_removed, session_reset: reopen for current subscribers (the server re-checks)
        for (NetSub<?> s : List.copyOf(subs)) if (usesStream(s, st)) ensureStreams(s);
    }

    private boolean usesStream(NetSub<?> s, V3Stream st) {
        List<String> secs = v3Sections(s.req);
        return secs != null && secs.contains(st.sec) && streamKey(st.sec, v3Args(s.req, st.sec, secs.get(0).equals(st.sec))).equals(st.key);
    }

    private boolean wantedStream(V3Stream st) {
        for (NetSub<?> s : subs) if (usesStream(s, st)) return true;
        return false;
    }

    private void emitStream(V3Stream st) {
        for (NetSub<?> s : List.copyOf(subs)) if (usesStream(s, st)) emitMerged(s);
    }

    private void emitStreamError(V3Stream st, Result<?> r) {
        for (NetSub<?> s : List.copyOf(subs)) {
            List<String> secs = v3Sections(s.req);
            if (secs != null && secs.get(0).equals(st.sec) && usesStream(s, st)) emitResult(s, r);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> void emitResult(NetSub<T> s, Result<?> r) { s.emit((Result<T>) r); }

    private void emitMerged(NetSub<?> s) {
        List<String> secs = v3Sections(s.req);
        if (secs == null) return;
        Map<String, Map<String, Object>> parts = new LinkedHashMap<>();
        Map<String, Object> args = v3Args(s.req);
        long rev = -1;
        for (int i = 0; i < secs.size(); i++) {
            V3Stream st = streams.get(streamKey(secs.get(i), i == 0 ? args : v3Args(s.req, secs.get(i), false)));
            if (st == null || st.state == null) {
                if (i == 0) return;
                continue;
            }
            parts.put(secs.get(i), st.state);
            if (i == 0) rev = st.rev;
        }
        Result<?> r;
        try {
            Object v = mapSection(s.req, parts);
            if (v instanceof SectionData sd) v = new SectionData(sd.sectionId(), sd.version(), sd.data(), rev);
            r = Result.available(v, now(), rev, Source.SERVER);
        } catch (MappedError e) {
            r = e.result;
        } catch (RuntimeException e) {
            r = Result.error(InspectorError.of(ErrorCode.MALFORMED, "cannot map " + s.req.name() + ": " + e), Source.SERVER);
        }
        emitResult(s, r);
    }

    private void closeStream(V3Stream st) {
        st.ended = true;
        streams.remove(st.key);
        streamsBySid.remove(st.sid);
        if (st.sid > 0) send("v3.unsub", new LinkedHashMap<>(Map.of("sid", st.sid)));
    }

    /** Unsubscribes server streams nobody needs anymore (bounded server work). */
    private void releaseStreams() {
        if (!v3) return;
        for (V3Stream st : List.copyOf(streams.values())) if (!st.ended && st.sid > 0 && !wantedStream(st)) closeStream(st);
    }

    // ------------------------------------------------------------------ commands (client side, any server)

    private Result<?> commands(Request<?> req) {
        CommandTree tree = opt.commandTree == null ? null : opt.commandTree.current();
        if (tree == null) return Result.unavailable(opt.commandTree == null ? "no command tree source attached" : "no command tree synced yet", Source.CLIENT);
        CommandDocs docs = knowledge.commandDocs();
        long t = now();
        if (req instanceof Request.Tree) return Result.available(tree, t, tree.revision(), Source.CLIENT);
        if (req instanceof Request.CommandSearch cs) return Result.available(CommandCatalog.search(tree, docs, cs.text(), cs.locale(), cs.limit(), knowledge::synonymsOf), t, tree.revision(), Source.CLIENT);
        if (req instanceof Request.Suggestions sg) return Result.available(CommandCatalog.suggest(tree, sg.input(), sg.cursor(), Map.of()), t, tree.revision(), Source.CLIENT);
        if (req instanceof Request.Form fm) {
            var form = CommandForms.describe(tree, fm.tokens(), docs);
            return form == null ? Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no such command path"), Source.CLIENT) : Result.available(form, t, tree.revision(), Source.CLIENT);
        }
        if (req instanceof Request.CommandPreview cp) return Result.available(commandPreview(tree, docs, cp.commandLine()), t, tree.revision(), Source.CLIENT);
        if (req instanceof Request.CommandRun run) {
            ActionPreview pv = commandPreview(tree, docs, run.commandLine());
            if (!pv.allowed()) return Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, pv.refusal()), Source.CLIENT);
            if (pv.risk().needsConfirmation() && (run.confirmation() == null
                    || !tokens.consume(run.confirmation().token(), playerName, "command", Map.of("line", run.commandLine()), t))) {
                return Result.error(InspectorError.of(ErrorCode.CONFIRMATION_REQUIRED, "preview the command and pass its confirmation"), Source.CLIENT);
            }
            if (opt.commandSender == null) return Result.unavailable("no command sender attached", Source.CLIENT);
            String line = run.commandLine().startsWith("/") ? run.commandLine().substring(1) : run.commandLine();
            boolean sent = opt.commandSender.sendAsPlayer(line);
            if (!sent) return Result.error(InspectorError.of(ErrorCode.DISCONNECTED, "not in a game"), Source.CLIENT);
            return Result.available(new ActionResult("command", null, ActionResult.Outcome.SENT_RESULT_UNKNOWN, true,
                    "sent as the player; the result is shown by the game (chat)", "", "", false), t, tree.revision(), Source.CLIENT);
        }
        return Result.unavailable("not a command request", Source.CLIENT);
    }

    private ActionPreview commandPreview(CommandTree tree, CommandDocs docs, String line) {
        CommandCatalog.Parse p = CommandCatalog.parse(tree, line);
        CommandDoc d = p.complete() ? docs.forPath(p.canonical()) : null;
        RiskClass risk = d == null ? RiskClass.UNKNOWN : d.risk();
        boolean allowed = p.complete() && p.executable();
        Map<String, String> params = Map.of("line", line);
        String token = allowed && risk.needsConfirmation() ? tokens.issue(playerName, "command", params, now()) : null;
        List<String> eff = new ArrayList<>();
        eff.add("sent as the player through the normal game path; the server checks the player's rights");
        if (d == null) eff.add("documentation not provided by the developer — risk UNKNOWN: review before running");
        return new ActionPreview("command", params, risk, allowed, allowed ? null : p.error(), eff, token, token == null ? 0 : tokens.expiry(now()));
    }

    /** Own player name (shown in the access profile; the binding sets it after login). */
    public void setPlayerName(String name) { exec.execute(() -> playerName = name == null ? "" : name); }
}
