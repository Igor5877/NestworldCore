package net.nestworld.inspector.sdk;

import static net.nestworld.inspector.sdk.FakeCoreServer.map;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.network.Nbt;
import net.nestworld.inspector.sdk.network.NetworkProvider;
import net.nestworld.inspector.sdk.spi.Subscription;
import net.nestworld.inspector.sdk.world.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** INS-024 / INS-025 (without hooks) / INS-034 over the network: payloads shaped like the Core's core.map, core.object, core.region, core.threads. */
class WorldNetworkTest {
    static final String OW = "minecraft:overworld";
    static final int NONE = Integer.MIN_VALUE;
    final FakeCoreServer srv = new FakeCoreServer();
    /** chunk "x,z" → {machines, value}. */
    final Map<String, float[]> chunks = new ConcurrentHashMap<>();
    volatile List<int[]> regions = List.of(new int[] {3, -32, -32, -1, 31}, new int[] {4, 0, -32, 31, 31});
    volatile int budget = Integer.MAX_VALUE;
    Inspector in;

    @BeforeEach
    void world() {
        chunks.put("-1,-1", new float[] {2, 0.42f});
        chunks.put("0,0", new float[] {5, Float.NaN});
        chunks.put("1,0", new float[] {0, 1.5f});
        srv.custom.put("core.map", this::coreMap);
        srv.custom.put("core.region", a -> {
            Map<String, Object> d = map("t", 1L);
            for (int[] r : regions) d.put("r:" + OW + "#" + r[0], map("id", r[0], "dim", OW, "b", new int[] {r[1], r[2], r[3], r[4]}, "mode", r[0] == 3 ? "BARRIER" : "FREE_RUNNING",
                    "msptAvg", 4f, "msptP95", 6f, "fifoDepth", r[0] == 4 ? 7 : 0, "tickDebt", 0, "rates", "warming"));
            d.put("page", map("page", 0, "size", 256, "total", regions.size(), "next", (byte) 0));
            return d;
        });
    }

    /** One cell per chunk (zoom 0) or aggregated, like MapTelemetry. */
    Map<String, Object> coreMap(Map<String, Object> a) {
        if ("CPU_TIME".equals(Nbt.str(a, "layer"))) return map("unavailable", "the Core times by the wall clock");
        int[] r = Nbt.ints(a, "area");
        int z = Nbt.i(a, "zoom", 0), from = Nbt.i(a, "from", 0), max = Nbt.i(a, "max", 1024);
        int x0 = r[0] >> 4 >> z, z0 = r[1] >> 4 >> z, nx = (r[2] >> 4 >> z) - x0 + 1, nz = (r[3] >> 4 >> z) - z0 + 1;
        int to = Math.min(nx * nz, from + Math.min(max, budget));
        Map<String, Object> d = new LinkedHashMap<>();
        for (Map.Entry<String, float[]> e : chunks.entrySet()) {
            int cx = Integer.parseInt(e.getKey().split(",")[0]), cz = Integer.parseInt(e.getKey().split(",")[1]), i = ((cz >> z) - z0) * nx + (cx >> z) - x0;
            if ((cx >> z) < x0 || (cx >> z) >= x0 + nx || i < from || i >= to) continue;
            String at = (cx >> z) + "," + (cz >> z);
            d.put("c:" + at, new int[] {1, srv.op >= 2 ? cx < 0 ? 3 : 4 : NONE, (int) e.getValue()[0], srv.op >= 2 ? 1 : -1, Float.floatToIntBits(e.getValue()[1])});
            if (e.getValue()[0] > 0) d.put("o:" + at, new int[] {cx * 16, 64, cz * 16});
        }
        d.put("h", map("grid", new int[] {x0, z0, nx, nz}, "from", from, "to", to, "fill", srv.op >= 2 ? "NOT_LOADED" : "HIDDEN", "windowS", 1.7f,
                "precision", "estimate", "attribution", "wall time"));
        return d;
    }

    Inspector connect() {
        srv.serverMax = 3;
        NetworkProvider.Options o = new NetworkProvider.Options();
        o.timeoutMillis = 1500;
        o.helloTimeoutMillis = 800;
        NetworkProvider np = new NetworkProvider(srv, o);
        in = Inspector.create(np, Runnable::run);
        np.onJoin("test-server", OW, true);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY");
        return in;
    }

    @AfterEach
    void close() {
        if (in != null) in.close();
        srv.close();
    }

    static MapCell cell(MapPage p, int x, int z) { return p.cells().stream().filter(c -> c.cellX() == x && c.cellZ() == z).findFirst().orElse(null); }

    static final MapQuery Q = MapQuery.of(OW, -32, -32, 31, 31, 0, MapLayer.DURATION);

