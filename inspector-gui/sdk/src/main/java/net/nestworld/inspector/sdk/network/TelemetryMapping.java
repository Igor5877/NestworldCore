package net.nestworld.inspector.sdk.network;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.world.ExecutorInfo;
import net.nestworld.inspector.sdk.world.ExecutorRef;

/**
 * SDK 0.3.0: protocol v3 telemetry section payloads (Core {@code net.nestworld.inspect.telemetry}) → typed models.
 * Lenient: a missing field is unknown (NaN / "" / empty), never invented. Pure.
 */
final class TelemetryMapping {
    private TelemetryMapping() {}

    static Measure m(Map<String, Object> t, String k, String unit) { return NetworkMapping.m(t, k, unit); }

    static ServerDetails.TickWindow window(Map<String, Object> w) {
        int n = Nbt.i(w, "n", 0);
        if (n == 0) return ServerDetails.TickWindow.unknown();
        return new ServerDetails.TickWindow(n, m(w, "mean", "ms"), m(w, "p50", "ms"), m(w, "p95", "ms"), m(w, "p99", "ms"), m(w, "max", "ms"));
    }

    static Map<String, String> strMap(Map<String, Object> m) {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, Object> e : m.entrySet()) {
            Object v = e.getValue();
            if (v instanceof String s) out.put(e.getKey(), s);
            else if (v instanceof Byte b) out.put(e.getKey(), Boolean.toString(b != 0));
            else if (v instanceof Number n) out.put(e.getKey(), n.toString());
        }
        return out;
    }

    static Map<String, Long> longMap(Map<String, Object> m) {
        Map<String, Long> out = new TreeMap<>();
        for (Map.Entry<String, Object> e : m.entrySet()) if (e.getValue() instanceof Number n) out.put(e.getKey(), n.longValue());
        return out;
    }

    static ServerDetails server(Map<String, Object> d) {
        Map<String, Object> tick = Nbt.compound(d, "tick");
        Map<String, Object> cpu = Nbt.compound(d, "cpu");
        Map<String, Object> gc = Nbt.compound(d, "gc");
        Map<String, Object> pl = Nbt.compound(d, "players");
        Map<String, Measure> queues = new TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "queues").entrySet()) if (e.getValue() instanceof Number n) queues.put(e.getKey(), Measure.of(n.doubleValue(), "count"));
        Map<String, ServerDetails.ErrorCounters> errors = new TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "errors").entrySet()) {
            if (!(e.getValue() instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> x = (Map<String, Object>) e.getValue();
            errors.put(e.getKey(), new ServerDetails.ErrorCounters(Nbt.l(x, "events", 0), Nbt.l(x, "units", 0), Nbt.l(x, "lossUnits", 0)));
        }
        Map<String, Object> ov = new LinkedHashMap<>();
        ov.put("dims", d.get("dims"));
        ServerOverview o = NetworkMapping.overview(ov, false);
        MemoryInfo mem = NetworkMapping.memory(Nbt.compound(d, "memory"));
        Measure tps = m(tick, "tps", "tps");
        ServerDetails.TickWindow w10 = window(Nbt.compound(tick, "w10s"));
        Health h = ServerOverview.tickHealth(tps, w10.mean()).worst(mem.health());
        return new ServerDetails(strMap(Nbt.compound(d, "versions")), Nbt.l(d, "uptimeS", -1), tps, window(Nbt.compound(tick, "w1s")), w10,
                window(Nbt.compound(tick, "w60s")), Nbt.l(tick, "ticksNotRead", 0), m(cpu, "processPct", "%"), m(cpu, "systemPct", "%"),
                Nbt.i(cpu, "availableProcessors", -1), Nbt.i(cpu, "liveThreads", -1), mem,
                new ServerDetails.GcInfo(Nbt.l(gc, "count", -1), Nbt.l(gc, "oldCount", -1), Nbt.l(gc, "pauseMsTotal", -1), m(gc, "pauseMsLast60s", "ms")),
                Nbt.i(pl, "count", -1), Nbt.i(pl, "max", -1), o.dimensions(), strMap(Nbt.compound(d, "subsystems")), queues, errors, h);
    }

    static RoundsReport rounds(Map<String, Object> d) {
        List<RoundsReport.Entry> entries = new ArrayList<>();
        for (Map<String, Object> x : Nbt.compounds(d, "keys")) {
            entries.add(new RoundsReport.Entry(Nbt.str(x, "class"), Nbt.str(x, "reason"), Nbt.str(x, "outcome"), Nbt.bool(x, "loss"),
                    Nbt.str(x, "category"), Nbt.str(x, "kind"), Nbt.str(x, "dim"), Nbt.i(x, "region", -1), Nbt.l(x, "events", 0), Nbt.l(x, "units", 0)));
        }
        return new RoundsReport(entries, counts(Nbt.compound(d, "categories")), counts(Nbt.compound(d, "window")), Nbt.i(d, "windowS", 0),
                strMap(Nbt.compound(d, "legend")), Nbt.bool(d, "truncated"));
    }

    @SuppressWarnings("unchecked")
    static Map<String, RoundsReport.Counts> counts(Map<String, Object> m) {
        Map<String, RoundsReport.Counts> out = new TreeMap<>();
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            out.put(e.getKey(), new RoundsReport.Counts(Nbt.l(x, "events", 0), Nbt.l(x, "units", 0)));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static ThreadsSnapshot threads(Map<String, Object> d) {
        List<ThreadsSnapshot.ThreadSample> list = new ArrayList<>();
        for (Map.Entry<String, Object> e : new TreeMap<>(d).entrySet()) {
            if (!e.getKey().startsWith("t:") || !(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            List<ThreadsSnapshot.Interval> iv = new ArrayList<>();
            Object raw = x.get("iv");
            if (raw instanceof long[] a) {
                for (int i = 0; i + 3 < a.length; i += 4) {
                    int st = (int) a[i + 3];
                    iv.add(new ThreadsSnapshot.Interval(a[i], a[i + 1], a[i + 2] / 1000.0, st >= 0 && st < STATES.length ? STATES[st] : "UNKNOWN"));
                }
            }
            list.add(new ThreadsSnapshot.ThreadSample(e.getKey().substring(2), Nbt.str(x, "name"), Nbt.str(x, "group"), Nbt.str(x, "state"),
                    Nbt.str(x, "jvmState"), Nbt.str(x, "lock"), Nbt.str(x, "lockOwner"), m(x, "cpuMs", "ms"), m(x, "cpuPct", "%"),
                    Nbt.i(x, "regionId", Integer.MIN_VALUE), Nbt.i(x, "fifoDepth", -1), Nbt.i(x, "tickDebt", -1), iv));
        }
        Map<String, ThreadsSnapshot.GroupStats> groups = new TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "groups").entrySet()) {
            if (!(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            groups.put(e.getKey(), new ThreadsSnapshot.GroupStats(Nbt.i(x, "threads", 0), m(x, "cpuMs", "ms"), Nbt.i(x, "busy", -1)));
        }
        Map<String, Integer> states = new TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "states").entrySet()) if (e.getValue() instanceof Number n) states.put(e.getKey(), n.intValue());
        Map<String, ThreadsSnapshot.WaitInfo> waits = new TreeMap<>();
        Map<String, String> notMeasured = new TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "mainWaits").entrySet()) {
            if (!(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            if (e.getKey().equals("notMeasured")) { notMeasured.putAll(strMap(x)); continue; }
            if (e.getKey().equals("kpi")) {
                for (String k : List.of("tickMs", "serialMs", "waitMs", "parallelMs")) {
                    if (Nbt.has(x, k)) waits.put("kpi." + k, new ThreadsSnapshot.WaitInfo(m(x, k, "ms"), Measure.unknown("ms/s"), 0, 0, "serial KPI, 10 s window"));
                }
                continue;
            }
            waits.put(e.getKey(), new ThreadsSnapshot.WaitInfo(m(x, "waitMsTotal", "ms"), m(x, "waitMsPerSec", "ms/s"), Nbt.l(x, "rounds", 0),
                    Nbt.l(x, "timeouts", 0), Nbt.str(x, "meaning")));
        }
        List<ThreadsSnapshot.DomainInfo> doms = new ArrayList<>();
        for (Map<String, Object> x : Nbt.compounds(d, "domains")) {
            doms.add(new ThreadsSnapshot.DomainInfo(Nbt.str(x, "name"), Nbt.str(x, "thread"), Nbt.bool(x, "alive"), Nbt.i(x, "pending", 0),
                    Nbt.l(x, "jobs", 0), Nbt.l(x, "ownedJobs", 0), Nbt.l(x, "failures", 0), Nbt.l(x, "refused", 0), m(x, "jobMsTotal", "ms")));
        }
        return new ThreadsSnapshot(list, groups, states, waits, notMeasured, doms, longMap(Nbt.compound(d, "keyed")), m(d, "windowMs", "ms"),
                Nbt.str(d, "contention"));
    }

    static final String[] STATES = {"RUNNING", "WAITING_FOR_WORK", "WAITING_ON_LATCH", "PARKED", "BLOCKED_ON_MONITOR", "SLEEPING", "IO_OR_NATIVE", "UNKNOWN"};

    /** INS-034 executors from the threads section (busy = CPU share of the window; idleReason from the thread state). */
    static List<ExecutorInfo> executors(ThreadsSnapshot t) {
        List<ExecutorInfo> out = new ArrayList<>();
        int interval = t.windowMs().isKnown() ? (int) Math.round(t.windowMs().value() / 1000.0) : 0;
        for (ThreadsSnapshot.ThreadSample s : t.threads()) {
            String kind = switch (s.group()) {
                case "MAIN", "REGION", "WORLDGEN", "IO", "NETWORK", "DOMAIN" -> s.group();
                case "KEYED", "PREFETCH" -> "POOL_WORKER";
                default -> "OTHER";
            };
            String state = switch (s.state()) {
                case "RUNNING", "IO_OR_NATIVE" -> "RUNNING";
                case "WAITING_FOR_WORK" -> "IDLE";
                case "BLOCKED_ON_MONITOR" -> "BLOCKED";
                case "WAITING_ON_LATCH", "PARKED", "SLEEPING" -> "WAITING";
                default -> "UNKNOWN";
            };
            Measure busy = s.cpuPercent().isKnown() ? Measure.of(Math.min(1, s.cpuPercent().value() / 100.0), "ratio") : Measure.unknown("ratio");
            Measure cpu = s.cpuPercent().isKnown() ? Measure.of(s.cpuPercent().value() * 10, "ms/s") : Measure.unknown("ms/s");
            out.add(new ExecutorInfo(new ExecutorRef(s.id(), s.name(), s.group()), kind, state, state.equals("RUNNING") ? "" : s.state(), busy, cpu,
                    s.fifoDepth(), null, interval));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static DependencyGraph.Node node(Map<String, Object> x) {
        Map<String, Integer> types = new TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(x, "types").entrySet()) if (e.getValue() instanceof Number n) types.put(e.getKey(), n.intValue());
        return new DependencyGraph.Node(Nbt.str(x, "id"), Nbt.str(x, "provider"), Nbt.str(x, "dim"), Nbt.str(x, "state"), Nbt.str(x, "reason"),
                Nbt.i(x, "positions", 0), Nbt.i(x, "workers", 0), Nbt.ints(x, "bounds"), types, Nbt.l(x, "jobs", 0), m(x, "ms", "ms"),
                Nbt.l(x, "tickFailures", 0), Nbt.l(x, "stockPhases", 0), m(x, "shareOfGroupTime", "ratio"));
    }

    static MainDepsSummary mainDeps(Map<String, Object> d) {
        Map<String, Object> st = Nbt.compound(d, "state"), sum = Nbt.compound(d, "summary"), ret = Nbt.compound(d, "returnsToMain");
        Map<String, Integer> dist = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "sizeDistribution").entrySet()) if (e.getValue() instanceof Number n) dist.put(e.getKey(), n.intValue());
        List<DependencyGraph.Node> largest = new ArrayList<>();
        for (Map<String, Object> x : Nbt.compounds(d, "largest")) largest.add(node(x));
        Map<String, Long> returns = new TreeMap<>();
        for (Map.Entry<String, Object> e : ret.entrySet()) if (e.getValue() instanceof Number n) returns.put(e.getKey(), n.longValue());
        Map<String, Integer> reasons = new TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(ret, "byGroupReason").entrySet()) if (e.getValue() instanceof Number n) reasons.put(e.getKey(), n.intValue());
        Map<String, Measure> cost = new TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "cost").entrySet())
            if (e.getValue() instanceof Number n) cost.put(e.getKey(), Measure.of(n.doubleValue(), e.getKey().endsWith("Ms") ? "ms" : "count"));
        Object survey = d.get("survey");
        Map<String, Long> routes = survey instanceof Map ? longMap(Nbt.compound(Nbt.compound(d, "survey"), "routes")) : Map.of();
        return new MainDepsSummary(Nbt.bool(st, "hooks"), Nbt.bool(st, "apply"), Nbt.bool(st, "groupsActive"), Nbt.str(st, "policy"),
                Nbt.strings(st, "providers"), Nbt.i(sum, "groups", 0), Nbt.i(sum, "active", 0), Nbt.i(sum, "independent", 0), dist, largest,
                m(Nbt.compound(d, "shareDenominator"), "ms", "ms"), returns, reasons, cost, longMap(Nbt.compound(d, "activeConflicts")), routes,
                survey instanceof String s ? s : "available");
    }

    static DependencyGraph graph(Map<String, Object> d) {
        List<DependencyGraph.Node> nodes = new ArrayList<>();
        for (Map<String, Object> x : Nbt.compounds(d, "nodes")) nodes.add(node(x));
        Map<String, Object> pg = Nbt.compound(d, "page");
        return new DependencyGraph(nodes, edges(Nbt.compounds(d, "edges")), edges(Nbt.compounds(d, "potential")), Nbt.i(pg, "page", 0),
                Nbt.i(pg, "size", 0), Nbt.i(pg, "total", 0), Nbt.bool(pg, "next"), Nbt.bool(pg, "edgesTruncated"));
    }

    static List<DependencyGraph.Edge> edges(List<Map<String, Object>> l) {
        List<DependencyGraph.Edge> out = new ArrayList<>();
        for (Map<String, Object> x : l) {
            out.add(new DependencyGraph.Edge(Nbt.str(x, "from"), Nbt.str(x, "to"), Nbt.str(x, "type"), Nbt.bool(x, "active"), Nbt.str(x, "resource"),
                    Nbt.str(x, "owner"), Nbt.l(x, "observations", 0)));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static SleepReport sleep(Map<String, Object> d) {
        Availability a;
        try {
            a = Availability.valueOf(Nbt.str(d, "availability"));
        } catch (IllegalArgumentException e) {
            a = Availability.UNAVAILABLE;
        }
        List<SleepReport.TypeInfo> types = new ArrayList<>();
        for (Map.Entry<String, Object> e : new TreeMap<>(d).entrySet()) {
            if (!e.getKey().startsWith("type:") || !(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            Map<String, Object> der = Nbt.compound(x, "derived");
            Map<String, Object> raw = new LinkedHashMap<>();
            for (Map.Entry<String, Object> r : x.entrySet()) if (r.getValue() != null && !r.getKey().equals("derived")) raw.put(r.getKey(), plain(r.getValue()));
            types.add(new SleepReport.TypeInfo(e.getKey().substring(5), !Nbt.has(x, "enabled") || Nbt.bool(x, "enabled"),
                    Nbt.has(x, "reasonSleepImpossible") ? Nbt.str(x, "reasonSleepImpossible") : null, Nbt.str(x, "adapter"), Nbt.strings(x, "wakeSources"),
                    longMap(Nbt.compound(x, "wakes")), Nbt.l(der, "ticks", 0), Nbt.l(der, "skippedEmptyCallsIfReal", 0), Nbt.l(der, "mismatches", 0),
                    m(der, "measuredSavingUpperBoundMs", "ms"), raw));
        }
        return new SleepReport(a, Nbt.str(d, "reason"), Nbt.str(d, "mode"), Nbt.str(d, "nextTick"), types);
    }

    /** NBT value → plain Java (lists of strings/compounds, arrays kept). */
    static Object plain(Object v) {
        if (v instanceof Nbt.NbtList l) {
            List<Object> out = new ArrayList<>();
            for (Object o : l.items()) out.add(plain(o));
            return out;
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) if (e.getValue() != null) out.put(String.valueOf(e.getKey()), plain(e.getValue()));
            return out;
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    static QuarantineReport quarantine(Map<String, Object> d) {
        List<QuarantineReport.Entry> entries = new ArrayList<>();
        for (Map.Entry<String, Object> e : new TreeMap<>(d).entrySet()) {
            if (!e.getKey().startsWith("q:") || !(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            entries.add(new QuarantineReport.Entry(Nbt.i(x, "id", 0), Nbt.str(x, "state"), Nbt.str(x, "dim"), Nbt.ints(x, "pos"), Nbt.str(x, "type"),
                    Nbt.i(x, "failures", 0), Nbt.l(x, "skippedTicks", 0), Nbt.l(x, "since", 0), Nbt.l(x, "stateChanged", 0), Nbt.i(x, "region", -1),
                    Nbt.str(x, "reason"), Nbt.str(x, "note"), Nbt.str(x, "lastError")));
        }
        return new QuarantineReport(Nbt.bool(d, "enabled"), Nbt.i(d, "threshold", 0), Nbt.l(d, "windowMs", 0), Nbt.str(d, "isolationLevel"),
                Nbt.strings(d, "actions"), Nbt.i(d, "active", 0), Nbt.i(d, "hiddenEntries", 0), entries, Nbt.strings(d, "history"));
    }

    /** core.telemetry get → MetricHistory (tier 0..3; tiers 2/3 add "<name>.max"). Centi-units decoded, MIN_VALUE → NaN. */
    static MetricHistory history(Map<String, Object> d) {
        int tier = Nbt.i(d, "tier", 1);
        Map<String, double[]> series = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "s").entrySet()) if (e.getValue() instanceof int[] a) series.put(e.getKey(), decenti(a));
        for (Map.Entry<String, Object> e : Nbt.compound(d, "max").entrySet()) if (e.getValue() instanceof int[] a) series.put(e.getKey() + ".max", decenti(a));
        long end;
        if (tier == 0) {
            long[] ends = d.get("endMs") instanceof long[] a ? a : new long[0];
            end = ends.length == 0 ? 0 : ends[ends.length - 1] / 1000;
        } else {
            end = Nbt.l(d, "end", 0);
        }
        return new MetricHistory(tier, Nbt.i(d, "step", tier == 0 ? 0 : 1), end, series);
    }

    static double[] decenti(int[] a) {
        double[] out = new double[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i] == Integer.MIN_VALUE ? Double.NaN : a[i] / 100.0;
        return out;
    }

    static IntervalComparison compare(Map<String, Object> d) {
        String unit = Nbt.str(d, "unit");
        return new IntervalComparison(Nbt.str(d, "series"), unit, interval(Nbt.compound(d, "a"), unit), interval(Nbt.compound(d, "b"), unit),
                m(d, "deltaMean", unit), m(d, "ratioMean", "ratio"));
    }

    static IntervalComparison.Interval interval(Map<String, Object> x, String unit) {
        return new IntervalComparison.Interval(Nbt.l(x, "from", 0), Nbt.l(x, "to", 0), Nbt.i(x, "tier", 0), Nbt.i(x, "n", 0), m(x, "mean", unit),
                m(x, "min", unit), m(x, "p95", unit), m(x, "max", unit));
    }

    static List<TelemetryEvent> events(Map<String, Object> d) {
        List<TelemetryEvent> out = new ArrayList<>();
        for (Map<String, Object> x : Nbt.compounds(d, "events")) {
            out.add(new TelemetryEvent(Nbt.l(x, "t", 0), Nbt.str(x, "kind"), Nbt.str(x, "component"), m(x, "value", Nbt.str(x, "unit")), Nbt.str(x, "text")));
        }
        return out;
    }

    static Health health(String level) {
        return switch (level) {
            case "WARNING" -> Health.WARNING;
            case "CRITICAL" -> Health.CRITICAL;
            case "NORMAL" -> Health.NORMAL;
            default -> Health.UNKNOWN;
        };
    }

    static Issue.Confidence confidence(String c) {
        try {
            return Issue.Confidence.valueOf(c);
        } catch (IllegalArgumentException e) {
            return Issue.Confidence.NO_DATA;
        }
    }

    @SuppressWarnings("unchecked")
    static Issue issue(Map<String, Object> x) {
        Map<String, Measure> ms = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(x, "measurements").entrySet()) {
            if (!(e.getValue() instanceof Map)) continue;
            Map<String, Object> v = (Map<String, Object>) e.getValue();
            ms.put(e.getKey(), m(v, "v", Nbt.str(v, "u")));
        }
        return new Issue(Nbt.str(x, "id"), Nbt.l(x, "since", 0), Nbt.str(x, "component"), health(Nbt.str(x, "level")), ms, Nbt.str(x, "expected"),
                Nbt.strings(x, "evidence"), confidence(Nbt.str(x, "confidence")), Nbt.strings(x, "causes"), Nbt.strings(x, "advice"),
                Nbt.strings(x, "articles"), Nbt.strings(x, "actions"));
    }

    @SuppressWarnings("unchecked")
    static List<Issue> findings(Map<String, Object> d) {
        List<Issue> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : new TreeMap<>(d).entrySet()) {
            if (!e.getKey().startsWith("f:") || !(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            if ("MATCH".equals(Nbt.str(x, "verdict"))) out.add(issue(x));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static StateExplanation explain(Map<String, Object> d) {
        Map<String, Object> s = Nbt.compound(d, "summary");
        List<StateExplanation.Verdict> verdicts = new ArrayList<>();
        for (Map.Entry<String, Object> e : new TreeMap<>(d).entrySet()) {
            if (!e.getKey().startsWith("f:") || !(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            verdicts.add(new StateExplanation.Verdict(Nbt.str(x, "rule"), Nbt.str(x, "title"), Nbt.str(x, "component"), Nbt.str(x, "verdict"),
                    health(Nbt.str(x, "level")), confidence(Nbt.str(x, "confidence")), Nbt.strings(x, "evidence")));
        }
        verdicts.sort((a, b) -> Boolean.compare("MATCH".equals(b.verdict()), "MATCH".equals(a.verdict())));
        return new StateExplanation(health(Nbt.str(s, "level")), Nbt.str(s, "text"), Nbt.i(s, "active", 0), Nbt.i(s, "rules", 0), Nbt.i(s, "noData", 0),
                Nbt.i(s, "windowS", 0), findings(d), verdicts);
    }

    @SuppressWarnings("unchecked")
    static IncidentList incidents(Map<String, Object> d) {
        List<IncidentList.Summary> l = new ArrayList<>();
        for (Map.Entry<String, Object> e : d.entrySet()) {
            if (!e.getKey().startsWith("i:") || !(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            l.add(new IncidentList.Summary(Nbt.str(x, "id"), Nbt.str(x, "kind"), Nbt.l(x, "openedMs", 0), Nbt.l(x, "closedMs", -1), Nbt.bool(x, "open"),
                    Nbt.bool(x, "complete"), Nbt.str(x, "incompleteReason"), Nbt.i(x, "repeats", 0), Nbt.l(x, "suppressedBefore", 0), Nbt.l(x, "bytes", 0),
                    Nbt.str(x, "headline"), Nbt.bool(x, "jfr")));
        }
        l.sort((a, b) -> Long.compare(b.openedMillis(), a.openedMillis()));
        Map<String, Object> st = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "status").entrySet()) if (e.getValue() != null) st.put(e.getKey(), plain(e.getValue()));
        return new IncidentList(l, st);
    }

    @SuppressWarnings("unchecked")
    static IncidentPart incidentPart(Map<String, Object> d) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (d.get("d") instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) d.get("d")).entrySet()) if (e.getValue() != null) data.put(e.getKey(), plain(e.getValue()));
        } else {
            for (Map.Entry<String, Object> e : d.entrySet()) if (e.getValue() != null && !e.getKey().equals("id") && !e.getKey().equals("part")) data.put(e.getKey(), plain(e.getValue()));
        }
        return new IncidentPart(Nbt.str(d, "id"), Nbt.str(d, "part"), data);
    }

    @SuppressWarnings("unchecked")
    static BlockContext block(Map<String, Object> d) {
        Map<String, Object> q = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "quarantine").entrySet()) if (e.getValue() != null) q.put(e.getKey(), plain(e.getValue()));
        Map<String, Object> cost = Nbt.compound(d, "cost"), rg = Nbt.compound(d, "region");
        return new BlockContext(Nbt.str(d, "dim"), Nbt.bool(d, "hit"), Nbt.ints(d, "pos"), Nbt.bool(d, "visible"), Nbt.str(d, "reason"),
                Nbt.str(d, "block"), Nbt.str(d, "be"), Nbt.str(d, "diagnosis"), Nbt.str(d, "sleep"), q, m(cost, "chunkEstMsPerSec", "ms/s"),
                Nbt.i(rg, "id", RegionSummary.NONE), Nbt.str(rg, "mode"), Nbt.str(rg, "executor"), Nbt.str(d, "executionOwner"), Nbt.str(d, "validatedBy"));
    }

    /** core.region detail → RegionDetails (counters: every number of the row; unavailable: the fields the Core marks so). */
    @SuppressWarnings("unchecked")
    static RegionDetails regionDetail(Map<String, Object> d) {
        Map<String, Object> r = Nbt.compound(d, "region");
        int[] b = Nbt.ints(r, "b");
        RegionSummary s = new RegionSummary(Nbt.i(r, "id", 0), Nbt.str(r, "dim"), b.length == 4 ? b[0] : 0, b.length == 4 ? b[1] : 0,
                b.length == 4 ? b[2] : 0, b.length == 4 ? b[3] : 0, m(r, "msptAvg", "ms"), "FREE_RUNNING".equals(Nbt.str(r, "mode")),
                Nbt.i(r, "entities", -1), health(Nbt.str(r, "health")));
        Map<String, Measure> c = new TreeMap<>();
        for (String k : List.of("tps", "pacePct", "msptAvg", "msptP95", "msptMax", "tickDebt", "fifoDepth", "mailbox", "outboundPending", "players",
                "entities", "localTick", "slowestPerSec", "mainWaitMsPerSec", "fifoMax", "tickDebtMax", "debtCap", "chunks")) {
            if (Nbt.has(r, k)) c.put(k, m(r, k, unitOf(k)));
        }
        Map<String, Object> rounds = Nbt.compound(r, "rounds");
        if (Nbt.has(rounds, "executed")) c.put("roundsExecuted", m(rounds, "executed", "count"));
        for (Map.Entry<String, Object> cat : Nbt.compound(rounds, "notExecuted").entrySet()) {
            if (!(cat.getValue() instanceof Map)) continue;
            long sum = 0;
            for (Object v : ((Map<String, Object>) cat.getValue()).values()) if (v instanceof Number n) sum += n.longValue();
            c.put("notExecuted:" + cat.getKey(), Measure.of(sum, "units"));
        }
        Map<String, Object> infl = Nbt.compound(r, "influence");
        if (Nbt.has(infl, "mainWaitMsTotal")) c.put("influence.mainWaitMsTotal", m(infl, "mainWaitMsTotal", "ms"));
        if (Nbt.has(infl, "slowestInBarrierRounds")) c.put("influence.slowestInBarrierRounds", m(infl, "slowestInBarrierRounds", "count"));
        Map<String, Object> lag = Nbt.compound(r, "lag");
        for (String k : List.of("batches", "lateBatches", "lagTicksSum", "lagTicksMax")) if (Nbt.has(lag, k)) c.put("lag." + k, m(lag, k, k.startsWith("lag") ? "ticks" : "count"));
        List<Integer> nb = new ArrayList<>();
        for (Map<String, Object> n : Nbt.compounds(r, "neighbours")) nb.add(Nbt.i(n, "id", 0));
        Map<String, String> un = new TreeMap<>();
        for (String k : List.of("dependencyGroup", "machines")) if (Nbt.has(r, k)) un.put(k, Nbt.str(r, k));
        if (Nbt.has(rounds, "repeated")) un.put("roundsRepeated", Nbt.str(rounds, "repeated"));
        if (Nbt.has(r, "rates")) un.put("rates", "warming: rates need a second observation (ask again)");
        un.put("players", "names are served by players / overview sections (VIEW_PLAYER_POSITIONS)");
        String mode = switch (Nbt.str(r, "mode")) {
            case "FREE_RUNNING" -> "FREE_RUNNING";
            case "BARRIER" -> "REGION";
            case "DISABLED" -> "DISABLED";
            case "RETIRED" -> "RETIRED";
            default -> "UNKNOWN";
        };
        return new RegionDetails(s, mode, Nbt.str(r, "executor"), List.of(), c, nb, un);
    }

    static String unitOf(String k) {
        if (k.startsWith("mspt") || k.endsWith("Ms")) return "ms";
        if (k.equals("tps")) return "tps";
        if (k.equals("pacePct")) return "%";
        if (k.toLowerCase(java.util.Locale.ROOT).contains("debt")) return "ticks";
        if (k.equals("mainWaitMsPerSec")) return "ms/s";
        if (k.equals("slowestPerSec")) return "1/s";
        return "count";
    }

    /** core.machines (by dimension/region/chunk/mod/type) → machine rows. msPerTick = estimated ms per second / 20. */
    @SuppressWarnings("unchecked")
    static Page<MachineSummary> machines(Map<String, Object> d, MachineQuery q) {
        List<MachineSummary> rows = new ArrayList<>();
        for (Map.Entry<String, Object> e : d.entrySet()) {
            if (!e.getKey().startsWith("m:") || !(e.getValue() instanceof Map)) continue;
            Map<String, Object> x = (Map<String, Object>) e.getValue();
            Measure perTick = Nbt.has(x, "estMsPerSec") ? Measure.of(Nbt.num(x, "estMsPerSec") / 20.0, "ms")
                    : Nbt.has(x, "msPerSec") ? Measure.of(Nbt.num(x, "msPerSec") / 20.0, "ms") : Measure.unknown("ms");
            int[] ch = Nbt.ints(x, "chunk");
            rows.add(new MachineSummary(Nbt.str(x, "key"), q.groupBy(), Nbt.str(x, "type"), Nbt.str(x, "mod"), Nbt.has(x, "dim") ? Nbt.str(x, "dim") : null,
                    ch.length == 2 ? ch[0] * 16 : 0, 0, ch.length == 2 ? ch[1] * 16 : 0, Nbt.has(x, "chunksWithCost") ? Nbt.l(x, "chunksWithCost", -1) : -1,
                    perTick, m(x, "share", "ratio"), Nbt.has(x, "mode") ? Nbt.str(x, "mode") : "UNKNOWN", null, false, Health.UNKNOWN));
        }
        Map<String, Object> pg = Nbt.compound(d, "page");
        return new Page<>(rows, Nbt.bool(pg, "next") ? String.valueOf(Nbt.i(pg, "page", 0) + 1) : null, Nbt.i(pg, "total", rows.size()));
    }
}
