package net.nestworld.inspector.sdk.demo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.nestworld.inspector.sdk.model.AccessProfile;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.Page;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.model.RegionSummary;
import net.nestworld.inspector.sdk.spi.OwnershipPolicy;
import net.nestworld.inspector.sdk.spi.OwnershipProvider;
import net.nestworld.inspector.sdk.world.*;

/**
 * Demo data for INS-024 (load map), INS-025 (world objects with executors, migration, parallel network, sleep,
 * quarantine) and INS-034 (executors, tasks). Deterministic like {@link DemoWorld}.
 */
final class DemoWorldMap {
    static final String OW = "minecraft:overworld";
    static final String MINER = OW + "@100,64,-330", FURNACE = OW + "@110,64,-332", BROKEN = OW + "@-200,40,50", NET = "ae2:alpha", GROUP = "group:12";

    private final DemoWorld world;
    private final DemoOwnership own;

    DemoWorldMap(DemoWorld world, DemoOwnership own) {
        this.world = world;
        this.own = own;
    }

    static ExecutorRef exec(String id) {
        return switch (id) {
            case "main" -> new ExecutorRef("exec:main", "Server thread", "main");
            default -> id.startsWith("region-") ? new ExecutorRef("exec:" + id, "NestWorld-Region-" + id.substring(7), "regions")
                    : id.startsWith("ae2-") ? new ExecutorRef("exec:" + id, "NestWorld-AE2-Grid-" + id.substring(4), "ae2-grid")
                    : id.startsWith("gen-") ? new ExecutorRef("exec:" + id, "Worldgen-" + id.substring(4), "worldgen")
                    : new ExecutorRef("exec:" + id, id, "other");
        };
    }

    // ------------------------------------------------------------------ map

    /** Regions with the optional demo split of region 7 (outline changes on split). */
    List<RegionSummary> regions(DemoScenario s, long tSec, boolean split) {
        List<RegionSummary> out = new ArrayList<>();
        for (RegionSummary r : world.regions(s, tSec)) {
            if (split && r.dimension().equals(OW) && r.id() == 7) {
                int mid = (r.minChunkX() + r.maxChunkX()) / 2;
                out.add(new RegionSummary(7, OW, r.minChunkX(), r.minChunkZ(), mid, r.maxChunkZ(), r.tickMs(), r.freeRunning(), r.entities() / 2, r.health()));
                out.add(new RegionSummary(16, OW, mid + 1, r.minChunkZ(), r.maxChunkX(), r.maxChunkZ(), r.tickMs(), r.freeRunning(), r.entities() / 2, r.health()));
            } else {
                out.add(r);
            }
        }
        return out;
    }

    private static RegionSummary regionAt(List<RegionSummary> regs, String dim, int cx, int cz) {
        for (RegionSummary r : regs) if (r.dimension().equals(dim) && r.contains(cx, cz)) return r;
        return null;
    }

    /** Value of the layer for one chunk at time t (seconds); NaN when not measured. Hot spot inside overworld region 7. */
    double chunkValue(DemoScenario s, MapLayer layer, String dim, int cx, int cz, long tSec, int machines) {
        long key = (((long) cx) << 32) ^ (cz & 0xffffffffL) ^ dim.hashCode();
        double base = 0.01 + 0.15 * Math.pow(world.u(70, key), 4) + 0.02 * world.wave(71 + (key & 7), tSec);
        boolean hot = dim.equals(OW) && cx >= 40 && cx <= 44 && cz >= -4 && cz <= 0;
        if (hot) base += s == DemoScenario.REGION_OVERLOADED ? 2.5 : 0.4;
        base = Math.max(0, base);
        return switch (layer) {
            case CPU_TIME -> base;
            case DURATION -> base * (s == DemoScenario.MAIN_DEPS_CONFLICT ? 2.2 : 1.3);
            case MACHINES -> machines;
            case ENTITIES -> (int) (world.u(72, key) * 30) + (hot ? 80 : 0);
            case FORCED -> world.u(73, key) < 0.01 ? 1 : 0;
            case BLOCK_UPDATES -> world.u(74, key) * 50;
            case REDSTONE -> world.u(75, key) < 0.05 ? world.u(76, key) * 200 : 0;
            case GROUPS -> (int) (world.u(77, key) * 3);
            case CROSS_REGION_DEPS -> world.u(78, key) < 0.03 ? 1 : 0;
            case LOAD_STATUS -> 1;
        };
    }

