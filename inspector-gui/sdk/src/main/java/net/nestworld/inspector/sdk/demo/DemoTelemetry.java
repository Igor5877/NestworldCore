package net.nestworld.inspector.sdk.demo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.world.ExecutorInfo;

/**
 * SDK 0.3.0 demo mirrors of the server telemetry sections (INS-009/010/012/013/026): the same models and field meanings
 * as the Core's sections, values invented from the demo scenario. Every value here is DEMO data (the provider marks
 * results {@code Source.DEMO}); nothing reaches a server.
 */
final class DemoTelemetry {
    private final DemoWorld world;
    private final DemoWorldMap map;

    DemoTelemetry(DemoWorld world, DemoWorldMap map) {
        this.world = world;
        this.map = map;
    }

    static Measure ms(double v) { return Measure.of(v, "ms"); }

    ServerDetails server(DemoScenario s, long now, long startMs) {
        ServerOverview o = world.overview(s, now, startMs);
        DemoWorld.Tick t = world.tick(s, now / 1000);
        ServerDetails.TickWindow w1 = new ServerDetails.TickWindow(20, ms(t.mspt()), ms(t.mspt() * 0.92), ms(t.mspt() * 1.35), ms(t.mspt() * 1.7), ms(t.msptMax()));
        Map<String, String> v = new TreeMap<>(Map.of("core", "47.4.665-demo", "minecraft", "1.20.1", "forge", "47.4.665-demo", "java", "17.0-demo",
                "jvm", "Demo VM", "os", "Demo OS", "inspectorProtocol", "3"));
        Map<String, String> sub = new TreeMap<>(Map.of("regionSystem", "true", "freeRunningRegions", "true", "noLostWork", "true", "quarantine", "true",
                "logicalSleep", "AVAILABLE", "mainDepsApply", Boolean.toString(s == DemoScenario.MAIN_DEPS_CONFLICT), "serialKpi", "on"));
        Map<String, Measure> q = new TreeMap<>(Map.of("frQueueDepth", Measure.of(s == DemoScenario.REGION_OVERLOADED ? 80 : 2, "count"),
                "frTickDebtMax", Measure.of(s == DemoScenario.REGION_OVERLOADED ? 40 : 1, "count"), "frTickDebtCap", Measure.of(40, "count"),
                "mailboxDepth", Measure.of(s == DemoScenario.REGION_OVERLOADED ? 412 : 3, "count")));
        boolean faults = s == DemoScenario.QUARANTINE;
        Map<String, ServerDetails.ErrorCounters> err = Map.of("FAULT", new ServerDetails.ErrorCounters(faults ? 25 : 0, faults ? 25 : 0, faults ? 5 : 0),
                "LOAD", new ServerDetails.ErrorCounters(s == DemoScenario.REGION_OVERLOADED ? 480 : 0, 0, 0), "POLICY", new ServerDetails.ErrorCounters(2, 2, 0));
        MemoryInfo mem = o.memory();
        return new ServerDetails(v, o.uptimeSeconds(), o.tps(), w1, w1, w1, 0, Measure.of(s == DemoScenario.HIGH_CPU ? 85 : 23, "%"), Measure.of(31, "%"),
                16, 142, mem, new ServerDetails.GcInfo(mem.gcCount(), mem.oldGcCount(), mem.gcPauseMsTotal(), ms(s == DemoScenario.MEMORY_GC ? 2400 : 40)),
                o.playerCount(), 100, o.dimensions(), sub, q, err, ServerOverview.tickHealth(o.tps(), o.msptMean()).worst(mem.health()));
    }

