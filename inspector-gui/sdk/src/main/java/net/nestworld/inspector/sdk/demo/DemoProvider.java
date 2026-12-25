package net.nestworld.inspector.sdk.demo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.SdkVersion;
import net.nestworld.inspector.sdk.commands.CommandCatalog;
import net.nestworld.inspector.sdk.commands.CommandDocs;
import net.nestworld.inspector.sdk.commands.CommandForms;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.commands.ArgumentKind;
import net.nestworld.inspector.sdk.internal.ConfirmationTokens;
import net.nestworld.inspector.sdk.internal.Images;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.InspectorProvider;
import net.nestworld.inspector.sdk.spi.OwnershipPolicy;
import net.nestworld.inspector.sdk.spi.OwnershipProvider;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/**
 * Local demo data source (INS-005). Clearly marked ({@code info().demo() == true}, every result {@code Source.DEMO}).
 * It has no transport and no reference to any network or game class: it technically cannot run a real server
 * action — "actions" change only this object's in-memory state.
 *
 * <p>Deterministic: fixed seed + {@link DemoClock#manual} → identical data for identical steps. Controls:
 * {@link #controls()} (scenario, profile, clock, latency, failure injection, disconnect, revoke, team change).
 *
 * <p>Threading: with a manual clock, delayed answers and subscription pushes happen inside
 * {@link Controls#advance}; with the system clock a daemon thread pumps every 50 ms. Callbacks run on that thread
 * (the {@code Inspector} facade moves them to the GUI thread).
 */