    @Test
    void cellsOutlinesUnknownAndNotLoaded() {
        connect();
        MapPage p = T.get(in.world().map(Q)).value();
        assertEquals(16, p.cells().size(), "4 x 4 cells, absent ones filled");
        assertTrue(p.complete());
        MapCell neg = cell(p, -1, -1);
        assertEquals(0.42, neg.value().value(), 1e-9);
        assertEquals("ms/tick", neg.value().unit());
        assertEquals(3, neg.regionId());
        assertEquals(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, OW + "@-16,64,-16"), neg.objects().get(0));
        assertFalse(cell(p, 0, 0).value().isKnown(), "not measured = unknown, never 0");
        assertEquals(5, cell(p, 0, 0).machines());
        MapCell empty = cell(p, 1, 1);
        assertEquals(MapCell.Status.NOT_LOADED, empty.status());
        assertFalse(empty.value().isKnown());
        assertEquals(-1, empty.machines());
        assertEquals(2, p.regions().size());
        RegionOutline r4 = p.regions().get(1);
        assertEquals(7, r4.queue().value());
        assertFalse(r4.tps().isKnown(), "warming rate = unknown");
        assertFalse(r4.unattributedMs().isKnown());
        assertEquals(2, p.intervalSeconds(), "the server's real window, not the requested one");
        assertTrue(p.attribution().contains("cannot be chosen"));
    }

    @Test
    void pagesDeltasAndRemovedRegions() {
        connect();
        budget = 5;                                            // the server cuts every answer after 5 cells
        List<MapCell> cells = new ArrayList<>();
        MapPage first = T.get(in.world().map(Q)).value(), p = first;
        int pages = 1;
        while (true) {
            cells.addAll(p.cells());
            assertEquals(first.revision(), p.revision(), "one paging run = one revision");
            if (p.nextCursor() == null) break;
            assertFalse(p.complete());
            p = T.get(in.world().map(Q.next(p))).value();
            assertTrue(p.regions().isEmpty(), "outlines only on the first page");
            pages++;
        }
        assertEquals(4, pages);
        assertEquals(16, cells.size());
        budget = Integer.MAX_VALUE;
        // nothing changed: empty delta
        MapPage same = T.get(in.world().map(Q.since(first.revision()))).value();
        assertTrue(same.delta());
        assertEquals(List.of(), same.cells());
        // one value changed, one chunk unloaded, one loaded; region 4 split away
        chunks.put("-1,-1", new float[] {2, 0.5f});
        chunks.remove("1,0");
        chunks.put("-2,1", new float[] {0, Float.NaN});
        regions = List.of(new int[] {3, -32, -32, -1, 31}, new int[] {9, 0, -32, 31, 31});
        try { Thread.sleep(2100); } catch (InterruptedException e) { throw new AssertionError(e); }   // region rows are reused for 2 s
        MapPage d = T.get(in.world().map(Q.since(same.revision()))).value();
        assertTrue(d.delta());
        assertEquals(3, d.cells().size());
        assertEquals(MapCell.Status.NOT_LOADED, cell(d, 1, 0).status(), "an unloaded chunk is sent as NOT_LOADED");
        assertEquals(List.of(4), d.removedRegions());
        assertTrue(d.regions().stream().anyMatch(r -> r.regionId() == 9));
        // an unknown revision and a different query give a full answer
        assertFalse(T.get(in.world().map(Q.since(12345))).value().delta());
        MapPage other = T.get(in.world().map(MapQuery.of(OW, -32, -32, 31, 31, 0, MapLayer.MACHINES).since(d.revision()))).value();
        assertFalse(other.delta());
        assertEquals(16, other.cells().size());
        assertEquals(ErrorCode.INVALID_ARGUMENT, T.get(in.world().map(new MapQuery(OW, -32, -32, 31, 31, 0, MapLayer.DURATION, 10, -1, "nonsense", 100))).error().code());
    }

    @Test
    void playerSeesHiddenFillAndNoInfrastructure() {
        srv.op = 0;
        connect();
        MapPage p = T.get(in.world().map(Q)).value();
        assertEquals(List.of(), p.regions());
        assertEquals(MapCell.Status.HIDDEN, cell(p, 1, 1).status());
        assertEquals(RegionSummary.NONE, cell(p, -1, -1).regionId());
        assertEquals(-1, cell(p, -1, -1).entities());
        assertFalse(srv.v3.log.isEmpty());
        assertEquals(Availability.DENIED, T.get(in.tasks().tasks(TaskQuery.all())).availability());
    }

    @Test
    void accessChangeDropsTheDeltaBase() {
        connect();
        MapPage p = T.get(in.world().map(Q)).value();
        long epoch = in.connection().epoch();
        srv.changeAccessV3(0);
        T.waitFor(() -> in.connection().epoch() != epoch, "epoch");
        MapPage q = T.get(in.world().map(Q.since(p.revision()))).value();
        assertFalse(q.delta(), "a delta would keep cells the user may no longer see");
        assertEquals(16, q.cells().size());
    }

    @Test
    void unmeasuredLayerOldCoreAndRefusedPart() {
        connect();
        Result<MapPage> cpu = T.get(in.world().map(MapQuery.of(OW, 0, 0, 15, 15, 0, MapLayer.CPU_TIME)));
        assertEquals(Availability.UNAVAILABLE, cpu.availability());
        assertTrue(cpu.toString().contains("wall clock"), cpu.toString());
        srv.custom.put("core.region", a -> map("!code", "cost_exceeded"));
        MapPage p = T.get(in.world().map(Q)).value();
        assertTrue(p.regions().isEmpty() && p.attribution().contains("region outlines: no answer"), p.attribution());
        assertEquals(ErrorCode.RATE_LIMITED, T.get(in.tasks().tasks(TaskQuery.all())).error().code(), "a refused part must not look like missing tasks");
        in.close();
        in = null;
    }

    @Test
    void olderCoreIsUnavailableNotDemo() {
        srv.absent.addAll(List.of("core.map", "core.object"));
        connect();
        assertEquals(Availability.UNAVAILABLE, T.get(in.world().map(Q)).availability());
        assertEquals(Availability.UNAVAILABLE, T.get(in.world().objectsAt(OW, 0, 0, 0)).availability());
    }

    @Test
    void mapSubscriptionDeliversChanges() {
        connect();
        List<Result<MapPage>> got = new CopyOnWriteArrayList<>();
        Subscription s = in.world().subscribeMap(Q, got::add);
        T.waitFor(() -> !got.isEmpty() && !got.get(got.size() - 1).value().regions().isEmpty(), "cells and outlines");
        chunks.put("-1,-1", new float[] {2, 9f});
        srv.pushAll();
        T.waitFor(() -> cell(got.get(got.size() - 1).value(), -1, -1).value().value() == 9, "changed cell");
        // a second layer has its own stream
        List<Result<MapPage>> m = new CopyOnWriteArrayList<>();
        Subscription s2 = in.world().subscribeMap(MapQuery.of(OW, -32, -32, 31, 31, 0, MapLayer.MACHINES), m::add);
        T.waitFor(() -> !m.isEmpty(), "machines layer");
        assertEquals("count", m.get(0).value().unit());
        assertEquals("ms/tick", got.get(got.size() - 1).value().unit());
        s.close();
        s2.close();
        T.waitFor(() -> srv.v3.streams.isEmpty(), "all server streams released");
    }

    @Test
    void objects() {
        srv.custom.put("core.object", a -> switch (Nbt.str(a, "kind")) {
            case "NETWORK" -> map("unavailable", "no register of mod networks");
            case "MACHINE" -> Nbt.str(a, "id").equals(OW + "@1,64,2") ? map("objects", Nbt.NbtList.ofCompounds(List.of(map("kind", "MACHINE", "id", OW + "@1,64,2", "dim", OW,
                    "pos", new int[] {1, 64, 2}, "total", 1, "type", "minecraft:furnace", "mode", "REGION", "state", "UNKNOWN", "region", 4, "domain", "region:" + OW + "#4",
                    "owner", "region " + OW + "#4")))) : map("!code", "not_found");
            case "GROUP" -> map("objects", Nbt.NbtList.ofCompounds(List.of(map("kind", "GROUP", "id", "group:pipez/g1", "dim", OW, "pos", new int[] {0, 60, 0, 1, 60, 0},
                    "total", 5, "box", new int[] {0, 60, 0, 4, 60, 0}, "mode", "PARALLEL", "state", "UNKNOWN", "domain", "maindeps:pipez/g1", "owner", "group pipez/g1"))));
            default -> map("objects", Nbt.NbtList.ofCompounds(List.of()));
        });
        connect();
        WorldObject m = T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, OW + "@1,64,2"), 8)).value();
        assertEquals("REGION", m.mode());
        assertEquals(4, m.regionId());
        assertFalse(m.measured().isKnown(), "one machine is not timed");
        assertNull(m.currentExecutor(), "the Core does not say who runs it right now");
        assertNull(m.lastFinishedRun());
        assertEquals(ErrorCode.NOT_FOUND, T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, OW + "@9,9,9"), 8)).error().code());
        assertEquals(Availability.UNAVAILABLE, T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.NETWORK, "net:x"), 8)).availability());
        WorldObject g = T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.GROUP, "group:pipez/g1"), 2)).value();
        assertTrue(g.truncated());
        assertEquals(5, g.totalBlocks());
        assertArrayEquals(new int[] {1, 60, 0}, g.blocks().get(1));
        assertEquals(List.of(), T.get(in.world().objectsAt(OW, 0, 0, 0)).value());
    }

    @Test
    void tasksJoinRegionsThreadsAndGroups() {
        srv.custom.put("core.threads", a -> map(
                "t:1", map("name", "Server thread", "group", "MAIN", "state", "RUNNING", "cpuPct", 30f),
                "t:40", map("name", "NestWorld-Region-3", "group", "REGION", "state", "WAITING_FOR_WORK", "regionId", 3, "regionDim", OW),
                "t:41", map("name", "NestWorld-Region-4", "group", "REGION", "state", "RUNNING", "cpuPct", 80f, "regionId", 4, "regionDim", OW),
                "t:42", map("name", "NestWorld-Region-4", "group", "REGION", "state", "WAITING_FOR_WORK", "regionId", 4, "regionDim", "minecraft:the_nether"),
                "t:50", map("name", "NestWorld-Domain-grid", "group", "DOMAIN", "state", "WAITING_FOR_WORK"),
                "mainWaits", map("kpi", map("tickMs", 12f)),
                "domains", Nbt.NbtList.ofCompounds(List.of(map("name", "grid", "thread", "NestWorld-Domain-grid", "alive", (byte) 1, "pending", 2, "jobs", 10L, "jobMsTotal", 3f))),
                "windowMs", 2000f));
        connect();
        Page<TaskInfo> all = T.get(in.tasks().tasks(TaskQuery.all())).value();
        Map<String, TaskInfo> by = new LinkedHashMap<>();
        for (TaskInfo t : all.items()) by.put(t.ref().id(), t);
        assertEquals(java.util.Set.of("task:main-tick", "task:round-" + OW + "#3", "task:round-" + OW + "#4", "task:domain-grid", "task:group-pipez/g1"), by.keySet());
        TaskInfo r4 = by.get("task:round-" + OW + "#4");
        assertEquals("41", r4.executor().id(), "region ids repeat between dimensions: the thread of THIS dimension");
        assertEquals("RUNNING", r4.state());
        assertEquals(40, r4.cpu().value(), 1e-6);
        assertFalse(r4.queued().isKnown(), "the Core knows the queue length, not the time in the queue");
        assertEquals("WAITING", by.get("task:round-" + OW + "#3").state());
        assertEquals("QUEUED", by.get("task:domain-grid").state());
        assertEquals(0.3, by.get("task:domain-grid").duration().value(), 1e-6);
        TaskInfo main = by.get("task:main-tick");
        assertEquals(List.of(new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:round-" + OW + "#3")), main.dependencies(), "MAIN waits for barrier regions only");
        TaskInfo g = by.get("task:group-pipez/g1");
        assertNull(g.executor(), "a group is not bound to one worker");
        assertEquals("UNKNOWN", g.state());
        assertTrue(all.items().stream().noneMatch(TaskInfo::cancellable));
        // filter, view, sort, page
        assertEquals(2, T.get(in.tasks().tasks(new TaskQuery(TaskQuery.View.TASKS, "ROUND", TaskQuery.Sort.ID, PageRequest.first(10)))).value().items().size());
        assertEquals(1, T.get(in.tasks().tasks(new TaskQuery(TaskQuery.View.GROUPS, null, TaskQuery.Sort.ID, PageRequest.first(10)))).value().items().size());
        assertEquals(3, T.get(in.tasks().tasks(new TaskQuery(TaskQuery.View.REGIONS, null, TaskQuery.Sort.CPU, PageRequest.first(10)))).value().items().size());
        assertEquals(Availability.UNAVAILABLE, T.get(in.tasks().tasks(new TaskQuery(TaskQuery.View.NETWORKS, null, TaskQuery.Sort.ID, PageRequest.first(10)))).availability());
        Page<TaskInfo> one = T.get(in.tasks().tasks(new TaskQuery(TaskQuery.View.TASKS, null, TaskQuery.Sort.ID, PageRequest.first(2)))).value();
        assertEquals(5, one.total());
        assertNotEquals(one.items(), T.get(in.tasks().tasks(new TaskQuery(TaskQuery.View.TASKS, null, TaskQuery.Sort.ID, PageRequest.first(2).next(one)))).value().items());
        // executors link to the task they are bound to while running
        List<ExecutorInfo> ex = T.get(in.tasks().executors()).value();
        assertEquals("task:round-" + OW + "#4", ex.stream().filter(e -> e.ref().id().equals("41")).findFirst().orElseThrow().currentTask().id());
        assertNull(ex.stream().filter(e -> e.ref().id().equals("40")).findFirst().orElseThrow().currentTask(), "idle thread: no current task");
    }
}