    RoundsReport rounds(DemoScenario s, String dim, Integer region, int windowS) {
        List<RoundsReport.Entry> e = new ArrayList<>();
        if (s == DemoScenario.REGION_OVERLOADED) {
            e.add(new RoundsReport.Entry("LOAD", "REGION_OVERLOAD", "BACKPRESSURE_WAIT", false, "overload_signal", "ENTITY_ROUND", DemoWorld.DIMS[0], 7, 480, 21_000));
            e.add(new RoundsReport.Entry("LOAD", "REGION_OVERLOAD", "OVER_BUDGET", false, "overload_signal", "BLOCK_ENTITY", DemoWorld.DIMS[0], 7, 900, 900));
        }
        if (s == DemoScenario.QUARANTINE) {
            e.add(new RoundsReport.Entry("FAULT", "MOD_EXCEPTION", "SKIPPED", true, "emergency_skip", "BLOCK_ENTITY", DemoWorld.DIMS[0], 2, 20, 20));
            e.add(new RoundsReport.Entry("FAULT", "QUARANTINED", "SUSPENDED", true, "quarantine", "BLOCK_ENTITY", DemoWorld.DIMS[0], 2, 1, 5_400));
        }
        e.add(new RoundsReport.Entry("POLICY", "SAVE_RENDEZVOUS", "CLOCK_RESET", true, "save_pause", "ENTITY_ROUND", DemoWorld.DIMS[0], 3, 2, 2));
        e.removeIf(x -> (dim != null && !dim.equals(x.dimension())) || (region != null && region != x.region()));
        Map<String, RoundsReport.Counts> cat = new TreeMap<>();
        for (RoundsReport.Entry x : e) cat.merge(x.category(), new RoundsReport.Counts(x.events(), x.units()),
                (a, b) -> new RoundsReport.Counts(a.events() + b.events(), a.units() + b.units()));
        Map<String, RoundsReport.Counts> win = new TreeMap<>();
        if (s == DemoScenario.REGION_OVERLOADED) win.put("LOAD/REGION_OVERLOAD/BACKPRESSURE_WAIT", new RoundsReport.Counts(60, 2_600));
        return new RoundsReport(e, cat, win, Math.max(1, Math.min(120, windowS)), Map.of("repeated", "unavailable: repeated rounds are measured only by the test probes",
                "sleep", "logical sleep: shadow mode never skips, so nothing is counted here"), false);
    }

    ThreadsSnapshot threads(DemoScenario s, long now) {
        List<ThreadsSnapshot.ThreadSample> l = new ArrayList<>();
        Map<String, double[]> g = new TreeMap<>();
        Map<String, Integer> states = new TreeMap<>();
        int i = 0;
        for (ExecutorInfo e : map.executors(s, now)) {
            String st = switch (e.state()) {
                case "RUNNING" -> "RUNNING";
                case "IDLE" -> "WAITING_FOR_WORK";
                case "BLOCKED" -> "BLOCKED_ON_MONITOR";
                case "WAITING" -> "PARKED";
                default -> "UNKNOWN";
            };
            states.merge(st, 1, Integer::sum);
            Measure cpu = e.cpu().isKnown() ? Measure.of(e.cpu().value() * 2, "ms") : Measure.unknown("ms");
            Measure pct = e.busy().isKnown() ? Measure.of(e.busy().value() * 100, "%") : Measure.unknown("%");
            List<ThreadsSnapshot.Interval> iv = new ArrayList<>();
            for (int k = 0; k < 5; k++) iv.add(new ThreadsSnapshot.Interval(now - (5 - k) * 2000L, now - (4 - k) * 2000L, cpu.orElse(0), st));
            String group = e.kind().equals("POOL_WORKER") ? "KEYED" : e.kind();
            l.add(new ThreadsSnapshot.ThreadSample(Integer.toString(100 + i++), e.ref().name(), group, st, st.equals("RUNNING") ? "RUNNABLE" : "WAITING",
                    st.equals("BLOCKED_ON_MONITOR") ? "monitor" : "", "", cpu, pct, group.equals("REGION") ? i : Integer.MIN_VALUE, e.queueDepth(), 0, iv));
            double[] a = g.computeIfAbsent(group, k -> new double[3]);
            a[0]++;
            a[1] += cpu.orElse(0);
            if (pct.orElse(0) > 5) a[2]++;
        }
        Map<String, ThreadsSnapshot.GroupStats> groups = new TreeMap<>();
        g.forEach((k, a) -> groups.put(k, new ThreadsSnapshot.GroupStats((int) a[0], ms(a[1]), (int) a[2])));
        Map<String, ThreadsSnapshot.WaitInfo> waits = new TreeMap<>();
        boolean reg = s == DemoScenario.REGION_OVERLOADED;
        waits.put("barrier.block_entity", new ThreadsSnapshot.WaitInfo(ms(12_000), Measure.of(reg ? 380 : 60, "ms/s"), 72_000, 0,
                "MAIN waited for the slowest region of each block-entity round"));
        waits.put("freeRunningBackpressure", new ThreadsSnapshot.WaitInfo(ms(reg ? 21_000 : 0), Measure.of(reg ? 260 : 0, "ms/s"), 0, 0,
                "MAIN waited for a full free-running region queue (no work dropped)"));
        waits.put("keyedPhaseEnd", new ThreadsSnapshot.WaitInfo(ms(0), Measure.of(0, "ms/s"), 0, 0, "MAIN waited at the end of a keyed (MAIN-DEPS) phase"));
        return new ThreadsSnapshot(l, groups, states, waits, Map.of("saveRendezvous", "counted as events; wait time not measured separately"),
                List.of(new ThreadsSnapshot.DomainInfo("grid-1", "NestWorld-Domain-grid-1", true, 1, 12_000, 400, 0, 0, ms(3_100))),
                Map.of("poolSize", 4L, "ticked", 120_000L), ms(2000), "unknown: JVM contention monitoring is off (demo)");
    }