public final class DemoProvider implements InspectorProvider {
    private final DemoClock clock;
    private final DemoWorld world;
    private final DemoOwnership ownership = new DemoOwnership();
    private final DemoWorldMap map;
    private final DemoTelemetry telemetry;
    private final CommandDocs docs = DemoCatalog.docs();
    /** Built-in public help (the real Core pack bundled in the SDK) + the demo article; filtered by the demo profile. */
    private final net.nestworld.inspector.sdk.knowledge.KnowledgeStore knowledge = net.nestworld.inspector.sdk.knowledge.KnowledgeStore.withBuiltIn(null);
    private final ConfirmationTokens tokens = new ConfirmationTokens(60_000);
    private final Map<String, SettingInfo> settings = DemoCatalog.settings();
    private final Set<String> pinnedMods = new java.util.TreeSet<>();
    private final CopyOnWriteArrayList<Consumer<ConnectionState>> sessionListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Sub<?>> subs = new CopyOnWriteArrayList<>();
    private final PriorityQueue<Delayed> delayed = new PriorityQueue<>(Comparator.comparingLong(Delayed::due).thenComparingLong(Delayed::seq));
    private final Map<String, Object> replies = new LinkedHashMap<>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object> e) { return size() > 64; }
    };
    private final long startMs;
    private final ScheduledExecutorService pump;
    private final Controls controls = new Controls();
    /** SDK 0.2.0: mirrors of the server's v3 behaviours (limits, settings history, metric evaluation). */
    public static final int MAX_SUBSCRIPTIONS = 8;
    private final List<SettingHistoryEntry> settingsHistory = new ArrayList<>();
    private final Map<String, net.nestworld.inspector.sdk.internal.MetricRules> metricRules = new HashMap<>();
    private final Map<String, List<MetricInfo>> metricCache = new HashMap<>();
    private long metricSampledAt = Long.MIN_VALUE;

    private volatile DemoScenario scenario = DemoScenario.NORMAL;
    private volatile Profile profile = Profile.ADMINISTRATOR;
    private volatile long epoch = 1, permRevision = 1, settingsRevision = 1000, treeRevision = 1, seq;
    private volatile ConnectionState.Status status = ConnectionState.Status.READY;
    private volatile long latencyMs;
    private volatile int failNext;
    private volatile ErrorCode failCode = ErrorCode.INJECTED_FAILURE;
    private volatile long revokeAtMs = -1;
    private volatile boolean closed;
    private volatile boolean historyWiped;
    private volatile boolean regionSplit;
    private volatile long splitRevision = -1;

    private record Delayed(long due, long seq, Runnable task) {}

    private final class Sub<T> implements Subscription {
        final Request<T> req;
        final Consumer<Result<T>> listener;
        volatile boolean closedSub;
        long lastPushMs = Long.MIN_VALUE;

        Sub(Request<T> req, Consumer<Result<T>> listener) {
            this.req = req;
            this.listener = listener;
        }

        volatile boolean rejected;

        void push() {
            if (closedSub || closed || rejected) return;
            Result<T> r;
            synchronized (DemoProvider.this) { r = answer(req); }
            if (!closedSub) listener.accept(r);
        }

        @Override
        public void close() {
            closedSub = true;
            subs.remove(this);
        }

        @Override
        public boolean isClosed() { return closedSub; }
    }

    /** Demo with seed 42 and a manual clock at a fixed instant. */
    public DemoProvider() { this(42, DemoClock.manual(1_766_400_000_000L)); }

    public DemoProvider(long seed, DemoClock clock) {
        this.clock = clock;
        this.world = new DemoWorld(seed);
        this.map = new DemoWorldMap(world, ownership);
        this.telemetry = new DemoTelemetry(world, map);
        this.startMs = clock.now();
        if (clock.isManual()) {
            pump = null;
        } else {
            pump = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "NestWorld-Inspector-Demo");
                t.setDaemon(true);
                return t;
            });
            pump.scheduleAtFixedRate(this::pumpSafely, 50, 50, TimeUnit.MILLISECONDS);
        }
    }

    public Controls controls() { return controls; }

    /** The demo's ownership adapter (INS-023 contract demonstration). */
    public OwnershipProvider ownership() { return ownership; }

    // ------------------------------------------------------------------ InspectorProvider

    @Override
    public ProviderInfo info() {
        return new ProviderInfo(ProviderInfo.Kind.DEMO, true, SdkVersion.VERSION, "DEMO 47.4.665-demo", SdkVersion.PROTOCOL_MAX,
                Set.of("overview", "regions", "history", "machines.top", "lookAt", "pins", "settings.list", "settings.apply",
                        "commands", "actions", "knowledge", "diagnostics", "access", "map.area", "objects", "tasks"));
    }

    @Override
    public ConnectionState connection() {
        return new ConnectionState(status, epoch, "demo://local", "minecraft:overworld", "DEMO: " + scenario.description);
    }

    @Override
    public <T> CompletableFuture<Result<T>> request(Request<T> request) {
        CompletableFuture<Result<T>> f = new CompletableFuture<>();
        if (closed) {
            f.complete(Result.error(InspectorError.of(ErrorCode.DISCONNECTED, "demo provider closed"), Source.DEMO));
            return f;
        }
        long reqEpoch = epoch;
        Runnable work = () -> {
            if (f.isDone()) return;
            if (reqEpoch != epoch) {
                f.complete(Result.error(InspectorError.of(ErrorCode.STALE_SESSION, "demo session changed"), Source.DEMO));
                return;
            }
            Result<T> r;
            synchronized (this) {
                if (failNext > 0) {
                    failNext--;
                    r = Result.error(InspectorError.of(failCode, "injected by DemoProvider"), Source.DEMO);
                } else {
                    try {
                        r = answer(request);
                    } catch (RuntimeException e) {
                        r = Result.error(InspectorError.of(ErrorCode.SERVER_ERROR, "demo: " + e), Source.DEMO);
                    }
                }
            }
            f.complete(r);
        };
        if (latencyMs <= 0) work.run(); else schedule(latencyMs, work);
        return f;
    }

    @Override
    public <T> Subscription subscribe(Request<T> request, Consumer<Result<T>> listener) {
        Sub<T> s = new Sub<>(request, listener);
        long streams = subs.stream().filter(x -> !(x.req instanceof Request.Access) && !(x.req instanceof Request.Tree) && !x.rejected).count();
        if (!(request instanceof Request.Access) && !(request instanceof Request.Tree) && streams >= MAX_SUBSCRIPTIONS) {
            // same limit as the server (v3 too_many_subscriptions): refused once, never pushed
            s.rejected = true;
            subs.add(s);
            listener.accept(Result.error(InspectorError.of(ErrorCode.RATE_LIMITED, "demo: subscription limit " + MAX_SUBSCRIPTIONS + " reached",
                    Map.of("serverError", "too_many_subscriptions", "limit", Integer.toString(MAX_SUBSCRIPTIONS))), Source.DEMO));
            return s;
        }
        subs.add(s);
        s.lastPushMs = clock.now();
        s.push();
        return s;
    }

    @Override
    public void addSessionListener(Consumer<ConnectionState> listener) { sessionListeners.add(listener); }

    @Override
    public void close() {
        closed = true;
        for (Sub<?> s : subs) s.close();
        if (pump != null) pump.shutdownNow();
    }

    // ------------------------------------------------------------------ pump

    private synchronized void schedule(long delay, Runnable r) { delayed.add(new Delayed(clock.now() + delay, seq++, r)); }

    private void pumpSafely() {
        try {
            pump();
        } catch (RuntimeException e) {
            // demo must never kill its own thread
        }
    }

    private void pump() {
        long now = clock.now();
        while (true) {
            Delayed d;
            synchronized (this) {
                d = delayed.peek();
                if (d == null || d.due > now) break;
                delayed.poll();
            }
            d.task.run();
        }
        if (revokeAtMs >= 0 && now >= revokeAtMs) {
            revokeAtMs = -1;
            setProfile(Profile.PLAYER);
        }
        for (Sub<?> s : subs) {
            long period = s.req instanceof Request.RegionList ? 2000 : 1000;
            if (now - s.lastPushMs >= period) {
                s.lastPushMs = now;
                s.push();
            }
        }
    }

    private void sessionChanged() {
        epoch++;
        ConnectionState st = connection();
        for (Consumer<ConnectionState> l : sessionListeners) l.accept(st);
        for (Sub<?> s : subs) s.push();
    }

    private synchronized void setProfile(Profile p) {
        if (p == profile) return;
        profile = p;
        permRevision++;
        treeRevision++;
        sessionChanged();
    }

    // ------------------------------------------------------------------ answers

    private AccessProfile access() {
        Set<Permission> perms = scenario == DemoScenario.ACCESS_DENIED ? Set.of(Permission.VIEW_SELF) : Profiles.defaults(profile);
        return new AccessProfile(DemoWorld.NAMES.get(DemoWorld.ALEX), scenario == DemoScenario.ACCESS_DENIED ? Profile.PLAYER : profile, -1, perms,
                ownership.scopes(), permRevision, "DEMO profile " + profile + " (chosen in the demo controls, not granted by any server)");
    }

    private <T> Result<T> ok(T v) { return Result.available(v, clock.now(), epoch, Source.DEMO); }

    private static <T> Result<T> denied(Permission p) {
        return Result.denied(InspectorError.of(ErrorCode.PERMISSION, "demo: needs " + p, Map.of("need", p.name())), Source.DEMO);
    }

    @SuppressWarnings("unchecked")
    private <T> Result<T> answer(Request<T> req) {
        if (status == ConnectionState.Status.DISCONNECTED) {
            return Result.error(InspectorError.of(ErrorCode.DISCONNECTED, "demo: disconnected"), Source.DEMO);
        }
        AccessProfile me = access();
        long now = clock.now();
        DemoScenario sc = scenario;
        Object v;
        if (req instanceof Request.Access) {
            v = me;
        } else if (req instanceof Request.Overview) {
            if (!me.has(Permission.VIEW_SERVER) && !me.has(Permission.VIEW_PUBLIC_METRICS)) return denied(Permission.VIEW_PUBLIC_METRICS);
            ServerOverview o = world.overview(sc, now, startMs);
            if (!me.has(Permission.VIEW_SERVER)) {
                PublicStatus ps = publicStatus(me, sc, now);
                // public part only: TPS/MSPT/visible players; no players' positions, no dimensions, no infrastructure
                MemoryInfo u = MemoryInfo.unknown();
                o = new ServerOverview("", -1, ps.tps(), ps.mspt(), Measure.unknown("ms"), Measure.unknown("ms"),
                        Measure.unknown("ms"), Measure.unknown("ms"), Measure.unknown("ms"), Measure.unknown("ms"), u, (int) ps.visiblePlayers().orElse(-1),
                        List.of(), List.of(), List.of(), -1, ServerOverview.tickHealth(ps.tps(), ps.mspt()));
            }
            Result<ServerOverview> r = ok(o);
            if (sc == DemoScenario.STALE_DATA) r = new Result<>(Availability.STALE, o, null, now - 300_000, epoch, Source.DEMO);
            return (Result<T>) r;
        } else if (req instanceof Request.History h) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            if (h.tier() < 0 || h.tier() > 2) return Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, "tier 0..2"), Source.DEMO);
            if (historyWiped || sc == DemoScenario.EMPTY) {
                return (Result<T>) ok(new MetricHistory(h.tier(), h.tier() == 0 ? 1 : h.tier() == 1 ? 10 : 60, now / 1000, Map.of()));
            }
            v = world.history(sc, h.tier(), now);
        } else if (req instanceof Request.RegionList rl) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            v = regionPage(rl.query(), now);
        } else if (req instanceof Request.RegionDetailsOf rd) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            RegionSummary found = null;
            for (RegionSummary r : world.regions(sc, now / 1000)) if (r.regionId().equals(rd.id())) found = r;
            if (found == null) return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no region " + rd.id()), Source.DEMO);
            v = world.details(sc, found, now / 1000);
        } else if (req instanceof Request.MachineTop mt) {
            return (Result<T>) machines(mt.query(), me, now);
        } else if (req instanceof Request.LookAt la) {
            v = lookAt(la, me);
            if (v == null) return denied(Permission.VIEW_OWN_MACHINES);
        } else if (req instanceof Request.Pins) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            List<MachinePinState.Pin> mods = new ArrayList<>();
            for (String m : pinnedMods) mods.add(new MachinePinState.Pin(m, "session", "inspector: " + me.playerName(), true, ""));
            v = new MachinePinState(mods, List.of(new MachinePinState.Pin("demo_mod:broken_machine", "auto", "", false, "5 tick errors")),
                    List.of(), 2, false);
        } else if (req instanceof Request.Tree) {
            v = DemoCatalog.tree(treeRevision, me.has(Permission.VIEW_SERVER));
        } else if (req instanceof Request.CommandSearch cs) {
            v = CommandCatalog.search(DemoCatalog.tree(treeRevision, me.has(Permission.VIEW_SERVER)), docs, cs.text(), cs.locale(), cs.limit(),
                    knowledge::synonymsOf);
        } else if (req instanceof Request.Suggestions sg) {
            Map<ArgumentKind, List<String>> known = new HashMap<>();
            known.put(ArgumentKind.DIMENSION, List.of(DemoWorld.DIMS));
            known.put(ArgumentKind.PLAYER, List.copyOf(DemoWorld.NAMES.values()));
            known.put(ArgumentKind.ENTITY, List.of("@a", "@p", "@s", "@e"));
            v = CommandCatalog.suggest(DemoCatalog.tree(treeRevision, me.has(Permission.VIEW_SERVER)), sg.input(), sg.cursor(), known);
        } else if (req instanceof Request.Form fm) {
            v = CommandForms.describe(DemoCatalog.tree(treeRevision, me.has(Permission.VIEW_SERVER)), fm.tokens(), docs);
            if (v == null) return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no such command path"), Source.DEMO);
        } else if (req instanceof Request.CommandPreview cp) {
            v = commandPreview(cp.commandLine(), me, now);
        } else if (req instanceof Request.CommandRun run) {
            return (Result<T>) commandRun(run, me, now);
        } else if (req instanceof Request.Actions) {
            List<ActionDescriptor> out = new ArrayList<>();
            for (ActionDescriptor a : DemoCatalog.actions()) {
                boolean ok = me.has(a.permission());
                out.add(new ActionDescriptor(a.id(), a.category(), a.parameters(), a.permission(), a.risk(), ok, ok ? null : "permission", a.impact()));
            }
            v = out;
        } else if (req instanceof Request.ActionPreviewOf ap) {
            v = actionPreview(ap.actionId(), ap.parameters(), me, now);
            if (v == null) return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "unknown action " + ap.actionId()), Source.DEMO);
        } else if (req instanceof Request.ActionRun ar) {
            return (Result<T>) actionRun(ar, me, now);
        } else if (req instanceof Request.SettingsList sl) {
            if (!me.has(Permission.VIEW_SETTINGS)) return denied(Permission.VIEW_SETTINGS);
            List<SettingInfo> l = new ArrayList<>();
            for (SettingInfo s : settings.values()) {
                if (sl.section() == null || sl.section().equals(s.section())) l.add(me.has(Permission.CHANGE_SETTINGS) ? s : readOnlyView(s));
            }
            v = new SettingsSnapshot(settingsRevision, l, true, null);
        } else if (req instanceof Request.SettingsWrite sw) {
            return (Result<T>) settingsWrite(sw, me);
        } else if (req instanceof Request.ArticleOf ao) {
            // technical articles are for administrators, the demo's own one too
            boolean tech = net.nestworld.inspector.sdk.knowledge.KnowledgeStore.audienceAllows(me.profile().name(), "ADMINISTRATOR");
            Article a = tech ? DemoCatalog.article(ao.id(), ao.locale()) : null;
            if (a == null) {
                String aud = knowledge.audienceOf(ao.id());
                // an article the profile may not read is reported exactly like a missing one
                if (aud != null && net.nestworld.inspector.sdk.knowledge.KnowledgeStore.audienceAllows(me.profile().name(), aud)) {
                    a = knowledge.article(ao.id(), ao.locale());
                }
            }
            if (a == null) return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no article " + ao.id()), Source.DEMO);
            v = a;
        } else if (req instanceof Request.ArticleCategories ac) {
            v = knowledge.categories(ac.locale(), me.profile().name());
        } else if (req instanceof Request.ArticleSearch as) {
            List<ArticleSummary> out = new ArrayList<>();
            Article a = DemoCatalog.article("demo.tps-drop", as.locale());
            String q = as.text() == null ? "" : as.text().toLowerCase(Locale.ROOT);
            if (net.nestworld.inspector.sdk.knowledge.KnowledgeStore.audienceAllows(me.profile().name(), "ADMINISTRATOR")
                    && (q.isEmpty() || a.title().toLowerCase(Locale.ROOT).contains(q) || a.synonyms().stream().anyMatch(s -> s.contains(q)))) {
                out.add(new ArticleSummary(a.id(), a.locale(), a.title(), a.category(), a.version()));
            }
            out.addAll(knowledge.search(as.text(), as.locale(), 50, me.profile().name()));
            v = out;
        } else if (req instanceof Request.Image im && !DemoCatalog.TPS_GRAPH.id().equals(im.ref().id())) {
            try {
                byte[] png = knowledge.image(im.ref(), null, me.profile().name()).join();
                String err = Images.validatePng(png, im.ref());
                if (err != null) return Result.error(InspectorError.of(ErrorCode.MALFORMED, err), Source.DEMO);
                v = png;
            } catch (RuntimeException e) {
                return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no image"), Source.DEMO);
            }
        } else if (req instanceof Request.Image im) {
            byte[] png = DemoCatalog.resource("tps-drop-graph.png");
            String err = Images.validatePng(png, im.ref());
            if (err != null) return Result.error(InspectorError.of(ErrorCode.MALFORMED, err), Source.DEMO);
            v = png;
        } else if (req instanceof Request.ActiveIssues) {
            boolean staff = me.has(Permission.VIEW_SERVER);
            if (!staff && !me.has(Permission.VIEW_OWN_MACHINES)) return denied(Permission.VIEW_OWN_MACHINES);
            v = world.issues(sc, now, !staff);
        } else if (req instanceof Request.MapArea ma) {
            if (!me.has(Permission.VIEW_SERVER) && !me.has(Permission.VIEW_OWN_MACHINES)) return denied(Permission.VIEW_OWN_MACHINES);
            try {
                v = map.map(sc, ma.query(), me, now, regionSplit, splitRevision);
            } catch (IllegalArgumentException e) {
                return Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, e.getMessage()), Source.DEMO);
            }
        } else if (req instanceof Request.ObjectOf oo) {
            v = map.object(oo.ref(), Math.max(1, Math.min(4096, oo.maxBlocks())), me, sc, now, now / 50);
            if (v == null) return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no such object or not visible to you: " + oo.ref()), Source.DEMO);
        } else if (req instanceof Request.ObjectsAt at) {
            v = map.at(at.dimension(), at.x(), at.y(), at.z(), me, sc, now, now / 50);
        } else if (req instanceof Request.Executors) {
            if (!me.has(Permission.VIEW_EXECUTORS)) return denied(Permission.VIEW_EXECUTORS);
            v = map.executors(sc, now);
        } else if (req instanceof Request.Tasks tq) {
            if (!me.has(Permission.VIEW_EXECUTORS)) return denied(Permission.VIEW_EXECUTORS);
            v = map.tasks(sc, tq.query(), now);
        } else if (req instanceof Request.Limits) {
            v = new ProtocolLimits(SdkVersion.PROTOCOL_MAX, DEMO_LIMITS);
        } else if (req instanceof Request.Sections) {
            List<SectionInfo> out = new ArrayList<>();
            for (SectionInfo si : DEMO_SECTIONS) if (me.has(si.permission())) out.add(si);
            v = out;
        } else if (req instanceof Request.PublicStatusOf) {
            if (!me.has(Permission.VIEW_PUBLIC_METRICS)) return denied(Permission.VIEW_PUBLIC_METRICS);
            v = publicStatus(me, sc, now);
        } else if (req instanceof Request.Metrics) {
            if (!me.has(Permission.VIEW_PUBLIC_METRICS)) return denied(Permission.VIEW_PUBLIC_METRICS);
            v = metrics(me, sc, now);
        } else if (req instanceof Request.SettingsHistory sh) {
            if (!me.has(Permission.VIEW_SETTINGS)) return denied(Permission.VIEW_SETTINGS);
            List<SettingHistoryEntry> out = new ArrayList<>();
            for (int i = settingsHistory.size() - 1; i >= 0 && out.size() < Math.max(1, Math.min(256, sh.max())); i--) out.add(settingsHistory.get(i));
            v = out;
        } else if (req instanceof Request.Section sec) {
            return (Result<T>) section(sec, me, sc, now);
        // ---- SDK 0.3.0 mirrors of the Core telemetry sections (same permissions as the server sections)
        } else if (req instanceof Request.ServerDetailsOf) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            v = telemetry.server(sc, now, startMs);
        } else if (req instanceof Request.Rounds ro) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            v = telemetry.rounds(sc, ro.dimension(), ro.region(), ro.windowSeconds());
        } else if (req instanceof Request.Threads) {
            if (!me.has(Permission.VIEW_EXECUTORS)) return denied(Permission.VIEW_EXECUTORS);
            v = telemetry.threads(sc, now);
        } else if (req instanceof Request.MainDepsOverview) {
            if (!me.has(Permission.VIEW_ALL_MACHINES)) return denied(Permission.VIEW_ALL_MACHINES);
            v = telemetry.mainDeps(sc);
        } else if (req instanceof Request.MainDepsGraph g) {
            if (!me.has(Permission.VIEW_ALL_MACHINES)) return denied(Permission.VIEW_ALL_MACHINES);
            v = telemetry.graph(sc, g.page(), g.size());
        } else if (req instanceof Request.SleepState) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            v = telemetry.sleep(sc);
        } else if (req instanceof Request.QuarantineState) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            v = telemetry.quarantine(sc, me);
        } else if (req instanceof Request.TelemetryHistory th) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            if (th.tier() < 0 || th.tier() > 3) return Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, "tier 0..3"), Source.DEMO);
            v = telemetry.telemetry(sc, th.tier(), th.series(), th.maxPoints(), now);
        } else if (req instanceof Request.HistoryCompare hc) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            if (hc.aTo() < hc.aFrom() || hc.bTo() < hc.bFrom()) return Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, "from ≤ to"), Source.DEMO);
            v = telemetry.compare(sc, hc.series(), hc.aFrom(), hc.aTo(), hc.bFrom(), hc.bTo());
        } else if (req instanceof Request.TelemetryEvents te) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            v = telemetry.events(sc, te.sinceMillis(), te.kind(), Math.max(1, Math.min(512, te.max())), now);
        } else if (req instanceof Request.ExplainState ex) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            v = telemetry.explain(sc, now, ex.windowSeconds());
        } else if (req instanceof Request.Incidents) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            v = telemetry.incidents(sc, now);
        } else if (req instanceof Request.IncidentPartOf ip) {
            if (!me.has(Permission.VIEW_SERVER)) return denied(Permission.VIEW_SERVER);
            IncidentPart p = telemetry.incident(sc, ip.id(), ip.part() == null ? "summary" : ip.part(), me, now);
            if (p == null) return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "no incident " + ip.id()), Source.DEMO);
            if ("DENIED".equals(p.part())) return denied(Permission.VIEW_ADMIN_LOGS);
            v = p;
        } else if (req instanceof Request.BlockContextOf bc) {
            BlockInspection b = lookAt(new Request.LookAt(bc.dimension(), bc.x(), bc.y(), bc.z(), bc.maxDistance()), me);
            if (b == null) return denied(Permission.VIEW_OWN_MACHINES);
            v = telemetry.block(b, me);
        } else {
            return Result.unavailable("demo does not implement " + req.name(), Source.DEMO);
        }
        return (Result<T>) ok(v);
    }

    // ---- SDK 0.2.0 mirrors of protocol v3

    private static final Map<String, Long> DEMO_LIMITS = Map.ofEntries(Map.entry("maxC2S", 8192L), Map.entry("maxS2C", 524288L),
            Map.entry("reqPerSecond", 10L), Map.entry("reqBurst", 20L), Map.entry("costBurst", 20L), Map.entry("costPerSecond", 10L),
            Map.entry("maxInflight", 4L), Map.entry("maxStreams", (long) MAX_SUBSCRIPTIONS), Map.entry("minPeriodMs", 1000L),
            Map.entry("outMaxFrames", 32L), Map.entry("outMaxBytes", 1048576L), Map.entry("defaultTimeoutMs", 5000L),
            Map.entry("maxTimeoutMs", 30000L), Map.entry("confirmTtlMs", 60000L), Map.entry("writeBurst", 2L), Map.entry("writeEveryMs", 2000L),
            Map.entry("maxChanges", 16L));

    private static final List<SectionInfo> DEMO_SECTIONS = List.of(
            new SectionInfo("core.access", 1, Permission.VIEW_SELF, true, 1, 1000, true),
            new SectionInfo("core.public", 1, Permission.VIEW_PUBLIC_METRICS, true, 1, 1000, false),
            new SectionInfo("core.metrics", 1, Permission.VIEW_PUBLIC_METRICS, true, 1, 1000, false),
            new SectionInfo("core.actions", 1, Permission.VIEW_SELF, true, 1, 5000, true),
            new SectionInfo("core.own.blocks", 1, Permission.VIEW_OWN_MACHINES, true, 3, 2000, true),
            new SectionInfo("core.overview", 1, Permission.VIEW_SERVER, true, 2, 1000, false),
            new SectionInfo("core.players", 1, Permission.VIEW_PLAYER_POSITIONS, true, 1, 1000, false),
            new SectionInfo("core.regions", 1, Permission.VIEW_SERVER, true, 2, 2000, false),
            new SectionInfo("core.settings", 1, Permission.VIEW_SETTINGS, true, 2, 2000, false),
            new SectionInfo("core.settings.history", 1, Permission.VIEW_SETTINGS, true, 1, 2000, false),
            new SectionInfo("core.audit", 1, Permission.VIEW_ADMIN_LOGS, true, 1, 2000, false),
            // SDK 0.3.0 telemetry sections (same ids/permissions as the Core)
            new SectionInfo("core.server", 1, Permission.VIEW_SERVER, true, 2, 1000, false),
            new SectionInfo("core.region", 1, Permission.VIEW_SERVER, true, 3, 2000, false),
            new SectionInfo("core.rounds", 1, Permission.VIEW_SERVER, true, 2, 2000, false),
            new SectionInfo("core.threads", 1, Permission.VIEW_EXECUTORS, true, 3, 2000, false),
            new SectionInfo("core.maindeps", 1, Permission.VIEW_ALL_MACHINES, true, 3, 5000, false),
            new SectionInfo("core.machines", 1, Permission.VIEW_ALL_MACHINES, true, 3, 2000, false),
            new SectionInfo("core.block", 1, Permission.VIEW_SELF, false, 2, 1000, true),
            new SectionInfo("core.sleep", 1, Permission.VIEW_SERVER, true, 1, 2000, false),
            new SectionInfo("core.quarantine", 1, Permission.VIEW_SERVER, true, 1, 2000, false),
            new SectionInfo("core.telemetry", 1, Permission.VIEW_SERVER, true, 3, 5000, false),
            new SectionInfo("core.diagnostics", 1, Permission.VIEW_SERVER, true, 3, 5000, false),
            new SectionInfo("core.incidents", 1, Permission.VIEW_SERVER, true, 2, 5000, false),
            // SDK 0.4.0
            new SectionInfo("core.map", 1, Permission.VIEW_SELF, true, 3, 2000, true),
            new SectionInfo("core.object", 1, Permission.VIEW_SELF, true, 2, 2000, true));

    private static MetricInfo.Thresholds th(String dir, double w, double c, double wr, double cr, int sustain) {
        return new MetricInfo.Thresholds(dir, w, c, wr, cr, sustain);
    }

    private final java.util.Set<String> publicOff = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Same rule as the Core: switches bind players, not staff; one demo player is hidden, so players see one less than staff. */
    private PublicStatus publicStatus(AccessProfile me, DemoScenario sc, long now) {
        ServerOverview o = world.overview(sc, now, startMs);
        boolean staff = me.has(Permission.VIEW_SERVER);
        java.util.Set<String> off = staff ? java.util.Set.of() : java.util.Set.copyOf(publicOff);
        Map<String, String> no = new HashMap<>();
        if (!off.contains("tps") && !o.tps().isKnown()) no.put("tps", "not measured yet");
        if (!off.contains("mspt") && !o.msptMean().isKnown()) no.put("mspt", "not measured yet");
        return new PublicStatus(off.contains("tps") ? Measure.unknown("tps") : o.tps(), off.contains("mspt") ? Measure.unknown("ms") : o.msptMean(),
                off.contains("ping") ? Measure.unknown("ms") : Measure.of(42, "ms"),
                off.contains("players") ? Measure.unknown("count") : Measure.of(Math.max(1, o.playerCount() - 1), "count"), off, no);
    }

    /** Demo metric registry: the same ids, units, thresholds and evaluation rule as the Core; values from the demo world. */
    private List<MetricInfo> metrics(AccessProfile me, DemoScenario sc, long now) {
        if (metricSampledAt != now) {
            metricSampledAt = now;
            metricCache.clear();
        }
        boolean staff = me.has(Permission.VIEW_SERVER);
        String key = staff ? "staff" : "public" + new java.util.TreeSet<>(publicOff);
        List<MetricInfo> cached = metricCache.get(key);
        if (cached != null) return cached;
        ServerOverview o = world.overview(sc, now, startMs);
        List<MetricInfo> out = new ArrayList<>();
        out.add(metric("core.tick.tps", "Server TPS", "tps", "1000 / mean tick interval, capped at 20", "20 TPS is the target rate of a Minecraft server",
                th("low", 18, 15, Double.NaN, Double.NaN, 10), o.tps(), now));
        out.add(metric("core.tick.mspt", "Milliseconds per tick", "ms", "mean MAIN tick duration", "≤ 50 ms: the whole tick budget at 20 TPS (1000 ms / 20)",
                th("high", 40, 50, 0.5, 1.0, 10), o.msptMean(), now));
        if (!staff) out.removeIf(m -> publicOff.contains(m.id().equals("core.tick.tps") ? "tps" : "mspt"));
        if (staff) {
            out.add(metric("core.players.online", "Players online", "count", "players connected now (hidden ones too)", null, null,
                    Measure.of(o.playerCount(), "count"), now));
            out.add(metric("core.tick.mspt.max", "Longest tick of the last second", "ms", "max tick duration in the last second", null,
                    th("high", 50, 250, Double.NaN, Double.NaN, 30), o.msptMax(), now));
            out.add(metric("core.cpu.process", "Process CPU load", "percent", "JVM process CPU load", null, null, Measure.unknown("percent"), now));
        }
        out.sort(java.util.Comparator.comparing(MetricInfo::id));
        metricCache.put(key, List.copyOf(out));
        return metricCache.get(key);
    }

    private MetricInfo metric(String id, String name, String unit, String method, String norm, MetricInfo.Thresholds t, Measure v, long now) {
        net.nestworld.inspector.sdk.internal.MetricRules r = metricRules.computeIfAbsent(id, k -> new net.nestworld.inspector.sdk.internal.MetricRules(t));
        Health state = r.sample(v.isKnown() ? v.value() : Double.NaN, Double.NaN, now);
        return new MetricInfo(id, name, unit, "DEMO world", method, "DEMO: invented numbers", 5, now, v, norm, t, null, Measure.unknown(unit),
                List.of(), List.of(), state, r.lastSpike, state == Health.NORMAL || state == Health.UNKNOWN ? 0 : r.lastSince);
    }

    /** Raw sections the demo serves (the shapes follow the Core's v3 payloads). */
    private Result<SectionData> section(Request.Section sec, AccessProfile me, DemoScenario sc, long now) {
        SectionInfo info = null;
        for (SectionInfo si : DEMO_SECTIONS) if (si.id().equals(sec.id())) info = si;
        if (info == null) return Result.unavailable("demo does not serve section " + sec.id(), Source.DEMO);
        if (!me.has(info.permission())) return denied(info.permission());
        Map<String, Object> d = new LinkedHashMap<>();
        switch (sec.id()) {
            case "core.public" -> {
                PublicStatus ps = publicStatus(me, sc, now);
                if (ps.tps().isKnown()) d.put("tps", ps.tps().value());
                if (ps.mspt().isKnown()) d.put("mspt", ps.mspt().value());
                if (ps.pingMs().isKnown()) d.put("ping", (int) ps.pingMs().value());
                if (ps.visiblePlayers().isKnown()) d.put("players", (int) ps.visiblePlayers().value());
                if (!ps.off().isEmpty()) d.put("off", ps.off().stream().sorted().toList());
                if (!ps.unavailable().isEmpty()) d.put("unavailable", ps.unavailable());
            }
            case "core.access" -> {
                d.put("player", me.playerName());
                d.put("profile", me.profile().name());
                d.put("permissions", me.permissions().stream().map(Enum::name).sorted().toList());
                d.put("revision", me.revision());
            }
            case "core.metrics" -> { for (MetricInfo m : metrics(me, sc, now)) d.put(m.id(), m.state().name()); }
            default -> { return Result.unavailable("demo serves section " + sec.id() + " only through its typed request", Source.DEMO); }
        }
        return ok(new SectionData(sec.id(), info.version(), d, epoch));
    }

    private static SettingInfo readOnlyView(SettingInfo s) {
        return new SettingInfo(s.key(), s.provider(), s.section(), s.langKey(), s.description(), s.note(), s.type(), s.min(), s.max(), s.enumValues(),
                s.value(), s.defaultValue(), s.pending(), s.source(), List.of(), s.live(), s.restartOnly(), true,
                Map.of("session", "permission", "persistent", "permission"), s.revision(), s.dependsOn());
    }

    private Page<RegionSummary> regionPage(RegionQuery q, long now) {
        List<RegionSummary> all = new ArrayList<>();
        for (RegionSummary r : world.regions(scenario, now / 1000)) {
            if (q.dimension() != null && !q.dimension().equals(r.dimension())) continue;
            if (r.tickMs().orElse(0) < q.minTickMs()) continue;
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
        return page(all, q.page());
    }

    static <X> Page<X> page(List<X> all, PageRequest p) {
        int from = 0;
        if (p.cursor() != null) {
            try {
                from = Integer.parseInt(p.cursor());
            } catch (NumberFormatException e) {
                from = 0;
            }
        }
        from = Math.max(0, Math.min(from, all.size()));
        int to = Math.min(all.size(), from + p.limit());
        return new Page<>(all.subList(from, to), to < all.size() ? Integer.toString(to) : null, all.size());
    }

    private Result<Page<MachineSummary>> machines(MachineQuery q, AccessProfile me, long now) {
        boolean all = me.has(Permission.VIEW_ALL_MACHINES);
        if (q.scope() == OwnershipScope.SERVER && !all) return denied(Permission.VIEW_ALL_MACHINES);
        if (!all && !me.has(Permission.VIEW_OWN_MACHINES)) return denied(Permission.VIEW_OWN_MACHINES);
        if (q.scope() == OwnershipScope.REGION || q.scope() == OwnershipScope.DIMENSION) {
            if (!all) return Result.denied(InspectorError.of(ErrorCode.PERMISSION,
                    "a region/dimension is not an owner: per-machine data of a region needs VIEW_ALL_MACHINES"), Source.DEMO);
        }
        DemoScenario sc = scenario;
        int n = world.machineCount(sc);
        double mainMs = world.tick(sc, now / 1000).serial();
        String text = DemoWorld.lower(q.textFilter());
        if (q.groupBy() == MachineSummary.Kind.GROUP) {
            return Result.unavailable("group aggregation: use tasks().mainDeps() (section core.maindeps)", Source.DEMO);
        }
        if (q.groupBy() == MachineSummary.Kind.DIMENSION || q.groupBy() == MachineSummary.Kind.REGION || q.groupBy() == MachineSummary.Kind.CHUNK) {
            if (!all) return denied(Permission.VIEW_ALL_MACHINES);
            // like the Core: all-thread decayed chunk cost aggregated by area; share of the sum of all measured chunks
            List<MachineSummary> rows = new ArrayList<>();
            List<RegionSummary> regs = world.regions(sc, now / 1000);
            double total = 0;
            for (RegionSummary r : regs) total += r.tickMs().orElse(0);
            Map<String, double[]> agg = new LinkedHashMap<>();
            for (RegionSummary r : regs) {
                String key = switch (q.groupBy()) {
                    case DIMENSION -> r.dimension();
                    case REGION -> r.dimension() + "#" + r.id();
                    default -> r.dimension() + "@" + r.minChunkX() + "," + r.minChunkZ();
                };
                double[] a = agg.computeIfAbsent(key, k -> new double[2]);
                a[0] += r.tickMs().orElse(0);
                a[1] += r.chunkCount();
            }
            for (Map.Entry<String, double[]> e : agg.entrySet()) {
                String dim = e.getKey().contains("#") ? e.getKey().substring(0, e.getKey().indexOf('#')) : e.getKey().contains("@") ? e.getKey().substring(0, e.getKey().indexOf('@')) : e.getKey();
                rows.add(new MachineSummary(e.getKey(), q.groupBy(), "", "", dim, 0, 0, 0, (long) e.getValue()[1], Measure.of(e.getValue()[0], "ms"),
                        total > 0 ? Measure.of(e.getValue()[0] / total, "ratio") : Measure.unknown("ratio"), "UNKNOWN", null, false, Health.UNKNOWN));
            }
            rows.sort(Comparator.comparingDouble((MachineSummary m) -> -m.msPerTick().orElse(0)));
            int lim = q.page().limit();
            return ok(new Page<>(rows.subList(0, Math.min(lim, rows.size())), rows.size() > lim ? "1" : null, rows.size()));
        }
        if (q.groupBy() != MachineSummary.Kind.INDIVIDUAL) {
            if (!all) return denied(Permission.VIEW_ALL_MACHINES);   // aggregates over everybody reveal others' activity
            Map<String, double[]> agg = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) {
                String[] t = world.typeOf(i, sc);
                String key = q.groupBy() == MachineSummary.Kind.TYPE ? t[1] : t[0];
                if (q.modFilter() != null && !q.modFilter().equals(t[0])) continue;
                if (text != null && !key.contains(text)) continue;
                double[] a = agg.computeIfAbsent(key, k -> new double[2]);
                a[0] += world.cost(i, sc);
                a[1]++;
            }
            List<MachineSummary> rows = new ArrayList<>();
            for (Map.Entry<String, double[]> e : agg.entrySet()) {
                String mod = q.groupBy() == MachineSummary.Kind.MOD ? e.getKey() : e.getKey().substring(0, e.getKey().indexOf(':'));
                double ms = e.getValue()[0];
                rows.add(new MachineSummary((q.groupBy() == MachineSummary.Kind.TYPE ? "type:" : "mod:") + e.getKey(), q.groupBy(),
                        q.groupBy() == MachineSummary.Kind.TYPE ? e.getKey() : "", mod, null, 0, 0, 0, (long) e.getValue()[1],
                        Measure.of(ms, "ms"), Measure.of(ms / mainMs, "share"), "MIXED", null, false,
                        ms > 5 ? Health.CRITICAL : ms > 2 ? Health.WARNING : Health.NORMAL));
            }
            Comparator<MachineSummary> c = switch (q.sort()) {
                case COST -> Comparator.comparingDouble(m -> m.msPerTick().orElse(-1));
                case COUNT -> Comparator.comparingLong(MachineSummary::count);
                case ID -> Comparator.comparing(MachineSummary::id);
            };
            if (q.direction() == SortDirection.DESCENDING) c = c.reversed();
            rows.sort(c);
            return ok(page(rows, q.page()));
        }
        // individual machines: filter by visibility (ownership policy), then sort lazily by index cost
        String viewer = DemoWorld.ALEX;
        int[] cand = new int[n];
        int k = 0;
        for (int i = 0; i < n; i++) {
            String[] t = world.typeOf(i, sc);
            if (q.modFilter() != null && !q.modFilter().equals(t[0])) continue;
            if (text != null && !t[1].contains(text)) continue;
            Optional<OwnershipProvider.Owner> o = world.ownerOf(i, ownership);
            OwnershipPolicy.Visibility vis = OwnershipPolicy.visibility(me, viewer, o);
            if (!OwnershipPolicy.visible(vis)) continue;
            if (q.scope() == OwnershipScope.SELF && vis != OwnershipPolicy.Visibility.OWN
                    && !(vis == OwnershipPolicy.Visibility.ALL && o.isPresent() && o.get().id().equals(viewer))) continue;
            if (q.scope() == OwnershipScope.TEAM && !(o.isPresent() && !"PLAYER".equals(o.get().kind()) && o.get().members().contains(viewer))) continue;
            cand[k++] = i;
        }
        int[] c = java.util.Arrays.copyOf(cand, k);
        int[] order = switch (q.sort()) {
            case COST, COUNT -> world.sortedByCost(sc, c);
            case ID -> c;
        };
        if (q.sort() == MachineQuery.Sort.ID && q.direction() == SortDirection.DESCENDING || q.sort() != MachineQuery.Sort.ID && q.direction() == SortDirection.ASCENDING) {
            for (int a = 0, b = order.length - 1; a < b; a++, b--) { int x = order[a]; order[a] = order[b]; order[b] = x; }
        }
        int from = 0;
        if (q.page().cursor() != null) {
            try { from = Integer.parseInt(q.page().cursor()); } catch (NumberFormatException e) { from = 0; }
        }
        from = Math.max(0, Math.min(from, order.length));
        int to = Math.min(order.length, from + q.page().limit());
        List<MachineSummary> items = new ArrayList<>(to - from);
        for (int j = from; j < to; j++) {
            int i = order[j];
            Optional<OwnershipProvider.Owner> o = world.ownerOf(i, ownership);
            OwnershipPolicy.Visibility vis = OwnershipPolicy.visibility(me, viewer, o);
            String ownerName = o.map(OwnershipProvider.Owner::displayName).orElse(null);
            items.add(world.machine(i, sc, ownerName, o.isPresent() && !"PLAYER".equals(o.get().kind()) && vis != OwnershipPolicy.Visibility.HIDDEN_FOREIGN, mainMs));
        }
        return ok(new Page<>(items, to < order.length ? Integer.toString(to) : null, order.length));
    }

    private BlockInspection lookAt(Request.LookAt la, AccessProfile me) {
        String dim = la.dimension() == null ? "minecraft:overworld" : la.dimension();
        int x = la.dimension() == null ? 120 : la.x(), y = la.dimension() == null ? 64 : la.y(), z = la.dimension() == null ? -330 : la.z();
        Optional<OwnershipProvider.Owner> o = ownership.ownerAt(dim, x, y, z);
        OwnershipPolicy.Visibility vis = OwnershipPolicy.visibility(me, DemoWorld.ALEX, o);
        if (!OwnershipPolicy.visible(vis)) {
            if (me.has(Permission.VIEW_SELF) && !me.has(Permission.VIEW_OWN_MACHINES)) return null;
            return new BlockInspection(false, dim, x, y, z, "", null, "UNKNOWN", RegionSummary.NONE, "", "unknown", 0, List.of(),
                    o.isEmpty() ? "ownership_unknown" : "foreign_claim");
        }
        return new BlockInspection(true, dim, x, y, z, "mekanism:digital_miner", "mekanism:digital_miner", "REGION", 7, "NestWorld-Region-7",
                "interior", 1, pinnedMods.contains("mekanism") ? List.of("mod:session") : List.of(), null);
    }

    private ActionPreview commandPreview(String line, AccessProfile me, long now) {
        CommandTree tree = DemoCatalog.tree(treeRevision, me.has(Permission.VIEW_SERVER));
        CommandCatalog.Parse p = CommandCatalog.parse(tree, line);
        RiskClass risk = RiskClass.UNKNOWN;
        if (p.complete()) {
            var d = docs.forPath(p.canonical());
            if (d != null) risk = d.risk();
        }
        boolean allowed = p.complete() && p.executable();
        Map<String, String> params = Map.of("line", line);
        String token = allowed && risk.needsConfirmation() ? tokens.issue(me.playerName(), "command", params, now) : null;
        List<String> effects = new ArrayList<>();
        effects.add("DEMO: nothing is sent to any server");
        if (risk == RiskClass.UNKNOWN) effects.add("risk UNKNOWN (no documentation): review before running");
        return new ActionPreview("command", params, risk, allowed, allowed ? null : p.error(), effects, token, token == null ? 0 : tokens.expiry(now));
    }

    private Result<ActionResult> commandRun(Request.CommandRun run, AccessProfile me, long now) {
        ActionPreview pv = commandPreview(run.commandLine(), me, now);
        if (!pv.allowed()) return Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, pv.refusal()), Source.DEMO);
        if (pv.risk().needsConfirmation() && (run.confirmation() == null
                || !tokens.consume(run.confirmation().token(), me.playerName(), "command", Map.of("line", run.commandLine()), now))) {
            return Result.error(InspectorError.of(ErrorCode.CONFIRMATION_REQUIRED, "preview the command and pass its confirmation"), Source.DEMO);
        }
        return ok(new ActionResult("command", null, ActionResult.Outcome.CONFIRMED, true, "demo: not executed on any server", "", "", false));
    }

    private ActionDescriptor action(String id) {
        for (ActionDescriptor a : DemoCatalog.actions()) if (a.id().equals(id)) return a;
        return null;
    }

    private ActionPreview actionPreview(String id, Map<String, String> params, AccessProfile me, long now) {
        ActionDescriptor a = action(id);
        if (a == null) return null;
        String refusal = null;
        if (!me.has(a.permission())) refusal = "permission";
        for (ActionDescriptor.Parameter p : a.parameters()) {
            if (refusal == null && p.required() && !params.containsKey(p.name())) refusal = "missing parameter " + p.name();
            if (refusal == null && !p.values().isEmpty() && params.containsKey(p.name()) && !p.values().contains(params.get(p.name()))) {
                refusal = "invalid " + p.name();
            }
        }
        boolean allowed = refusal == null;
        // like the Core (protocol v3): the token is issued by the source, bound to user, action, parameters and the access revision
        String token = allowed && a.risk().needsConfirmation() ? tokens.issue(me.playerName(), id, params, now, permRevision) : null;
        return new ActionPreview(id, params, a.risk(), allowed, refusal, List.of("DEMO: " + a.impact()), token, token == null ? 0 : tokens.expiry(now));
    }

    private Result<ActionResult> actionRun(Request.ActionRun ar, AccessProfile me, long now) {
        ActionDescriptor a = action(ar.actionId());
        if (a == null) return Result.error(InspectorError.of(ErrorCode.NOT_FOUND, "unknown action " + ar.actionId()), Source.DEMO);
        if (ar.requestId() != null && replies.containsKey(ar.requestId())) {
            ActionResult prev = (ActionResult) replies.get(ar.requestId());
            return ok(new ActionResult(prev.actionId(), prev.requestId(), prev.outcome(), prev.ok(), prev.reason(), prev.oldState(), prev.newState(), true));
        }
        if (!me.has(a.permission())) return denied(a.permission());
        ActionPreview pv = actionPreview(ar.actionId(), ar.parameters(), me, now);
        if (!pv.allowed()) return Result.error(InspectorError.of(ErrorCode.INVALID_ARGUMENT, pv.refusal()), Source.DEMO);
        if (a.risk().needsConfirmation()) {
            String c = tokens.check(ar.confirmation() == null ? null : ar.confirmation().token(), me.playerName(), a.id(), ar.parameters(), now, permRevision);
            if (!"ok".equals(c)) {
                return Result.error(InspectorError.of(ErrorCode.CONFIRMATION_REQUIRED, "missing".equals(c) ? "preview the action and pass its confirmation"
                        : "confirmation token " + c, Map.of("serverError", "missing".equals(c) ? "confirmation_required" : "confirmation_invalid", "reason", c)),
                        Source.DEMO);
            }
        }
        ActionResult res;
        switch (a.id()) {
            case "core.pin.mod.session" -> {
                String ns = ar.parameters().get("namespace");
                boolean add = "add".equals(ar.parameters().get("op"));
                boolean had = pinnedMods.contains(ns);
                if (add && had) res = new ActionResult(a.id(), ar.requestId(), ActionResult.Outcome.REFUSED, false, "already_pinned", "inspector", "inspector", false);
                else {
                    if (add) pinnedMods.add(ns); else pinnedMods.remove(ns);
                    res = new ActionResult(a.id(), ar.requestId(), ActionResult.Outcome.CONFIRMED, true, "ok", had ? "inspector" : "none",
                            pinnedMods.contains(ns) ? "inspector" : "none", false);
                }
            }
            case "demo.history.wipe" -> {
                historyWiped = true;
                res = new ActionResult(a.id(), ar.requestId(), ActionResult.Outcome.CONFIRMED, true, "ok", "history", "empty", false);
            }
            default -> res = new ActionResult(a.id(), ar.requestId(), ActionResult.Outcome.CONFIRMED, true, "demo: simulated", "", "", false);
        }
        if (ar.requestId() != null) replies.put(ar.requestId(), res);
        return ok(res);
    }

    private Result<SettingsResult> settingsWrite(Request.SettingsWrite sw, AccessProfile me) {
        if (!me.has(Permission.CHANGE_SETTINGS)) return denied(Permission.CHANGE_SETTINGS);
        if (sw.requestId() != null && replies.containsKey(sw.requestId())) {
            SettingsResult p = (SettingsResult) replies.get(sw.requestId());
            return ok(new SettingsResult(p.operation(), p.scope(), p.requestId(), p.ok(), p.errorCode(), p.detail(), true, p.revision(), p.items()));
        }
        String op = sw.operation();
        boolean dry = "validate".equals(op);
        List<SettingsResult.Item> items = new ArrayList<>();
        String first = null;
        if (sw.changes().isEmpty() || sw.changes().size() > 16) first = "malformed";
        if (first == null && !dry && sw.expectedRevision() >= 0 && sw.expectedRevision() != settingsRevision) first = "conflict";
        Map<String, String> newValues = new HashMap<>();
        for (SettingChange c : sw.changes()) {
            SettingInfo s = settings.get(c.key());
            String err = null;
            if (s == null) err = "unknown_key";
            else if (!"session".equals(sw.scope()) && !"persistent".equals(sw.scope())) err = "scope_unsupported";
            else if ("session".equals(sw.scope()) && !s.live()) err = "scope_unsupported";
            else if (!"reset".equals(op)) err = validate(s, c.value());
            if (err == null && first != null && first.equals("conflict")) err = "conflict";
            if (err != null && first == null) first = err;
            String eff = s == null ? null : "reset".equals(op) ? s.defaultValue() : c.value();
            if (s != null) newValues.put(s.key(), eff);
            items.add(new SettingsResult.Item(c.key(), err == null, err, s != null && err != null && s.min() != null ? s.min() + ".." + s.max() : null,
                    s == null ? null : s.value(), c.value(), eff, s != null && s.restartOnly() && !dry ? eff : null,
                    s == null ? 0 : s.revision(), s != null && s.restartOnly()));
        }
        if (first == null && "true".equals(newValues.getOrDefault("autoFreeRunning", settings.get("autoFreeRunning").value()))
                && "false".equals(newValues.getOrDefault("freeRunningRegions", settings.get("freeRunningRegions").value()))) {
            first = "dependency";
        }
        boolean ok = first == null;
        if (!ok) {
            List<SettingsResult.Item> marked = new ArrayList<>();
            for (SettingsResult.Item it : items) {
                marked.add(it.ok() ? new SettingsResult.Item(it.key(), false, "batch_refused", null, it.oldValue(), it.requested(), it.oldValue(), null,
                        it.revision(), it.requiresRestart()) : it);
            }
            items = marked;
        } else if (!dry) {
            settingsRevision++;
            for (SettingChange c : sw.changes()) {
                SettingInfo s = settings.get(c.key());
                String nv = newValues.get(c.key());
                settingsHistory.add(new SettingHistoryEntry(clock.now(), me.playerName(), s.key(), s.value(), nv, sw.scope(), op, sw.requestId()));
                while (settingsHistory.size() > 256) settingsHistory.remove(0);
                boolean restart = s.restartOnly();
                settings.put(s.key(), new SettingInfo(s.key(), s.provider(), s.section(), s.langKey(), s.description(), s.note(), s.type(), s.min(),
                        s.max(), s.enumValues(), restart ? s.value() : nv, s.defaultValue(), restart && !nv.equals(s.value()) ? nv : null,
                        "session".equals(sw.scope()) ? "session" : "file", s.modes(), s.live(), s.restartOnly(), s.readOnly(), s.unavailable(),
                        settingsRevision, s.dependsOn()));
            }
        }
        SettingsResult r = new SettingsResult(op, sw.scope(), sw.requestId(), ok, first, null, false, settingsRevision, items);
        if (sw.requestId() != null && !dry) replies.put(sw.requestId(), r);
        return ok(r);
    }

    private static String validate(SettingInfo s, String v) {
        if (v == null) return "invalid_value";
        switch (s.type()) {
            case "bool":
                return v.equals("true") || v.equals("false") ? null : "invalid_value";
            case "int", "long":
                try {
                    long x = Long.parseLong(v);
                    if (s.min() != null && x < Long.parseLong(s.min()) || s.max() != null && x > Long.parseLong(s.max())) return "out_of_range";
                    return null;
                } catch (NumberFormatException e) {
                    return "invalid_value";
                }
            case "enum":
                return s.enumValues().contains(v) ? null : "not_in_enum";
            default:
                return null;
        }
    }

    // ------------------------------------------------------------------ controls

    /** Demo controls — they exist only on the DemoProvider (a NetworkProvider has nothing like it). */
    public final class Controls {
        public DemoScenario scenario() { return scenario; }

        /** Switches the scenario (a session change: cached data is dropped, subscriptions get the new data). */
        public synchronized Controls scenario(DemoScenario s) {
            scenario = s;
            status = s == DemoScenario.DISCONNECTED ? ConnectionState.Status.DISCONNECTED
                    : s == DemoScenario.ACCESS_DENIED ? ConnectionState.Status.DENIED : ConnectionState.Status.READY;
            revokeAtMs = s == DemoScenario.PERMISSION_REVOKED ? clock.now() + 10_000 : -1;
            if (s == DemoScenario.PERMISSION_REVOKED && profile == Profile.PLAYER) profile = Profile.ADMINISTRATOR;
            treeRevision++;
            sessionChanged();
            return this;
        }

        /** The profile the demo pretends the server granted (the real server decides on its own). */
        public Controls profile(Profile p) { setProfile(p); return this; }

        /** Revokes all staff permissions now (de-op) — during subscriptions. */
        public Controls revoke() { setProfile(Profile.PLAYER); return this; }

        /** Server-owner switch of a public value ({@code tps, mspt, ping, players}) for players. */
        public Controls publicValue(String value, boolean on) {
            if (on) publicOff.remove(value); else publicOff.add(value);
            for (Sub<?> s : subs) s.push();
            return this;
        }

        public Controls latency(long millis) { latencyMs = Math.max(0, millis); return this; }

        /** The next {@code n} requests fail with {@code code}. */
        public synchronized Controls failNext(int n, ErrorCode code) { failNext = n; failCode = code; return this; }

        public synchronized Controls disconnect() {
            status = ConnectionState.Status.DISCONNECTED;
            sessionChanged();
            return this;
        }

        public synchronized Controls reconnect() {
            status = scenario == DemoScenario.ACCESS_DENIED ? ConnectionState.Status.DENIED : ConnectionState.Status.READY;
            sessionChanged();
            return this;
        }

        /** Team membership change (INS-023): affects shared machines visible to the demo user during subscriptions. */
        public Controls team(String player, String team, boolean member) {
            ownership.setMember(team, player, member);
            for (Sub<?> s : subs) s.push();
            return this;
        }

        /** Manual clock: moves time, runs due answers and subscription pushes on the calling thread. */
        public Controls advance(long millis) {
            clock.advance(millis);
            long step = 0;
            // push at every whole second crossed so subscriptions see each period
            while (step < millis) {
                pump();
                step += 1000;
            }
            pump();
            return this;
        }

        public long now() { return clock.now(); }

        /** Splits (or re-merges) overworld region 7 — map outlines change, deltas report the removed outline. */
        public synchronized Controls splitRegion(boolean split) {
            regionSplit = split;
            splitRevision = clock.now() / 2000 + 1;
            for (Sub<?> s : subs) s.push();
            return this;
        }

        /** Id of the demo user ("alex" = Alex_Demo). */
        public String userId() { return DemoWorld.ALEX; }
    }
}
