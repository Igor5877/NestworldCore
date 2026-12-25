package net.nestworld.inspector.sdk.network;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.world.*;

/**
 * SDK 0.4.0: load map (INS-024), world objects (INS-025, the part the Core knows without a new hook) and tasks (INS-034)
 * from Core sections. Joins only what the server already serves: map cells {@code core.map} + region rows
 * {@code core.region} + groups {@code core.maindeps}; tasks = {@code core.threads} + {@code core.region} +
 * {@code core.maindeps}. A value the server does not give stays unknown. Pure except {@link MapStore} (worker thread only).
 */
final class WorldMapping {
    private WorldMapping() {}

    // ------------------------------------------------------------------ map

    /** Cells and outlines of the last answers per query: the source of deltas and of removed outlines. Bounded. */
    static final class MapStore {
        static final int MAX_SNAPSHOTS = 16, MAX_CELLS = 200_000;

        static final class Snap {
            final String key;
            final long revision;
            /** Cells that have data (absent = the fill status); value-compared for deltas. */
            final Map<Long, MapCell> cells = new HashMap<>();
            final Set<Integer> regions = new HashSet<>();
            /** Cell indexes [0, covered) were read. */
            int covered;
            boolean regionsKnown;
            /** Revision this run is a delta of, or -1. */
            long base = -1;

            Snap(String key, long revision) {
                this.key = key;
                this.revision = revision;
            }
        }

        private final Map<Long, Snap> byRevision = new LinkedHashMap<>();
        private long last;

        Snap open(String key, long nowMs) {
            last = Math.max(nowMs, last + 1);
            Snap s = new Snap(key, last);
            byRevision.put(last, s);
            long cells = 0;
            for (Snap x : byRevision.values()) cells += x.cells.size();
            while (byRevision.size() > 2 && (byRevision.size() > MAX_SNAPSHOTS || cells > MAX_CELLS)) {
                cells -= byRevision.remove(byRevision.keySet().iterator().next()).cells.size();   // least recently used
            }
            return s;
        }

        Snap get(String key, long revision) {
            Snap s = byRevision.get(revision);
            if (s == null || !s.key.equals(key)) return null;
            byRevision.remove(revision);
            byRevision.put(revision, s);       // most recently used: a base in use is not dropped
            return s;
        }

        void clear() { byRevision.clear(); }
    }

    static String key(MapQuery q) {
        return q.dimension() + "|" + q.minBlockX() + "," + q.minBlockZ() + "," + q.maxBlockX() + "," + q.maxBlockZ() + "|" + q.zoom() + "|" + q.layer();
    }