    MainDepsSummary mainDeps(DemoScenario s) {
        boolean c = s == DemoScenario.MAIN_DEPS_CONFLICT;
        List<DependencyGraph.Node> largest = List.of(node("demo/net-alpha", c ? 1870 : 120, c ? 0.81 : 0.22), node("demo/net-beta", 64, c ? 0.07 : 0.18));
        return new MainDepsSummary(true, true, true, "plan-demo (demo policy)", List.of("demo"), c ? 41 : 12, c ? 40 : 12, c ? 38 : 12,
                Map.of("1", 3, "2-2", 2, "3-4", 4, "33-64", 1, c ? "1025-2048" : "65-128", 1), largest, ms(c ? 51_000 : 9_000),
                Map.of("stockReturns", c ? 312L : 0L, "submitRefusals", 0L, "demotedGroups", c ? 1L : 0L, "releasedGroups", 0L, "verifyFailures", 0L),
                c ? Map.of("topology changed", 1) : Map.of(), Map.of("verifyCalls", Measure.of(90, "count"), "mainAwaitMs", ms(c ? 4_200 : 300)),
                Map.of("concurrentWriters", 0L, "foreignAccess", 0L), Map.of("main:pin", 4_000L, "region:interior", 120_000L), "available");
    }

    static DependencyGraph.Node node(String id, int positions, double share) {
        return new DependencyGraph.Node(id, "demo", DemoWorld.DIMS[0], "ACTIVE", "", positions, Math.max(1, positions / 10), new int[] {100, 60, -400, 180, 72, -300},
                Map.of("demo_mod:pipe", positions - 2, "demo_mod:chest", 2), 9_000, ms(4_000 * share), 0, 0, Measure.of(share, "ratio"));
    }

    DependencyGraph graph(DemoScenario s, int page, int size) {
        List<DependencyGraph.Node> all = new ArrayList<>(mainDeps(s).largest());
        for (int i = 0; i < 10; i++) all.add(node("demo/small-" + i, 4 + i, 0.01));
        int sz = Math.max(1, Math.min(256, size)), from = Math.max(0, page) * sz;
        List<DependencyGraph.Node> nodes = all.subList(Math.min(from, all.size()), Math.min(all.size(), from + sz));
        return new DependencyGraph(nodes, List.of(new DependencyGraph.Edge("demo/net-alpha", "demo/net-beta", "shared_resource", true, "demo:shared-chest",
                "demo/net-alpha", 0)), List.of(new DependencyGraph.Edge("type:demo_mod:pipe", "type:demo_mod:chest", "contact", false, "", "", 1200)),
                Math.max(0, page), sz, all.size(), from + sz < all.size(), false);
    }

    SleepReport sleep(DemoScenario s) {
        if (s == DemoScenario.EMPTY) return new SleepReport(Availability.UNAVAILABLE, "the logical-sleep layer is not part of this Core build (demo)", "SHADOW", "", List.of());
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("evidence", "demo-audit-1");
        return new SleepReport(Availability.AVAILABLE, "", "SHADOW: every tick still runs; the layer only records what WOULD be skipped",
                "unavailable: the shadow layer does not publish per-machine sleep state",
                List.of(new SleepReport.TypeInfo("demo_mod:idle_machine", true, null, "demo-audit-1 (jar sha256 demo)", List.of("core:setChanged", "core:neighbor"),
                        Map.of("core:neighbor", 340L, "core:setChanged", 12L), 240_000, 228_000, 0, ms(1_900), raw),
                        new SleepReport.TypeInfo("demo_mod:old_version", false, "jar sha256 mismatch: contract audited for another version (fail-closed)", "",
                                List.of(), Map.of(), 0, 0, 0, Measure.unknown("ms"), Map.of())));
    }