    MapPage map(DemoScenario s, MapQuery q, AccessProfile me, long nowMs, boolean split, long splitRevision) {
        int per = MapCoordinates.chunksPerCell(q.zoom());
        int c0x = MapCoordinates.blockToCell(q.minBlockX(), q.zoom()), c1x = MapCoordinates.blockToCell(q.maxBlockX(), q.zoom());
        int c0z = MapCoordinates.blockToCell(q.minBlockZ(), q.zoom()), c1z = MapCoordinates.blockToCell(q.maxBlockZ(), q.zoom());
        long cells = (long) (c1x - c0x + 1) * (c1z - c0z + 1);
        if (cells * per * per > 1_048_576L) throw new IllegalArgumentException("area too large for this zoom: raise the zoom");
        long revision = Math.max(nowMs / 2000, splitRevision);
        long tSec = revision * 2;
        List<RegionSummary> regs = s == DemoScenario.EMPTY ? List.of() : regions(s, tSec, split);
        boolean staff = me.has(Permission.VIEW_SERVER);
        // machines per chunk (only those the user may see)
        Map<Long, Integer> mc = new HashMap<>();
        Map<Long, List<WorldObjectRef>> refs = new HashMap<>();
        int n = world.machineCount(s);
        for (int i = 0; i < n; i++) {
            String dim = DemoWorld.DIMS[i % 7 == 0 ? 1 : 0];
            if (!dim.equals(q.dimension())) continue;
            int[] p = world.pos(i);
            if (!staff && !OwnershipPolicy.visible(OwnershipPolicy.visibility(me, DemoWorld.ALEX, world.ownerOf(i, own)))) continue;
            long k = (((long) MapCoordinates.blockToChunk(p[0])) << 32) ^ (MapCoordinates.blockToChunk(p[2]) & 0xffffffffL);
            mc.merge(k, 1, Integer::sum);
            List<WorldObjectRef> l = refs.computeIfAbsent(k, x -> new ArrayList<>());
            if (l.size() < 3) l.add(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, dim + "@" + p[0] + "," + p[1] + "," + p[2]));
        }
        List<MapCell> all = new ArrayList<>();
        for (int cz = c0z; cz <= c1z; cz++) {
            for (int cx = c0x; cx <= c1x; cx++) {
                int loaded = 0, total = per * per, machines = 0, ents = 0, region = RegionSummary.NONE;
                double sum = 0, sumPrev = 0;
                boolean measured = false, hidden = false;
                List<WorldObjectRef> objs = new ArrayList<>();
                for (int dz = 0; dz < per; dz++) {
                    for (int dx = 0; dx < per; dx++) {
                        int chx = cx * per + dx, chz = cz * per + dz;
                        if (!staff && !ownChunk(q.dimension(), chx, chz)) { hidden = true; continue; }
                        RegionSummary r = regionAt(regs, q.dimension(), chx, chz);
                        if (r == null) continue;
                        loaded++;
                        region = region == RegionSummary.NONE ? r.id() : region == r.id() ? region : MapCell.MIXED;
                        long k = (((long) chx) << 32) ^ (chz & 0xffffffffL);
                        int m = mc.getOrDefault(k, 0);
                        machines += m;
                        ents += (int) chunkValue(s, MapLayer.ENTITIES, q.dimension(), chx, chz, tSec, m);
                        sum += chunkValue(s, q.layer(), q.dimension(), chx, chz, tSec, m);
                        sumPrev += q.sinceRevision() >= 0 ? chunkValue(s, q.layer(), q.dimension(), chx, chz, q.sinceRevision() * 2, m) : 0;
                        measured = true;
                        for (WorldObjectRef o : refs.getOrDefault(k, List.of())) if (objs.size() < 3) objs.add(o);
                    }
                }
                MapCell.Status st = hidden && loaded == 0 ? MapCell.Status.HIDDEN : loaded == 0 ? MapCell.Status.NOT_LOADED
                        : loaded < total ? MapCell.Status.PARTLY_LOADED : MapCell.Status.LOADED;
                if (q.sinceRevision() >= 0 && q.sinceRevision() < splitRevision) sumPrev = Double.NaN;   // outline changed: resend
                if (q.sinceRevision() >= 0 && measured && Math.abs(sum - sumPrev) < 1e-9) continue;   // delta: unchanged
                if (q.sinceRevision() >= 0 && !measured) continue;
                Measure v = measured ? Measure.of(sum, q.layer().unit) : Measure.unknown(q.layer().unit);
                all.add(new MapCell(cx, cz, q.zoom(), total, loaded, st, region, v, st == MapCell.Status.HIDDEN ? -1 : machines,
                        st == MapCell.Status.HIDDEN ? -1 : ents, objs));
            }
        }
        int from = 0;
        if (q.cursor() != null) {
            try { from = Integer.parseInt(q.cursor()); } catch (NumberFormatException e) { from = 0; }
        }
        from = Math.max(0, Math.min(from, all.size()));
        int to = Math.min(all.size(), from + q.maxCells());
        List<RegionOutline> outlines = new ArrayList<>();
        if (staff) {
            int b0x = MapCoordinates.blockToChunk(q.minBlockX()), b1x = MapCoordinates.blockToChunk(q.maxBlockX());
            int b0z = MapCoordinates.blockToChunk(q.minBlockZ()), b1z = MapCoordinates.blockToChunk(q.maxBlockZ());
            for (RegionSummary r : regs) {
                if (!r.dimension().equals(q.dimension()) || r.maxChunkX() < b0x || r.minChunkX() > b1x || r.maxChunkZ() < b0z || r.minChunkZ() > b1z) continue;
                double ms = r.tickMs().orElse(0);
                outlines.add(new RegionOutline(r.id(), r.dimension(), r.minChunkX(), r.minChunkZ(), r.maxChunkX(), r.maxChunkZ(),
                        Measure.of(ms > 50 ? 1000 / ms : 20, "tps"), Measure.of(ms, "ms"), Measure.of(ms * 1.4, "ms"),
                        Measure.of(r.id() == 7 && s == DemoScenario.REGION_OVERLOADED ? 412 : 3, "count"), Measure.of(0, "ticks"),
                        Measure.of(ms * 0.2, "ms"), me.has(Permission.VIEW_ALL_MACHINES) ? List.of(GROUP) : List.of()));
            }
        }
        List<Integer> removed = q.sinceRevision() >= 0 && q.sinceRevision() < splitRevision ? List.of(7) : List.of();
        return new MapPage(q.dimension(), q.layer(), q.zoom(), q.intervalSeconds(), revision, q.sinceRevision() >= 0, q.layer().unit,
                q.layer() == MapLayer.CPU_TIME || q.layer() == MapLayer.DURATION ? "±0.01 ms (demo)" : "exact count (demo)",
                "per-chunk measurement; work not attributable to a chunk is in RegionOutline.unattributedMs (never spread over chunks)",
                all.subList(from, to), from == 0 ? outlines : List.of(), from == 0 ? removed : List.of(),
                to < all.size() ? Integer.toString(to) : null, to >= all.size());
    }

    /** Demo claims of the user (alex): overworld blocks x &lt; 128, z -360..-300 → chunks x ≤ 7, z -23..-19. */
    static boolean ownChunk(String dim, int cx, int cz) { return dim.equals(OW) && cx <= 7 && cx >= -8 && cz >= -23 && cz <= -19; }

    // ------------------------------------------------------------------ objects

    WorldObject object(WorldObjectRef ref, int maxBlocks, AccessProfile me, DemoScenario s, long nowMs, long tick) {
        boolean staff = me.has(Permission.VIEW_ALL_MACHINES);
        ExecutorRef r7 = exec("region-7"), r8 = exec("region-8");
        switch (ref.id()) {
            case MINER -> {
                if (!visible(me, OW, 100, 64, -330)) return null;
                return new WorldObject(ref, OW, List.of(new int[] {100, 64, -330}), List.of(), false, 1, MINER, null, null, 7, "RUNNING",
                        Measure.of(0.42, "ms/tick"), 10, "REGION", "region:" + OW + "#7", "regions", "region " + OW + "#7", r8,
                        new WorldObject.Run(r7, tick - 1, nowMs - 50, Measure.of(0.41, "ms")), -1,
                        List.of(new WorldObject.Share(r7, Measure.of(2.6, "ms"), Measure.of(0.62, "share")),
                                new WorldObject.Share(r8, Measure.of(1.6, "ms"), Measure.of(0.38, "share"))),
                        List.of(new WorldObject.Migration(tick - 120, nowMs - 6000, r7, r8, "work stealing: region-7 busy"),
                                new WorldObject.Migration(tick - 40, nowMs - 2000, r8, r7, "returned after round"),
                                new WorldObject.Migration(tick - 2, nowMs - 100, r7, r8, "work stealing: region-7 busy")), tick, nowMs);
            }
            case FURNACE -> {
                if (!visible(me, OW, 110, 64, -332)) return null;
                return new WorldObject(ref, OW, List.of(new int[] {110, 64, -332}), List.of(), false, 1, FURNACE, null, null, 7, "SLEEP",
                        Measure.of(0.0004, "ms/tick"), 10, "SLEEP", "region:" + OW + "#7", "regions", "region " + OW + "#7", null,
                        new WorldObject.Run(r7, tick - 600, nowMs - 30_000, Measure.of(0.01, "ms")), -1, List.of(), List.of(), tick, nowMs);
            }
            case BROKEN -> {
                if (!staff) return null;
                return new WorldObject(ref, OW, List.of(new int[] {-200, 40, 50}), List.of(), false, 1, BROKEN, null, null, 2, "QUARANTINE",
                        Measure.unknown("ms/tick"), 10, "QUARANTINE", "quarantine", "", "region " + OW + "#2", null,
                        new WorldObject.Run(exec("region-2"), tick - 2400, nowMs - 120_000, Measure.of(3.1, "ms")), -1, List.of(), List.of(), tick, nowMs);
            }
            default -> { }
        }
        if (ref.kind() == WorldObjectRef.Kind.NETWORK || ref.kind() == WorldObjectRef.Kind.GROUP) {
            if (!(ref.id().equals("net:" + NET) || ref.id().equals(GROUP))) return null;
            if (!staff) return null;   // a network spanning several owners is staff data in the demo
            List<int[]> blocks = new ArrayList<>();
            int total = 40;
            for (int i = 0; i < total && blocks.size() < maxBlocks; i++) blocks.add(new int[] {300 + (i % 8), 70, -100 + i / 8});
            List<WorldObject.Share> dist = List.of(new WorldObject.Share(exec("ae2-1"), Measure.of(4.1, "ms"), Measure.of(0.41, "share")),
                    new WorldObject.Share(exec("ae2-2"), Measure.of(3.4, "ms"), Measure.of(0.34, "share")),
                    new WorldObject.Share(exec("ae2-3"), Measure.of(2.5, "ms"), Measure.of(0.25, "share")));
            return new WorldObject(ref, OW, blocks, List.of(new int[] {300, 70, -100, 307, 70, -96}), blocks.size() < total, total, null,
                    "net:" + NET, GROUP, 9, "RUNNING", Measure.of(1.0, "ms/tick"), 10, "PARALLEL", "ae2-grid:alpha", "ae2-grid", "group " + GROUP,
                    null, new WorldObject.Run(exec("ae2-1"), tick - 1, nowMs - 50, Measure.of(0.9, "ms")), -1, dist, List.of(), tick, nowMs);
        }
        if (ref.kind() == WorldObjectRef.Kind.MACHINE) {
            int i = indexOf(ref.id(), s);
            if (i < 0) return null;
            Optional<OwnershipProvider.Owner> o = world.ownerOf(i, own);
            if (!OwnershipPolicy.visible(OwnershipPolicy.visibility(me, DemoWorld.ALEX, o))) return null;
            int[] p = world.pos(i);
            String mode = world.mode(i, s);
            String dim = DemoWorld.DIMS[i % 7 == 0 ? 1 : 0];
            boolean running = mode.equals("REGION") || mode.equals("MAIN");
            ExecutorRef ex = mode.equals("MAIN") ? exec("main") : exec("region-" + (i % 12));
            return new WorldObject(ref, dim, List.of(p), List.of(), false, 1, ref.id(), null, null, i % 12, running ? "RUNNING" : mode,
                    Measure.of(world.cost(i, s), "ms/tick"), 10, mode, mode.equals("MAIN") ? "main" : "region:" + dim + "#" + (i % 12), "regions",
                    "region " + dim + "#" + (i % 12), running ? ex : null, new WorldObject.Run(ex, tick - 1, nowMs - 50, Measure.of(world.cost(i, s), "ms")),
                    -1, List.of(), List.of(), tick, nowMs);
        }
        return null;
    }

    private boolean visible(AccessProfile me, String dim, int x, int y, int z) {
        return OwnershipPolicy.visible(OwnershipPolicy.visibility(me, DemoWorld.ALEX, own.ownerAt(dim, x, y, z)));
    }

    private Map<String, Integer> index;
    private DemoScenario indexed;

    private synchronized int indexOf(String id, DemoScenario s) {
        if (index == null || indexed != s) {
            index = new HashMap<>();
            for (int i = 0; i < world.machineCount(s); i++) {
                int[] p = world.pos(i);
                index.putIfAbsent(DemoWorld.DIMS[i % 7 == 0 ? 1 : 0] + "@" + p[0] + "," + p[1] + "," + p[2], i);
            }
            indexed = s;
        }
        return index.getOrDefault(id, -1);
    }

    List<WorldObject> at(String dim, int x, int y, int z, AccessProfile me, DemoScenario s, long nowMs, long tick) {
        List<WorldObject> out = new ArrayList<>();
        String id = dim + "@" + x + "," + y + "," + z;
        WorldObject m = object(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, id), 64, me, s, nowMs, tick);
        if (m != null) out.add(m);
        if (dim.equals(OW) && x >= 300 && x <= 307 && y == 70 && z >= -100 && z <= -96) {
            WorldObject g = object(new WorldObjectRef(WorldObjectRef.Kind.GROUP, GROUP), 64, me, s, nowMs, tick);
            WorldObject n = object(new WorldObjectRef(WorldObjectRef.Kind.NETWORK, "net:" + NET), 64, me, s, nowMs, tick);
            if (g != null) out.add(g);
            if (n != null) out.add(n);
        }
        return out;
    }

    // ------------------------------------------------------------------ executors and tasks

    List<ExecutorInfo> executors(DemoScenario s, long nowMs) {
        List<ExecutorInfo> out = new ArrayList<>();
        long t = nowMs / 1000;
        boolean mainHot = s == DemoScenario.MAIN_OVERLOADED || s == DemoScenario.MAIN_DEPS_CONFLICT || s == DemoScenario.LOW_TPS;
        out.add(new ExecutorInfo(exec("main"), "MAIN", "RUNNING", "", Measure.of(mainHot ? 0.97 : 0.35, "share"), Measure.of(mainHot ? 960 : 340, "ms/s"),
                mainHot ? 14 : 0, new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:main-tick"), 10));
        for (int r = 0; r < 12; r++) {
            double busy = Math.max(0, Math.min(1, 0.15 + 0.1 * world.wave(90 + r, t) + (r == 7 && s == DemoScenario.REGION_OVERLOADED ? 0.8 : 0)
                    + (s == DemoScenario.HIGH_CPU ? 0.55 : 0)));
            boolean idle = busy < 0.12;
            out.add(new ExecutorInfo(exec("region-" + r), "REGION", idle ? "IDLE" : "RUNNING", idle ? "no due round (region asleep)" : "",
                    Measure.of(busy, "share"), Measure.of(busy * 1000, "ms/s"), r == 7 && s == DemoScenario.REGION_OVERLOADED ? 412 : 2,
                    idle ? null : new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:round-" + r), 10));
        }
        for (int a = 1; a <= 3; a++) {
            out.add(new ExecutorInfo(exec("ae2-" + a), "DOMAIN", "RUNNING", "", Measure.of(0.3, "share"), Measure.of(300, "ms/s"), 1,
                    new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:net-alpha-" + a), 10));
        }
        boolean gen = s == DemoScenario.CHUNK_GENERATION;
        for (int g = 1; g <= 2; g++) {
            out.add(new ExecutorInfo(exec("gen-" + g), "WORLDGEN", gen ? "RUNNING" : "IDLE", gen ? "" : "UNKNOWN", Measure.of(gen ? 0.9 : 0.0, "share"),
                    Measure.unknown("ms/s"), gen ? 240 : 0, gen ? new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:gen-" + g) : null, 10));
        }
        out.add(new ExecutorInfo(exec("io"), "IO", "WAITING", "waiting for disk (demo)", Measure.of(0.05, "share"), Measure.unknown("ms/s"), 3, null, 10));
        return out;
    }

    Page<TaskInfo> tasks(DemoScenario s, TaskQuery q, long nowMs) {
        List<TaskInfo> all = new ArrayList<>();
        for (ExecutorInfo e : executors(s, nowMs)) {
            if (e.currentTask() == null) continue;
            WorldObjectRef owner = e.ref().pool().equals("regions") ? new WorldObjectRef(WorldObjectRef.Kind.REGION, OW + "#" + e.ref().id().substring(12))
                    : e.ref().pool().equals("ae2-grid") ? new WorldObjectRef(WorldObjectRef.Kind.NETWORK, "net:" + NET)
                    : e.ref().pool().equals("main") ? new WorldObjectRef(WorldObjectRef.Kind.REGION, "main") : new WorldObjectRef(WorldObjectRef.Kind.REGION, "worldgen");
            String type = e.kind().equals("REGION") ? "region-round" : e.kind().equals("DOMAIN") ? "network-tick" : e.kind().equals("WORLDGEN") ? "worldgen" : "server-tick";
            all.add(new TaskInfo(e.currentTask(), type, owner, e.ref(), "RUNNING", Measure.of(e.queueDepth() * 0.4, "ms"), Measure.of(e.busy().value() * 50, "ms"),
                    e.cpu().isKnown() ? Measure.of(e.cpu().value() / 20, "ms") : Measure.unknown("ms"), List.of(), List.of(),
                    type.equals("worldgen") ? Measure.of(0.4, "share") : Measure.unknown("share"), false));
        }
        all.add(new TaskInfo(new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:miner"), "machine", new WorldObjectRef(WorldObjectRef.Kind.MACHINE, MINER),
                exec("region-8"), "RUNNING", Measure.of(0.2, "ms"), Measure.of(0.42, "ms"), Measure.of(0.4, "ms"), List.of(), List.of(), Measure.unknown("share"), false));
        all.add(new TaskInfo(new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:group-12-merge"), "group", new WorldObjectRef(WorldObjectRef.Kind.GROUP, GROUP),
                null, "WAITING", Measure.of(3.5, "ms"), Measure.unknown("ms"), Measure.unknown("ms"), List.of("lock:ae2-grid:alpha"),
                List.of(new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:net-alpha-1")), Measure.unknown("share"), false));
        all.add(new TaskInfo(new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:save"), "save", new WorldObjectRef(WorldObjectRef.Kind.REGION, "io"),
                null, "QUEUED", Measure.of(12, "ms"), Measure.unknown("ms"), Measure.unknown("ms"), List.of(), List.of(), Measure.unknown("share"), false));
        String f = DemoWorld.lower(q.filter());
        List<TaskInfo> sel = new ArrayList<>();
        for (TaskInfo t : all) {
            if (f != null && !(t.ref().id().contains(f) || t.type().contains(f) || t.owner().id().toLowerCase().contains(f)
                    || t.executor() != null && t.executor().id().contains(f))) continue;
            switch (q.view()) {
                case REGIONS -> { if (t.owner().kind() != WorldObjectRef.Kind.REGION) continue; }
                case GROUPS -> { if (t.owner().kind() != WorldObjectRef.Kind.GROUP) continue; }
                case NETWORKS -> { if (t.owner().kind() != WorldObjectRef.Kind.NETWORK) continue; }
                default -> { }
            }
            sel.add(t);
        }
        Comparator<TaskInfo> c = switch (q.sort()) {
            case DURATION -> Comparator.comparingDouble((TaskInfo t) -> -t.duration().orElse(-1));
            case QUEUED -> Comparator.comparingDouble((TaskInfo t) -> -t.queued().orElse(-1));
            case CPU -> Comparator.comparingDouble((TaskInfo t) -> -t.cpu().orElse(-1));
            case ID -> Comparator.comparing((TaskInfo t) -> t.ref().id());
        };
        sel.sort(c);
        return DemoProvider.page(sel, q.page());
    }
}