    /** Cursor "&lt;revision of the run&gt;:&lt;next cell index&gt;"; {0, 0} for the first page; null when it is not a cursor. */
    static long[] cursor(MapQuery q) {
        if (q.cursor() == null) return new long[] {0, 0};
        int c = q.cursor().indexOf(':');
        try {
            long rev = Long.parseLong(q.cursor().substring(0, Math.max(0, c)));
            int from = Integer.parseInt(q.cursor().substring(c + 1));
            return rev > 0 && from >= 0 ? new long[] {rev, from} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Map<String, Object> mapArgs(MapQuery q) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("dim", q.dimension());
        a.put("area", new int[] {q.minBlockX(), q.minBlockZ(), q.maxBlockX(), q.maxBlockZ()});
        a.put("zoom", q.zoom());
        a.put("layer", q.layer().name());
        a.put("max", q.maxCells());
        long[] c = cursor(q);
        if (c != null && c[1] > 0) a.put("from", (int) c[1]);
        return a;
    }

    /**
     * @param d       core.map payload
     * @param regions core.region payload (null = not available to this user or not asked: no outlines)
     * @param groups  core.maindeps payload (null = no top groups)
     * @param outlinesMissing this user may see outlines, but the server did not answer that part (said in the attribution)
     */
    static MapPage map(MapQuery q, Map<String, Object> d, Map<String, Object> regions, Map<String, Object> groups, boolean outlinesMissing,
                       MapStore store, long nowMs) {
        Map<String, Object> h = Nbt.compound(d, "h");
        int[] g = Nbt.ints(h, "grid");
        if (g.length != 4) throw new IllegalStateException("no grid in core.map");
        int from = Nbt.i(h, "from", 0), to = Nbt.i(h, "to", from), nx = g[2], total = g[2] * g[3];
        int per = MapCoordinates.chunksPerCell(q.zoom());
        String key = key(q);
        long[] cur = cursor(q);
        MapStore.Snap s = cur != null && cur[0] > 0 ? store.get(key, cur[0]) : null;
        if (s == null) {
            s = store.open(key, nowMs);
            if (from == 0) s.base = q.sinceRevision();
        }
        MapStore.Snap base = s.base >= 0 ? store.get(key, s.base) : null;   // unknown revision → full answer
        MapCell.Status fill = "HIDDEN".equals(Nbt.str(h, "fill")) ? MapCell.Status.HIDDEN : MapCell.Status.NOT_LOADED;
        String unit = q.layer().unit;
        List<MapCell> cells = new ArrayList<>();
        for (int i = from; i < to; i++) {
            int cx = g[0] + i % nx, cz = g[1] + i / nx;
            long k = ((long) cx << 32) ^ (cz & 0xffffffffL);
            int[] a = Nbt.ints(d, "c:" + cx + "," + cz);
            MapCell c = null;
            if (a.length >= 5) {
                float v = Float.intBitsToFloat(a[4]);
                List<WorldObjectRef> objs = new ArrayList<>();
                int[] o = Nbt.ints(d, "o:" + cx + "," + cz);
                for (int j = 0; j + 2 < o.length; j += 3) {
                    objs.add(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, q.dimension() + "@" + o[j] + "," + o[j + 1] + "," + o[j + 2]));
                }
                c = new MapCell(cx, cz, q.zoom(), per * per, a[0], a[0] >= per * per ? MapCell.Status.LOADED : MapCell.Status.PARTLY_LOADED,
                        a[1] == Integer.MIN_VALUE ? RegionSummary.NONE : a[1], Float.isNaN(v) ? Measure.unknown(unit) : Measure.of(round(v), unit), a[2], a[3], objs);
                s.cells.put(k, c);
            }
            if (base != null && i < base.covered && java.util.Objects.equals(c, base.cells.get(k))) continue;
            cells.add(c != null ? c : new MapCell(cx, cz, q.zoom(), per * per, 0, fill, RegionSummary.NONE, Measure.unknown(unit), -1, -1, List.of()));
        }
        if (from <= s.covered) s.covered = Math.max(s.covered, to);
        List<RegionOutline> outlines = regions == null || from > 0 ? List.of() : outlines(q, regions, groups);
        List<Integer> removed = new ArrayList<>();
        if (regions != null && from == 0) {
            s.regionsKnown = true;
            for (RegionOutline o : outlines) s.regions.add(o.regionId());
            if (base != null && base.regionsKnown) for (int id : new java.util.TreeSet<>(base.regions)) if (!s.regions.contains(id)) removed.add(id);
        }
        int window = Nbt.has(h, "windowS") ? Math.max(1, (int) Math.round(Nbt.num(h, "windowS"))) : q.intervalSeconds();
        String attribution = Nbt.str(h, "attribution");
        if (Nbt.has(h, "windowS")) attribution += "; the server's window is " + window + " s and cannot be chosen (asked: " + q.intervalSeconds() + " s)";
        if (Nbt.has(h, "entities")) attribution += "; entities: " + Nbt.str(h, "entities");
        if (outlinesMissing) attribution += "; region outlines: no answer yet";
        boolean more = to < total;
        return new MapPage(q.dimension(), q.layer(), q.zoom(), window, s.revision, base != null, unit, Nbt.str(h, "precision"), attribution, cells, outlines, removed,
                more ? s.revision + ":" + to : null, !more);
    }