    QuarantineReport quarantine(DemoScenario s, AccessProfile me) {
        List<QuarantineReport.Entry> e = new ArrayList<>();
        int hidden = 0;
        if (s == DemoScenario.QUARANTINE) {
            if (me.has(Permission.VIEW_ALL_MACHINES)) {
                e.add(new QuarantineReport.Entry(1, "QUARANTINED", DemoWorld.DIMS[0], new int[] {40, 64, -120}, "demo_mod:broken_machine", 20, 5_400,
                        1_766_399_000_000L, 1_766_399_000_000L, 2, "threw 20 times within 60 s (threshold 20)", "",
                        me.has(Permission.VIEW_ADMIN_LOGS) ? "IllegalStateException: demo failure" : ""));
            } else {
                hidden = 1;
            }
        }
        return new QuarantineReport(true, 20, 60_000, "BLOCK_ENTITY_TICKER: only the machine's own tick is not called; block, inventory and capabilities stay reachable",
                List.of("core.quarantine.validate", "core.quarantine.resume"), s == DemoScenario.QUARANTINE ? 1 : 0, hidden, e,
                s == DemoScenario.QUARANTINE ? List.of("12-22 20:00:00 quarantine #1 QUARANTINED (demo)") : List.of());
    }

    MetricHistory telemetry(DemoScenario s, int tier, List<String> series, int max, long now) {
        if (tier == 0) {
            int n = Math.max(1, Math.min(1200, max));
            double[] v = new double[n];
            for (int i = 0; i < n; i++) v[i] = world.tick(s, now / 1000 - (n - 1 - i) / 20).mspt();
            return new MetricHistory(0, 0, now / 1000, Map.of("mspt", v));
        }
        int base = tier == 1 ? 0 : tier == 2 ? 1 : 2;
        MetricHistory h = world.history(s, base, now);
        int step = tier == 1 ? 1 : tier == 2 ? 10 : 60, cap = tier == 1 ? 300 : tier == 2 ? 360 : 1440;
        int n = Math.max(1, Math.min(Math.min(cap, max), h.get("mspt").length));
        Map<String, double[]> out = new LinkedHashMap<>();
        for (String name : h.names()) {
            if (!series.isEmpty() && !series.contains(name)) continue;
            double[] a = h.get(name);
            double[] cut = java.util.Arrays.copyOfRange(a, a.length - n, a.length);
            out.put(name, cut);
            if (tier >= 2) {
                double[] mx = cut.clone();
                for (int i = 0; i < mx.length; i++) mx[i] = Double.isNaN(mx[i]) ? Double.NaN : mx[i] * 1.2;
                out.put(name + ".max", mx);
            }
        }
        return new MetricHistory(tier, step, now / 1000, out);
    }

    IntervalComparison compare(DemoScenario s, String series, long a0, long a1, long b0, long b1) {
        double a = world.tick(DemoScenario.NORMAL, a0).mspt(), b = world.tick(s, b1).mspt();
        String unit = "mspt".equals(series) ? "ms" : "";
        return new IntervalComparison(series, unit, new IntervalComparison.Interval(a0, a1, 2, (int) Math.max(1, (a1 - a0) / 10), Measure.of(a, unit),
                Measure.of(a * 0.8, unit), Measure.of(a * 1.3, unit), Measure.of(a * 1.6, unit)),
                new IntervalComparison.Interval(b0, b1, 2, (int) Math.max(1, (b1 - b0) / 10), Measure.of(b, unit), Measure.of(b * 0.8, unit),
                        Measure.of(b * 1.3, unit), Measure.of(b * 1.6, unit)), Measure.of(b - a, unit), Measure.of(a == 0 ? Double.NaN : b / a, "ratio"));
    }

    List<TelemetryEvent> events(DemoScenario s, long since, String kind, int max, long now) {
        List<TelemetryEvent> l = new ArrayList<>();
        for (int i = 9; i >= 0; i--) {
            long t = now - i * 30_000L;
            if (t < since) continue;
            if (s == DemoScenario.MEMORY_GC) l.add(new TelemetryEvent(t, "GC_OLD", "jvm", ms(180), "1 collection(s), 1 old-generation"));
            else l.add(new TelemetryEvent(t, "GC", "jvm", ms(12), "1 collection(s)"));
            if (s == DemoScenario.LOW_TPS && i % 3 == 0) l.add(new TelemetryEvent(t, "LOAD_PEAK", "server", ms(140), "longest tick of the second 140 ms"));
            if (s == DemoScenario.CHUNK_GENERATION && i % 2 == 0) l.add(new TelemetryEvent(t, "GENERATION", "worldgen", Measure.of(4, "count"), "bulk chunk generation capped"));
        }
        if (kind != null) l.removeIf(e -> !e.kind().equals(kind));
        return l.size() > max ? new ArrayList<>(l.subList(l.size() - max, l.size())) : l;
    }

