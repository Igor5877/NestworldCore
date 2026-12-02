package net.nestworld.inspect;

import com.sun.management.GarbageCollectionNotificationInfo;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.management.ListenerNotFoundException;
import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Server side of the NestWorld Inspector, built into the Core (owner decision 2026-11-30 #2/#3).
 * docs/contracts/InspectorProtocol.md "Collector".
 *
 * <pre>
 * InspectorService
 * Responsibility:
 *   Once per second, on its own daemon thread "NestWorld-Inspector", turn the Core's existing cheap counters into one
 *   sample + the overview/regions payloads, keep the history, evaluate alerts, push to subscribed sessions, and answer
 *   off-thread queries.
 * Does:
 *   - reads only values that are safe to read from another thread: vanilla tickTimes / Forge perWorldTickTimes (long
 *     arrays written by MAIN; a torn element only skews one sample), SerialKpi (synchronized window), region list
 *     (CopyOnWrite) and volatile region fields, pins (concurrent sets), TickAttribution (LongAdders), MXBeans,
 *     the player list via a defensive toArray copy (a concurrent join/leave can only skip or repeat one player for one
 *     second), loaded-chunk counts (an int);
 *   - with no inspector client connected it still samples once per second (history and alerts must exist when an
 *     admin opens the screen) — this costs the collector thread, never a tick thread;
 *   - touches MAIN only through server.execute for: chat alerts to ops (rate-limited) and the 1 s op-level refresh
 *     while sessions exist.
 * Does NOT:
 *   - add any per-tick work: the only tick-thread code of the inspector is InspectorMainCost (one volatile read per
 *     TickAttribution call; counting only while a client views Mods) and the InspectorSpikes record on an already
 *     detected spike;
 *   - change game state.
 * Threading:
 *   start/stop -&gt; MAIN (server lifecycle events); everything else -&gt; the collector thread.
 * Failure:
 *   an exception in one sample is caught and counted (failures); the next second runs normally.
 * Lifecycle:
 *   one instance per server start (ServerStartedEvent) .. ServerStoppingEvent; history is in memory only.
 * </pre>
 */
public final class InspectorService {
    private static final Logger LOGGER = LogManager.getLogger("NestWorld/Inspector");
    static final boolean CHAT_ALERTS = !"false".equalsIgnoreCase(System.getProperty("nestworld.inspector.chatAlerts", "true"));
    static final long CHAT_PER_ID_MS = 10 * 60_000L, CHAT_GLOBAL_MS = 5_000L;
    /** A server tick at least this long is listed under "why it dropped" (same default as the Core spike log). */
    static final long LONG_TICK_NANOS = Math.max(1, Integer.getInteger("nestworld.spikeLogThresholdMs", 50)) * 1_000_000L;

    private static volatile InspectorService INSTANCE;

    final MinecraftServer server;
    final ScheduledExecutorService exec;
    final InspectorHistory history = new InspectorHistory();
    final InspectorAlerts.Engine alerts;
    final long startMs = System.currentTimeMillis();

    // collector-thread state
    private long lastTick = -1, lastWallNs;
    private final Map<String, long[]> lastPhase = new HashMap<>();
    private final Map<String, Long> lastPhaseTicks = new HashMap<>();
    private final Map<String, Long> lastAllModNs = new HashMap<>();
    /** epoch second -> top consumer of that second (all threads), last 10 min. */
    private final Map<Long, String[]> topConsumerBySecond = new HashMap<>();
    private final List<CompoundTag> longTicks = new ArrayList<>();
    private volatile byte[] overviewFrame, regionsFrame;
    private CompoundTag lastOverview = new CompoundTag(), lastRegions = new CompoundTag();
    private long lastChatMs;
    private final Map<String, Long> lastChatById = new HashMap<>();
    private long gcPauseMsLastSecond;
    /** MAIN-cost window: per-second cumulative snapshots while ACTIVE. */
    final InspectorQueries.MainCostWindow mainCost = new InspectorQueries.MainCostWindow();
    volatile long lastModsRequestMs;

    static final AtomicLong samples = new AtomicLong(), failures = new AtomicLong(), sampleNanos = new AtomicLong(),
            chatSent = new AtomicLong(), chatSuppressed = new AtomicLong();

    // GC (written by the JMX notification thread)
    record Gc(long endEpochMs, long durationMs, String name, boolean old) {}
    private static final Gc[] GC_RING = new Gc[64];
    private static int gcWrite, gcSize;
    private static volatile long heapAfterGcBytes;
    private static final AtomicLong gcPauseMsTotal = new AtomicLong(), gcCount = new AtomicLong(), oldGcCount = new AtomicLong();
    private static volatile boolean gcInstalled;
    private static final List<Object[]> GC_LISTENERS = new ArrayList<>();

    private InspectorService(MinecraftServer server) {
        this.server = server;
        this.alerts = new InspectorAlerts.Engine(startMs);
        this.exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "NestWorld-Inspector");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
    }

    static InspectorService get() { return INSTANCE; }

    // ------------------------------------------------------------------ lifecycle (MAIN)

    public static synchronized void start(MinecraftServer server) {
        if (!InspectorChannel.registered() || INSTANCE != null) return;
        InspectorMainCost.main = server.getRunningThread();
        installGc();
        InspectorAlerts.watchCounter("nearestPlayerVerify", "NearestPlayerIndex verify mismatch",
                net.nestworld.region.NearestPlayerIndex::verifyMismatchCount);
        InspectorAlerts.watchCounter("recipeIndexShadow", "Recipe candidate index shadow comparator mismatch",
                net.nestworld.region.RecipeCandidateIndexShadowStats::comparatorMismatchCount);
        InspectorService s = new InspectorService(server);
        INSTANCE = s;
        s.exec.scheduleAtFixedRate(s::sampleSafely, 1000, 1000, TimeUnit.MILLISECONDS);
        LOGGER.info("[INSPECTOR] collector started (channel {}, chat alerts {})", InspectorChannel.state(),
                CHAT_ALERTS ? "on" : "off");
    }

    public static synchronized void stop() {
        InspectorService s = INSTANCE;
        INSTANCE = null;
        InspectorServer.clear();
        InspectorMainCost.reset();
        if (s != null) s.exec.shutdownNow();
    }

    // ------------------------------------------------------------------ collector thread

    private void sampleSafely() {
        long t0 = System.nanoTime();
        try {
            sample();
            samples.incrementAndGet();
        } catch (Throwable t) {
            if (failures.getAndIncrement() < 5) LOGGER.warn("[INSPECTOR] sample failed (diagnostics only)", t);
        }
        sampleNanos.addAndGet(System.nanoTime() - t0);
    }

    private void sample() {
        long nowMs = System.currentTimeMillis();
        long nowNs = System.nanoTime();
        long epochSec = nowMs / 1000;
        int tick = server.getTickCount();
        long[] tt = server.tickTimes;
        // ticks completed since the last sample: (lastTick-1, tick-1]; the newest slot may still be in progress
        int first = lastTick < 0 ? Math.max(0, tick - 20) : (int) lastTick;
        int ticks = Math.max(0, Math.min(99, (tick - 1) - first));
        double sumMs = 0, maxMs = 0;
        List<long[]> longOnes = new ArrayList<>();
        for (int k = first; k < first + ticks; k++) {
            long ns = tt[Math.floorMod(k, 100)];
            double ms = ns / 1e6;
            sumMs += ms;
            maxMs = Math.max(maxMs, ms);
            if (ns >= LONG_TICK_NANOS) longOnes.add(new long[] {k, ns});
        }
        float tps = lastTick < 0 ? Float.NaN : (float) ((tick - lastTick) / Math.max(0.001, (nowNs - lastWallNs) / 1e9));
        lastTick = tick;
        lastWallNs = nowNs;
        float mspt = ticks == 0 ? Float.NaN : (float) (sumMs / ticks);
        double[] kpi = net.nestworld.region.SerialKpi.recentWindow(1000);
        double[] kpi10 = net.nestworld.region.SerialKpi.recentWindow(10_000);
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long gcTotal = gcPauseMsTotal.get();
        float gcPause = (float) (gcTotal - gcPauseMsLastSecond);
        gcPauseMsLastSecond = gcTotal;
        ServerPlayer[] players = players();

        float[] v = new float[InspectorHistory.SERIES];
        v[InspectorHistory.TPS] = Float.isNaN(tps) ? Float.NaN : Math.min(tps, 20f);
        v[InspectorHistory.MSPT] = mspt;
        v[InspectorHistory.MSPT_MAX] = ticks == 0 ? Float.NaN : (float) maxMs;
        v[InspectorHistory.SERIAL_MS] = kpi == null ? Float.NaN : (float) kpi[1];
        v[InspectorHistory.PARALLEL_MS] = kpi == null ? Float.NaN : (float) kpi[3];
        v[InspectorHistory.HEAP_USED_MB] = heap.getUsed() / 1048576f;
        v[InspectorHistory.HEAP_AFTER_GC_MB] = heapAfterGcBytes == 0 ? Float.NaN : heapAfterGcBytes / 1048576f;
        v[InspectorHistory.GC_PAUSE_MS] = gcPause;
        v[InspectorHistory.PLAYERS] = players.length;
        history.add(epochSec, v);

        // all-thread per-mod delta of this second (for "why it dropped")
        String[] top = topConsumerThisSecond();
        if (top != null) topConsumerBySecond.put(epochSec, top);
        topConsumerBySecond.keySet().removeIf(k -> k < epochSec - 600);

        // dimensions
        net.nestworld.region.NestworldRegionSystem sys = net.nestworld.region.NestworldRegionSystem.isInitialised()
                ? net.nestworld.region.NestworldRegionSystem.get() : null;
        InspectorAlerts.Inputs in = new InspectorAlerts.Inputs();
        ListTag dims = new ListTag();
        ListTag regionDims = new ListTag();
        Map<String, int[]> playersPerDim = new HashMap<>();
        for (ServerPlayer p : players) playersPerDim.computeIfAbsent(p.level().dimension().location().toString(), k -> new int[1])[0]++;
        for (ServerLevel level : levels()) {
            ResourceKey<Level> key = level.dimension();
            String id = key.location().toString();
            long[] d = server.getTickTime(key);
            float dimMs = Float.NaN;
            if (d != null && ticks > 0) {
                double s = 0;
                for (int k = first; k < first + ticks; k++) s += d[Math.floorMod(k, 100)];
                dimMs = (float) (s / 1e6 / ticks);
                in.dimMs.put(id, dimMs);
            }
            CompoundTag c = new CompoundTag();
            c.putString("id", id);
            if (!Float.isNaN(dimMs)) c.putFloat("ms", dimMs);
            c.putInt("players", playersPerDim.getOrDefault(id, new int[1])[0]);
            try {
                c.putInt("chunks", level.getChunkSource().getLoadedChunksCount());
            } catch (Throwable ignored) { }
            net.nestworld.region.NestworldDimensionRegion dr = sys == null ? null : sys.getDimensionRegionByKey(key);
            c.putBoolean("managed", dr != null);
            if (dr != null) {
                var regions = new ArrayList<>(dr.getGrid().getAllRegions());
                c.putInt("regions", regions.size());
                CompoundTag ph = phases(id, dr);
                if (ph != null) c.put("phases", ph);
                CompoundTag rd = new CompoundTag();
                rd.putString("id", id);
                rd.putInt("band", net.nestworld.region.NestworldTuning.BORDER_BAND_CHUNKS);
                ListTag rl = new ListTag();
                int free = 0;
                for (var r : regions) {
                    if (rl.size() >= 2048) break;
                    CompoundTag x = new CompoundTag();
                    x.putInt("id", r.getId());
                    x.putIntArray("b", new int[] {r.getMinChunkX(), r.getMinChunkZ(), r.getMaxChunkX(), r.getMaxChunkZ()});
                    x.putFloat("ms", (float) r.getAvgTickMs());
                    x.putBoolean("fr", r.isFreeRunning());
                    if (r.isFreeRunning()) free++;
                    x.putInt("ents", r.getOwnedEntityIds().size());
                    rl.add(x);
                }
                c.putInt("freeRunning", free);
                rd.put("regions", rl);
                regionDims.add(rd);
            }
            dims.add(c);
        }

        // alerts
        in.nowMs = nowMs;
        in.tps = v[InspectorHistory.TPS];
        in.heapMaxMb = heap.getMax() >> 20;
        in.heapBlockMins = heapBlockMins();
        in.oldGcInWindow = oldGcsSince(nowMs - 600_000L);
        if (sys != null) {
            try {
                long newest = 0;
                String k = "";
                for (var r : sys.getPins().allPinReasons()) {
                    if (r.timestampMillis() > newest) { newest = r.timestampMillis(); k = r.kind() + ":" + r.key(); }
                }
                in.newestAutoPinMs = newest;
                in.newestAutoPinKey = k;
            } catch (Throwable ignored) { }
        }
        List<InspectorAlerts.Alert> raised = alerts.evaluate(in);
        if (!raised.isEmpty()) deliver(raised);

        // long ticks ("why did it drop")
        for (long[] lt : longOnes) recordLongTick(nowMs, (int) lt[0], lt[1] / 1e6, epochSec);

        // overview payload
        CompoundTag o = new CompoundTag();
        o.putLong("t", nowMs);
        o.putInt("tick", tick);
        if (!Float.isNaN(v[InspectorHistory.TPS])) o.putFloat("tps", v[InspectorHistory.TPS]);
        if (!Float.isNaN(mspt)) o.putFloat("mspt", mspt);
        if (ticks > 0) o.putFloat("msptMax", (float) maxMs);
        if (kpi10 != null) {
            CompoundTag k = new CompoundTag();
            k.putFloat("tickMs", (float) kpi10[0]);
            k.putFloat("serialMs", (float) kpi10[1]);
            k.putFloat("waitMs", (float) kpi10[2]);
            k.putFloat("parallelMs", (float) kpi10[3]);
            k.putFloat("fraction", (float) kpi10[4]);
            k.putInt("n", (int) kpi10[5]);
            o.put("kpi", k);
        }
        CompoundTag h = new CompoundTag();
        h.putInt("usedMb", (int) (heap.getUsed() >> 20));
        h.putInt("committedMb", (int) (heap.getCommitted() >> 20));
        h.putInt("maxMb", (int) (heap.getMax() >> 20));
        if (heapAfterGcBytes > 0) h.putInt("afterGcMb", (int) (heapAfterGcBytes >> 20));
        h.putLong("gcCount", gcCount.get());
        h.putLong("oldGcCount", oldGcCount.get());
        h.putLong("gcPauseMsTotal", gcTotal);
        o.put("heap", h);
        ListTag pl = new ListTag();
        for (ServerPlayer p : players) {
            if (pl.size() >= 200) break;
            CompoundTag c = new CompoundTag();
            c.putString("name", p.getGameProfile().getName());
            String dim = p.level().dimension().location().toString();
            c.putString("dim", dim);
            int bx = net.minecraft.util.Mth.floor(p.getX()), by = net.minecraft.util.Mth.floor(p.getY()),
                    bz = net.minecraft.util.Mth.floor(p.getZ());
            c.putIntArray("pos", new int[] {bx, by, bz});
            net.nestworld.region.NestworldDimensionRegion dr = sys == null ? null : sys.getDimensionRegionByKey(p.level().dimension());
            if (dr != null) {
                var r = dr.getGrid().getRegionForChunk(bx >> 4, bz >> 4);
                if (r != null) c.putInt("region", r.getId());
            }
            pl.add(c);
        }
        o.put("players", pl);
        o.put("dims", dims);
        o.put("alerts", InspectorAlerts.toNbt(alerts.active()).get("alerts"));
        o.putInt("longTicks10m", countLongTicksSince(nowMs - 600_000L));
        o.putLong("uptimeS", (nowMs - startMs) / 1000);
        o.putString("core", InspectorServer.coreVersion());
        lastOverview = o;
        overviewFrame = frame(InspectorProtocol.T_OVERVIEW, o);
        CompoundTag rg = new CompoundTag();
        rg.putLong("t", nowMs);
        rg.put("dims", regionDims);
        lastRegions = rg;
        regionsFrame = frame(InspectorProtocol.T_REGIONS, rg);

        // MAIN-cost window + activation
        boolean wantMain = nowMs - lastModsRequestMs < 30_000;
        if (wantMain != InspectorMainCost.ACTIVE) {
            if (wantMain) { InspectorMainCost.reset(); mainCost.clear(); }
            InspectorMainCost.ACTIVE = wantMain;
        }
        if (wantMain) mainCost.add(epochSec, sumMs);

        // pushes + MAIN op refresh
        if (!InspectorServer.SESSIONS.isEmpty()) {
            server.execute(() -> InspectorServer.refreshOps(server));
            for (InspectorServer.Session s : InspectorServer.sessions()) {
                if (s.op < InspectorProtocol.OP_VIEW || s.protocol == 0) continue;
                for (Map.Entry<String, Long> sub : s.subs.entrySet()) {
                    Long last = s.lastPushMs.get(sub.getKey());
                    if (last != null && nowMs - last < sub.getValue() - 100) continue;
                    s.lastPushMs.put(sub.getKey(), nowMs);
                    InspectorServer.sendFrame(s, InspectorProtocol.T_OVERVIEW.equals(sub.getKey()) ? overviewFrame : regionsFrame);
                }
            }
        }
    }

    private static byte[] frame(String topic, CompoundTag payload) {
        CompoundTag d = new CompoundTag();
        d.putInt("rid", -1);
        d.putString("what", topic);
        d.put("d", payload);
        return InspectorServer.encode(InspectorProtocol.S_DATA, d);
    }

    /** Push the cached topic frame now (after a subscribe). Any thread; runs on the collector thread. */
    void pushNow(InspectorServer.Session s, String topic) {
        exec.execute(() -> {
            byte[] f = InspectorProtocol.T_OVERVIEW.equals(topic) ? overviewFrame : regionsFrame;
            if (f != null && s.op >= InspectorProtocol.OP_VIEW) {
                s.lastPushMs.put(topic, System.currentTimeMillis());
                InspectorServer.sendFrame(s, f);
            }
        });
    }

    /** Answer a read query on the collector thread. */
    void answerOffThread(InspectorServer.Session s, String q, CompoundTag args, int rid) {
        if (InspectorProtocol.Q_MODS.equals(q)) lastModsRequestMs = System.currentTimeMillis();
        exec.execute(() -> {
            if (s.op < InspectorProtocol.OP_VIEW) return;
            CompoundTag d;
            try {
                d = answer(q, args);
            } catch (Throwable t) {
                d = new CompoundTag();
                d.putString("error", "failed: " + t.getClass().getSimpleName());
            }
            InspectorServer.sendData(s, q, rid, d);
        });
    }

    /** Same answer as a client gets, computed on the collector thread; for the console command. */
    CompoundTag answerBlocking(String q, CompoundTag args) throws Exception {
        if (InspectorProtocol.Q_MODS.equals(q)) lastModsRequestMs = System.currentTimeMillis();
        return exec.submit(() -> answer(q, args)).get(2, TimeUnit.SECONDS);
    }

    /** Collector thread only. */
    CompoundTag answer(String q, CompoundTag args) {
        return switch (q) {
            case InspectorProtocol.Q_HISTORY -> history.toNbt(args.getInt("tier"), args.contains("max") ? args.getInt("max") : 1440);
            case InspectorProtocol.Q_MODS -> InspectorQueries.mods(this, args);
            case InspectorProtocol.Q_PINS -> InspectorQueries.pins();
            case InspectorProtocol.Q_DOMAINS -> InspectorQueries.domains();
            case InspectorProtocol.Q_SPIKES -> spikes();
            case InspectorProtocol.Q_ALERTS -> InspectorAlerts.toNbt(alerts.active());
            case InspectorProtocol.T_OVERVIEW -> lastOverview;
            case InspectorProtocol.T_REGIONS -> lastRegions;
            default -> {
                CompoundTag e = new CompoundTag();
                e.putString("error", "unknown");
                yield e;
            }
        };
    }

    private ServerPlayer[] players() {
        try {
            Object[] a = server.getPlayerList().getPlayers().toArray();
            List<ServerPlayer> out = new ArrayList<>(a.length);
            for (Object o : a) if (o instanceof ServerPlayer p) out.add(p);
            return out.toArray(new ServerPlayer[0]);
        } catch (RuntimeException e) {
            return new ServerPlayer[0];
        }
    }

    private List<ServerLevel> levels() {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                List<ServerLevel> out = new ArrayList<>();
                for (ServerLevel l : server.getAllLevels()) out.add(l);
                return out;
            } catch (java.util.ConcurrentModificationException e) {
                // a dimension was added on MAIN right now: retry
            }
        }
        return List.of();
    }

    private CompoundTag phases(String id, net.nestworld.region.NestworldDimensionRegion dr) {
        long[] cur = dr.inspectorPhaseNanosCumulative();
        long n = dr.getTimedTicksCumulative();
        long[] prev = lastPhase.put(id, cur);
        Long prevN = lastPhaseTicks.put(id, n);
        if (prev == null || prevN == null || n <= prevN || prev.length != cur.length) return null;
        String[] names = net.nestworld.region.NestworldDimensionRegion.phaseNames();
        CompoundTag c = new CompoundTag();
        for (int i = 0; i < cur.length && i < names.length; i++) {
            c.putFloat(names[i], (float) ((cur[i] - prev[i]) / 1e6 / (n - prevN)));
        }
        return c;
    }

    private String[] topConsumerThisSecond() {
        String best = null;
        long bestNs = 0;
        Map<String, Long> now = new HashMap<>();
        for (String kind : new String[] {"blockentity", "entity"}) {
            for (var m : net.nestworld.region.TickAttribution.topMods(kind, 10_000)) {
                String k = kind + ":" + m.modId();
                now.put(k, m.nanos());
                Long was = lastAllModNs.get(k);
                long d = was == null ? 0 : m.nanos() - was;
                if (d > bestNs) { bestNs = d; best = m.modId() + (kind.equals("entity") ? " (entities)" : " (block entities)"); }
            }
        }
        boolean firstRound = lastAllModNs.isEmpty();
        lastAllModNs.clear();
        lastAllModNs.putAll(now);
        if (firstRound || best == null) return null;
        return new String[] {best, String.format(java.util.Locale.ROOT, "%.1f", bestNs / 1e6)};
    }

    private void recordLongTick(long nowMs, int tick, double ms, long epochSec) {
        CompoundTag c = new CompoundTag();
        c.putLong("t", nowMs);
        c.putInt("tick", tick);
        c.putFloat("ms", (float) ms);
        // GC pause in this second that covers at least half of the tick
        Gc gc = gcNear(nowMs - 1500, nowMs);
        if (gc != null && gc.durationMs() * 2 >= ms) {
            c.putString("gc", gc.name());
            c.putLong("gcMs", gc.durationMs());
        }
        // the Core spike-log record(s) of this second: dimension, dominant phase
        // pick the record whose dimension tick is closest to this server tick and not longer than it (+10 %): a
        // dimension's tick is part of the server tick, so a longer record belongs to another tick of that second
        InspectorSpikes.Spike best = null;
        for (InspectorSpikes.Spike s : InspectorSpikes.recent(nowMs - 1500)) {
            if (s.tickMs() > ms * 1.1) continue;
            if (best == null || Math.abs(ms - s.tickMs()) < Math.abs(ms - best.tickMs())) best = s;
        }
        if (best != null) {
            c.putString("dim", best.dim());
            c.putFloat("dimMs", best.tickMs());
            c.putString("phase", best.phases()[best.dominant()]);
            c.putFloat("phaseMs", best.phaseMs()[best.dominant()]);
        }
        String[] top = topConsumerBySecond.get(epochSec);
        if (top != null) {
            c.putString("top", top[0]);
            c.putString("topMs", top[1]);
        }
        longTicks.add(c);
        while (longTicks.size() > 100) longTicks.remove(0);
    }

    private int countLongTicksSince(long ms) {
        int n = 0;
        for (CompoundTag c : longTicks) if (c.getLong("t") >= ms) n++;
        return n;
    }

    private CompoundTag spikes() {
        CompoundTag t = new CompoundTag();
        ListTag l = new ListTag();
        for (int k = longTicks.size() - 1; k >= 0; k--) l.add(longTicks.get(k).copy());   // newest first
        t.put("ticks", l);
        t.putInt("thresholdMs", (int) (LONG_TICK_NANOS / 1_000_000));
        t.putLong("spikeLogTotal", InspectorSpikes.total());
        return t;
    }

    /** min heap-after-GC per 10-minute block, from tier 1 (10 s), oldest first; null when under 1 block. */
    private float[] heapBlockMins() {
        float[] s = history.series(1, InspectorHistory.HEAP_AFTER_GC_MB);
        int blocks = s.length / 60;
        if (blocks < 1) return null;
        float[] out = new float[blocks];
        int start = s.length - blocks * 60;
        for (int b = 0; b < blocks; b++) {
            float min = Float.NaN;
            for (int k = 0; k < 60; k++) {
                float x = s[start + b * 60 + k];
                if (!Float.isNaN(x) && (Float.isNaN(min) || x < min)) min = x;
            }
            out[b] = min;
        }
        return out;
    }

    // ------------------------------------------------------------------ alert delivery

    private void deliver(List<InspectorAlerts.Alert> raised) {
        long now = System.currentTimeMillis();
        for (InspectorAlerts.Alert a : raised) {
            LOGGER.warn("[INSPECTOR] alert {}: {}", a.id(), a.english());
            // push to subscribed clients immediately
            byte[] f = InspectorServer.encode(InspectorProtocol.S_ALERT, a.toNbt());
            for (InspectorServer.Session s : InspectorServer.sessions()) {
                if (s.op >= InspectorProtocol.OP_VIEW && s.protocol > 0 && !s.subs.isEmpty()) InspectorServer.sendFrame(s, f);
            }
            if (!CHAT_ALERTS) continue;
            Long lastId = lastChatById.get(a.id());
            if ((lastId != null && now - lastId < CHAT_PER_ID_MS) || now - lastChatMs < CHAT_GLOBAL_MS) {
                chatSuppressed.incrementAndGet();
                continue;
            }
            lastChatById.put(a.id(), now);
            lastChatMs = now;
            chatSent.incrementAndGet();
            Object[] args = a.args().toArray();
            server.execute(() -> {
                Component msg = Component.literal("[NestWorld] ").withStyle(ChatFormatting.GOLD)
                        .append(Component.translatableWithFallback("nestworld_inspector.alert." + a.key(), a.english(), args)
                                .withStyle(ChatFormatting.YELLOW));
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (server.getProfilePermissions(p.getGameProfile()) >= InspectorProtocol.OP_VIEW) p.sendSystemMessage(msg);
                }
            });
        }
    }

    // ------------------------------------------------------------------ GC listener (JMX notification thread)

    private static synchronized void installGc() {
        if (gcInstalled) return;
        gcInstalled = true;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (!(gc instanceof NotificationEmitter em)) continue;
            NotificationListener l = InspectorService::onGc;
            em.addNotificationListener(l, null, null);
            GC_LISTENERS.add(new Object[] {em, l});
        }
    }

    private static void onGc(Notification n, Object hb) {
        if (!GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(n.getType())) return;
        try {
            GarbageCollectionNotificationInfo info = GarbageCollectionNotificationInfo.from((CompositeData) n.getUserData());
            String name = info.getGcName();
            if (name.contains("Concurrent") || name.contains("Cycles")) return;   // concurrent phases are not pauses
            long after = 0;
            for (MemoryUsage u : info.getGcInfo().getMemoryUsageAfterGc().values()) after += u.getUsed();
            long dur = info.getGcInfo().getDuration();
            boolean old = name.contains("Old") || name.contains("MarkSweep") || name.contains("Full")
                    || (info.getGcAction() != null && info.getGcAction().contains("major"));
            heapAfterGcBytes = after;
            gcPauseMsTotal.addAndGet(dur);
            gcCount.incrementAndGet();
            if (old) oldGcCount.incrementAndGet();
            synchronized (GC_RING) {
                GC_RING[gcWrite] = new Gc(System.currentTimeMillis(), dur, name, old);
                gcWrite = (gcWrite + 1) % GC_RING.length;
                if (gcSize < GC_RING.length) gcSize++;
            }
        } catch (Throwable ignored) {
            // diagnostics only
        }
    }

    private static Gc gcNear(long fromMs, long toMs) {
        Gc best = null;
        synchronized (GC_RING) {
            for (int k = 0; k < gcSize; k++) {
                Gc g = GC_RING[k];
                if (g != null && g.endEpochMs() >= fromMs && g.endEpochMs() <= toMs && (best == null || g.durationMs() > best.durationMs())) best = g;
            }
        }
        return best;
    }

    private static int oldGcsSince(long ms) {
        int n = 0;
        synchronized (GC_RING) {
            for (int k = 0; k < gcSize; k++) {
                Gc g = GC_RING[k];
                if (g != null && g.old() && g.endEpochMs() >= ms) n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ status (command)

    static List<String> status() {
        List<String> out = new ArrayList<>();
        InspectorService s = INSTANCE;
        long n = samples.get();
        out.add("NestWorld Inspector: channel " + InspectorChannel.state() + ", collector " + (s == null ? "stopped" : "running")
                + ", samples=" + n + " failures=" + failures.get() + " avgSampleUs="
                + (n == 0 ? 0 : sampleNanos.get() / 1000 / n) + " mainCostActive=" + InspectorMainCost.ACTIVE
                + " chatAlerts=" + (CHAT_ALERTS ? "on" : "off") + " chatSent=" + chatSent.get() + " chatSuppressed="
                + chatSuppressed.get() + " audit written=" + InspectorAudit.written.get() + " failures="
                + InspectorAudit.failures.get());
        out.addAll(InspectorServer.status());
        if (s != null) {
            try {
                for (InspectorAlerts.Alert a : s.exec.submit(s.alerts::active).get(2, TimeUnit.SECONDS)) {
                    out.add("  alert " + a.id() + ": " + a.english());
                }
            } catch (Exception e) {
                out.add("  alerts: unavailable (" + e.getClass().getSimpleName() + ")");
            }
        }
        return out;
    }
}