    /** float → the shortest decimal double (0.42f is 0.42, not 0.41999998…). */
    private static double round(float v) { return Double.parseDouble(Float.toString(v)); }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> regionRows(Map<String, Object> d) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : new TreeMap<>(d).entrySet()) {
            if (e.getKey().startsWith("r:") && e.getValue() instanceof Map) out.add((Map<String, Object>) e.getValue());
        }
        return out;
    }

    private static List<RegionOutline> outlines(MapQuery q, Map<String, Object> regions, Map<String, Object> groups) {
        int b0x = MapCoordinates.blockToChunk(q.minBlockX()), b1x = MapCoordinates.blockToChunk(q.maxBlockX());
        int b0z = MapCoordinates.blockToChunk(q.minBlockZ()), b1z = MapCoordinates.blockToChunk(q.maxBlockZ());
        List<RegionOutline> out = new ArrayList<>();
        for (Map<String, Object> r : regionRows(regions)) {
            int[] b = Nbt.ints(r, "b");
            if (!q.dimension().equals(Nbt.str(r, "dim")) || b.length != 4 || b[2] < b0x || b[0] > b1x || b[3] < b0z || b[1] > b1z) continue;
            // measured region time minus attributed chunk time would mix two windows of different length: not calculated
            out.add(new RegionOutline(Nbt.i(r, "id", RegionSummary.NONE), q.dimension(), b[0], b[1], b[2], b[3], TelemetryMapping.m(r, "tps", "tps"),
                    TelemetryMapping.m(r, "msptAvg", "ms"), TelemetryMapping.m(r, "msptP95", "ms"), TelemetryMapping.m(r, "fifoDepth", "count"),
                    TelemetryMapping.m(r, "tickDebt", "ticks"), Measure.unknown("ms"), topGroups(q.dimension(), b, groups)));
        }
        return out;
    }

    /** The three groups with the most measured job time whose bounds touch the region (they run beside it, not in it). */
    private static List<String> topGroups(String dim, int[] region, Map<String, Object> groups) {
        if (groups == null) return List.of();
        List<DependencyGraph.Node> l = new ArrayList<>();
        for (Map<String, Object> x : Nbt.compounds(groups, "nodes")) {
            DependencyGraph.Node n = TelemetryMapping.node(x);
            int[] b = n.bounds();
            if (!n.dimension().equals(dim) || b.length != 6 || !n.ms().isKnown()) continue;
            if (b[3] >> 4 < region[0] || b[0] >> 4 > region[2] || b[5] >> 4 < region[1] || b[2] >> 4 > region[3]) continue;
            l.add(n);
        }
        l.sort(Comparator.comparingDouble((DependencyGraph.Node n) -> -n.ms().value()));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < Math.min(3, l.size()); i++) out.add("group:" + l.get(i).id());
        return out;
    }

    // ------------------------------------------------------------------ objects

    static WorldObjectRef.Kind kind(String s) {
        try {
            return WorldObjectRef.Kind.valueOf(s);
        } catch (IllegalArgumentException e) {
            return WorldObjectRef.Kind.MACHINE;
        }
    }

    static List<WorldObject> objects(Map<String, Object> d, long nowMs) {
        List<WorldObject> out = new ArrayList<>();
        for (Map<String, Object> x : Nbt.compounds(d, "objects")) {
            WorldObjectRef.Kind k = kind(Nbt.str(x, "kind"));
            String id = Nbt.str(x, "id");
            int[] p = Nbt.ints(x, "pos"), b = Nbt.ints(x, "box");
            List<int[]> blocks = new ArrayList<>();
            for (int i = 0; i + 2 < p.length; i += 3) blocks.add(new int[] {p[i], p[i + 1], p[i + 2]});
            int total = Nbt.i(x, "total", blocks.size());
            // a region is bound to its thread; for a machine the Core knows the assigned thread, not who runs it right now
            ExecutorRef ex = Nbt.has(x, "threadId") ? new ExecutorRef(Nbt.str(x, "threadId"), Nbt.str(x, "thread"), "REGION") : null;
            Measure ms = Nbt.has(x, "roundMs") ? TelemetryMapping.m(x, "roundMs", "ms/tick") : Measure.unknown("ms/tick");
            out.add(new WorldObject(new WorldObjectRef(k, id), Nbt.str(x, "dim"), blocks, b.length == 6 ? List.of(b) : List.of(), blocks.size() < total, total,
                    k == WorldObjectRef.Kind.MACHINE ? id : null, null, k == WorldObjectRef.Kind.GROUP ? id : Nbt.has(x, "group") ? Nbt.str(x, "group") : null,
                    Nbt.i(x, "region", RegionSummary.NONE), Nbt.str(x, "state"), ms, 0, Nbt.str(x, "mode"), Nbt.str(x, "domain"), Nbt.str(x, "pool"),
                    Nbt.str(x, "owner"), ex, null, -1, List.of(), List.of(), -1, nowMs));
        }
        return out;
    }

    // ------------------------------------------------------------------ tasks

    static WorldObjectRef task(String id) { return new WorldObjectRef(WorldObjectRef.Kind.TASK, "task:" + id); }

    static String roundId(String dim, int region) { return "round-" + dim + "#" + region; }

    /** Executors with the task each one is bound to (a link only while the thread is running: idle = no current task). */
    static List<ExecutorInfo> executors(Map<String, Object> d) {
        List<ExecutorInfo> out = new ArrayList<>();
        for (ExecutorInfo e : TelemetryMapping.executors(TelemetryMapping.threads(d))) {
            WorldObjectRef t = e.state().equals("RUNNING") ? boundTask(e, d) : null;
            out.add(t == null ? e : new ExecutorInfo(e.ref(), e.kind(), e.state(), e.idleReason(), e.busy(), e.cpu(), e.queueDepth(), t, e.intervalSeconds()));
        }
        return out;
    }

    /** Main thread → server tick; region thread → its region's round; domain thread → its domain. Else null. */
    private static WorldObjectRef boundTask(ExecutorInfo e, Map<String, Object> d) {
        if (e.kind().equals("MAIN")) return task("main-tick");
        Map<String, Object> t = Nbt.compound(d, "t:" + e.ref().id());
        if (e.kind().equals("REGION")) return Nbt.has(t, "regionDim") ? task(roundId(Nbt.str(t, "regionDim"), Nbt.i(t, "regionId", 0))) : null;
        if (e.kind().equals("DOMAIN")) {
            for (Map<String, Object> x : Nbt.compounds(d, "domains")) if (Nbt.str(x, "thread").equals(e.ref().name())) return task("domain-" + Nbt.str(x, "name"));
        }
        return null;
    }

    /**
     * The periodic work the Core runs now. Rows: the server tick, one round per region, one per execution domain, one per
     * applied MAIN-DEPS group. {@code cancellable} is always false: no Core task supports safe cooperative cancellation.
     */
    static Page<TaskInfo> tasks(TaskQuery q, Map<String, Object> threads, Map<String, Object> regions, Map<String, Object> groups) {
        Map<String, ExecutorInfo> byTask = new HashMap<>();
        ExecutorInfo main = null;
        for (ExecutorInfo e : TelemetryMapping.executors(TelemetryMapping.threads(threads))) {
            WorldObjectRef t = boundTask(e, threads);
            if (t != null) byTask.putIfAbsent(t.id(), e);
            if (e.kind().equals("MAIN")) main = e;
        }
        Measure none = Measure.unknown("ms"), noProgress = Measure.unknown("share");
        List<TaskInfo> all = new ArrayList<>();
        List<WorldObjectRef> barrier = new ArrayList<>();
        if (regions != null) {
            for (Map<String, Object> r : regionRows(regions)) {
                String rid = Nbt.str(r, "dim") + "#" + Nbt.i(r, "id", 0), mode = Nbt.str(r, "mode");
                if (mode.equals("RETIRED")) continue;
                WorldObjectRef ref = task(roundId(Nbt.str(r, "dim"), Nbt.i(r, "id", 0)));
                if (mode.equals("BARRIER")) barrier.add(ref);
                ExecutorInfo e = byTask.get(ref.id());
                all.add(new TaskInfo(ref, "region-round", new WorldObjectRef(WorldObjectRef.Kind.REGION, rid), e == null ? null : e.ref(),
                        mode.equals("DISABLED") ? "UNKNOWN" : state(e, Nbt.i(r, "fifoDepth", 0)), none, TelemetryMapping.m(r, "msptAvg", "ms"), perTick(e), List.of(), List.of(),
                        noProgress, false));
            }
        }
        if (main != null) {
            // the tick ends only when every barrier region finished its round
            all.add(new TaskInfo(task("main-tick"), "server-tick", new WorldObjectRef(WorldObjectRef.Kind.REGION, "main"), main.ref(), state(main, 0), none,
                    TelemetryMapping.m(Nbt.compound(Nbt.compound(threads, "mainWaits"), "kpi"), "tickMs", "ms"), perTick(main), List.of(), barrier, noProgress, false));
        }
        for (Map<String, Object> x : Nbt.compounds(threads, "domains")) {
            WorldObjectRef ref = task("domain-" + Nbt.str(x, "name"));
            ExecutorInfo e = byTask.get(ref.id());
            long jobs = Nbt.l(x, "jobs", 0);
            double ms = Nbt.num(x, "jobMsTotal");
            all.add(new TaskInfo(ref, "domain-jobs", new WorldObjectRef(WorldObjectRef.Kind.EXECUTOR, e == null ? "domain:" + Nbt.str(x, "name") : e.ref().id()),
                    e == null ? null : e.ref(), state(e, Nbt.i(x, "pending", 0)), none, jobs > 0 && !Double.isNaN(ms) ? Measure.of(ms / jobs, "ms") : none, perTick(e),
                    List.of(), List.of(), noProgress, false));
        }
        if (groups != null) {
            Map<String, List<WorldObjectRef>> serial = new HashMap<>();
            for (Map<String, Object> x : Nbt.compounds(groups, "edges")) {
                if (!"serialized_with".equals(Nbt.str(x, "type"))) continue;
                serial.computeIfAbsent(Nbt.str(x, "from"), k -> new ArrayList<>()).add(task("group-" + Nbt.str(x, "to")));
            }
            for (Map<String, Object> x : Nbt.compounds(groups, "nodes")) {
                DependencyGraph.Node n = TelemetryMapping.node(x);
                if (!n.state().equals("ACTIVE")) continue;       // released / demoted: its machines take their normal route
                // jobs of a group run on any worker of the pool: no executor is named
                all.add(new TaskInfo(task("group-" + n.id()), "group", new WorldObjectRef(WorldObjectRef.Kind.GROUP, "group:" + n.id()), null, "UNKNOWN", none,
                        n.jobs() > 0 && n.ms().isKnown() ? Measure.of(n.ms().value() / n.jobs(), "ms") : none, none, List.of(),
                        serial.getOrDefault(n.id(), List.of()), noProgress, false));
            }
        }
        String f = q.filter() == null || q.filter().isBlank() ? null : q.filter().toLowerCase(Locale.ROOT);
        List<TaskInfo> sel = new ArrayList<>();
        for (TaskInfo t : all) {
            if (f != null && !(has(t.ref().id(), f) || has(t.type(), f) || has(t.owner().id(), f)
                    || t.executor() != null && (has(t.executor().id(), f) || has(t.executor().name(), f)))) continue;
            if (q.view() == TaskQuery.View.REGIONS && t.owner().kind() != WorldObjectRef.Kind.REGION) continue;
            if (q.view() == TaskQuery.View.GROUPS && t.owner().kind() != WorldObjectRef.Kind.GROUP) continue;
            if (q.view() == TaskQuery.View.EXECUTORS && t.executor() == null) continue;
            sel.add(t);
        }
        Comparator<TaskInfo> c = switch (q.sort()) {
            case DURATION -> Comparator.comparingDouble((TaskInfo t) -> -t.duration().orElse(-1));
            case QUEUED -> Comparator.comparingDouble((TaskInfo t) -> -t.queued().orElse(-1));
            case CPU -> Comparator.comparingDouble((TaskInfo t) -> -t.cpu().orElse(-1));
            case ID -> Comparator.comparing((TaskInfo t) -> t.ref().id());
        };
        sel.sort(c.thenComparing(t -> t.ref().id()));
        int from = 0;
        if (q.page().cursor() != null) {
            try { from = Integer.parseInt(q.page().cursor()); } catch (NumberFormatException e) { from = 0; }
        }
        from = Math.max(0, Math.min(from, sel.size()));
        int to = Math.min(sel.size(), from + q.page().limit());
        boolean cut = groups != null && Nbt.bool(Nbt.compound(groups, "page"), "next") || regions != null && Nbt.bool(Nbt.compound(regions, "page"), "next");
        return new Page<>(sel.subList(from, to), to < sel.size() ? Integer.toString(to) : null, cut ? -1 : sel.size());
    }

    private static boolean has(String s, String f) { return s != null && s.toLowerCase(Locale.ROOT).contains(f); }

    private static String state(ExecutorInfo e, int queued) {
        if (e == null) return queued > 0 ? "QUEUED" : "UNKNOWN";
        return switch (e.state()) {
            case "RUNNING" -> "RUNNING";
            case "IDLE" -> queued > 0 ? "QUEUED" : "WAITING";     // waits for the next round / job
            case "WAITING", "BLOCKED" -> "WAITING";
            default -> "UNKNOWN";
        };
    }

    /** CPU of the bound thread per 50 ms tick. */
    private static Measure perTick(ExecutorInfo e) { return e != null && e.cpu().isKnown() ? Measure.of(e.cpu().value() / 20, "ms") : Measure.unknown("ms"); }
}