    StateExplanation explain(DemoScenario s, long now, int windowS) {
        List<Issue> issues = world.issues(s, now, false);
        List<StateExplanation.Verdict> v = new ArrayList<>();
        for (Issue i : issues) v.add(new StateExplanation.Verdict(i.id(), i.id(), i.component(), "MATCH", i.level(), i.confidence(), i.evidence()));
        v.add(new StateExplanation.Verdict("diag.rounds.repeated", "Repeated rounds", "rounds", "NO_DATA", Health.UNKNOWN, Issue.Confidence.NO_DATA,
                List.of("repeated rounds are measured only by the test probes")));
        if (issues.isEmpty()) v.add(new StateExplanation.Verdict("diag.main.overload", "MAIN thread over its tick budget", "server", "NORMAL", Health.NORMAL,
                Issue.Confidence.CONFIRMED, List.of("mean MSPT within the 50 ms budget")));
        Health worst = Health.NORMAL;
        for (Issue i : issues) worst = worst.worst(i.level());
        String text = issues.isEmpty() ? "No rule matched in the window (demo)." : issues.size() + " finding(s), worst " + worst + " (demo)";
        return new StateExplanation(worst, text, issues.size(), 13, 1, Math.max(10, Math.min(300, windowS)), issues, v);
    }

    IncidentList incidents(DemoScenario s, long now) {
        List<IncidentList.Summary> l = new ArrayList<>();
        if (s == DemoScenario.LOW_TPS || s == DemoScenario.MAIN_OVERLOADED || s == DemoScenario.REGION_OVERLOADED) {
            l.add(new IncidentList.Summary("inc-20261222-200000-budget-1", "BUDGET", now - 120_000, now - 75_000, false, true, "", 3, 0, 48_000,
                    "MSPT above 50 ms for 5 s (now 82 ms)", false));
        }
        l.add(new IncidentList.Summary("inc-20261222-190000-hang-1", "HANG", now - 3_600_000, -1, false, false,
                "the server stopped (normal stop, crash, kill or power loss) before the incident closed", 0, 0, 21_000, "MAIN has not ticked for 3200 ms", false));
        return new IncidentList(l, Map.of("auto", (byte) 1, "beforeS", 30, "afterS", 15, "quotaBytes", 32L << 20, "jfr", "OFF"));
    }

    /** null = no such incident. */
    IncidentPart incident(DemoScenario s, String id, String part, AccessProfile me, long now) {
        boolean known = incidents(s, now).incidents().stream().anyMatch(x -> x.id().equals(id));
        if (!known) return null;
        Map<String, Object> d = new LinkedHashMap<>();
        switch (part) {
            case "summary" -> { d.put("kind", id.contains("hang") ? "HANG" : "BUDGET"); d.put("complete", !id.contains("hang")); d.put("parts", List.of("triggers", "before", "after", "rounds", "machines", "raw")); }
            case "before", "after" -> {
                d.put("history", Map.of("stepS", 1, "series", Map.of("mspt", List.of(20.0, 45.0, 82.0, 85.0))));
                d.put("events", List.of(Map.of("kind", "LOAD_PEAK", "text", "longest tick 140 ms (demo)")));
            }
            case "raw" -> {
                if (!me.has(Permission.VIEW_ADMIN_LOGS)) return new IncidentPart(id, "DENIED", Map.of());
                d.put("settings", Map.of("autoPin", "true"));
                if (me.has(Permission.VIEW_EXECUTORS)) d.put("mainStacks", List.of(List.of("t=0 stalledMs=3200 state=WAITING", "demo.Frame.run(Demo.java:1)")));
            }
            default -> d.put("note", "demo part " + part);
        }
        return new IncidentPart(id, part, d);
    }

    BlockContext block(BlockInspection b, AccessProfile me) {
        if (b == null) return null;
        int[] pos = {b.x(), b.y(), b.z()};
        if (!b.hit()) {
            return new BlockContext(b.dimension(), true, pos, false, b.missReason() == null ? "" : b.missReason(), "", "", "cause_unknown", "", Map.of(),
                    Measure.unknown("ms/s"), RegionSummary.NONE, "", "", "", "server ray trace (demo)");
        }
        boolean admin = me.has(Permission.VIEW_SERVER);
        return new BlockContext(b.dimension(), true, pos, true, "", b.block(), b.blockEntity() == null ? "" : b.blockEntity(), "cause_unknown",
                "no contract", Map.of(), Measure.of(0.4, "ms/s"), admin ? b.regionId() : RegionSummary.NONE, admin ? "BARRIER" : "",
                me.has(Permission.VIEW_EXECUTORS) ? b.thread() : "", "", "server ray trace (demo)");
    }
}
