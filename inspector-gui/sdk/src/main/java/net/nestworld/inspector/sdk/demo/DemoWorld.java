package net.nestworld.inspector.sdk.demo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.nestworld.inspector.sdk.model.AlertInfo;
import net.nestworld.inspector.sdk.model.DimensionInfo;
import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.Issue;
import net.nestworld.inspector.sdk.model.MachineSummary;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.MemoryInfo;
import net.nestworld.inspector.sdk.model.MetricHistory;
import net.nestworld.inspector.sdk.model.PlayerInfo;
import net.nestworld.inspector.sdk.model.RegionDetails;
import net.nestworld.inspector.sdk.model.RegionSummary;
import net.nestworld.inspector.sdk.model.ServerOverview;
import net.nestworld.inspector.sdk.spi.OwnershipProvider;

/**
 * Deterministic invented world: every number is a pure function of (seed, scenario, time, index), so a given seed
 * and clock always produce the same data (tests, screenshots) while values still move over time. Machines are
 * generated lazily by index — 100 000 of them cost nothing until a page is read.
 */
final class DemoWorld {
    static final String[] DIMS = {"minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"};
    static final String[][] TYPES = {
            {"ae2", "ae2:controller"}, {"ae2", "ae2:drive"}, {"ae2", "ae2:pattern_provider"}, {"mekanism", "mekanism:digital_miner"},
            {"mekanism", "mekanism:electrolytic_separator"}, {"mekanism", "mekanism:mechanical_pipe"}, {"pipez", "pipez:item_pipe"},
            {"create", "create:mechanical_press"}, {"minecraft", "minecraft:hopper"}, {"minecraft", "minecraft:furnace"},
            {"botania", "botania:mana_pool"}, {"thermal", "thermal:machine_pulverizer"}};
    /** Demo identities — invented, never real players. */
    static final String ALEX = "alex", SAM = "sam", KIM = "kim";
    static final Map<String, String> NAMES = Map.of(ALEX, "Alex_Demo", SAM, "Sam_Demo", KIM, "Kim_Demo");

    final long seed;

    DemoWorld(long seed) { this.seed = seed; }

    // ------------------------------------------------------------------ deterministic noise

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    /** Uniform in [0,1) for (seed, key, i). */
    double u(long key, long i) { return (mix(seed * 0x9E3779B97F4A7C15L + key * 0xC2B2AE3D27D4EB4FL + i) >>> 11) * 0x1.0p-53; }

    /** Smooth noise in [-1,1] over time (seconds), period ~ 20 s. */
    double wave(long key, long tSec) {
        double a = u(key, tSec / 20), b = u(key, tSec / 20 + 1);
        double f = (tSec % 20) / 20.0;
        return (a + (b - a) * f) * 2 - 1;
    }

    // ------------------------------------------------------------------ server numbers per scenario

    record Tick(double tps, double mspt, double msptMax, double serial, double parallel) {}

    Tick tick(DemoScenario s, long tSec) {
        double n = wave(1, tSec), m = wave(2, tSec);
        return switch (s) {
            case LOW_TPS -> new Tick(12 + 1.5 * n, 82 + 8 * m, 140 + 20 * m, 61 + 5 * n, 21 + 3 * m);
            case MAIN_OVERLOADED -> new Tick(16.5 + n, 58 + 6 * m, 95 + 15 * m, 52 + 5 * n, 6 + m);
            case REGION_OVERLOADED -> new Tick(19.2 + 0.6 * n, 46 + 4 * m, 75 + 10 * m, 14 + 2 * n, 32 + 4 * m);
            case HIGH_CPU -> new Tick(20 - 0.1 * Math.abs(n), 38 + 3 * m, 49 + 3 * m, 9 + n, 29 + 3 * m);
            case MEMORY_GC -> new Tick(18.4 + n, 44 + 6 * m, 310 + 60 * Math.abs(m), 18 + 2 * n, 20 + 3 * m);
            case BIG_FACTORY -> new Tick(19.6 + 0.4 * n, 41 + 3 * m, 60 + 8 * m, 21 + 2 * n, 20 + 2 * m);
            case CHUNK_GENERATION -> new Tick(18.8 + n, 47 + 5 * m, 120 + 30 * Math.abs(m), 31 + 4 * n, 16 + 2 * m);
            case NETWORK -> new Tick(19.5 + 0.5 * n, 36 + 4 * m, 58 + 6 * m, 20 + 2 * n, 16 + 2 * m);
            case MAIN_DEPS_CONFLICT -> new Tick(17.8 + n, 54 + 5 * m, 88 + 12 * m, 44 + 4 * n, 10 + 2 * m);
            case QUARANTINE -> new Tick(19.9, 24 + 2 * m, 33 + 3 * m, 10 + n, 14 + m);
            case EMPTY -> new Tick(20, 1.2 + 0.2 * m, 3 + 0.5 * m, 0.8, 0.4);
            default -> new Tick(20 - 0.05 * Math.abs(n), 18 + 3 * m, 31 + 5 * m, 8 + n, 10 + m);
        };
    }

    MemoryInfo memory(DemoScenario s, long tSec, long gcCountBase) {
        boolean gc = s == DemoScenario.MEMORY_GC;
        double max = 10240, used = gc ? 9100 + 600 * Math.abs(wave(3, tSec)) : 3900 + 900 * Math.abs(wave(3, tSec));
        double after = gc ? 8650 : 2800;
        double cont = gc ? 15800 : 11800, lim = 16384;
        Health h = gc ? Health.CRITICAL : Health.NORMAL;
        return new MemoryInfo(Measure.of(Math.round(used), "MiB"), Measure.of(max, "MiB"), Measure.of(max, "MiB"), Measure.of(after, "MiB"),
                true, (tSec % 9) * 1000L, Measure.of(612, "MiB"), Measure.of(gc ? 12900 : 8100, "MiB"), Measure.of(cont, "MiB"),
                Measure.of(lim, "MiB"), Measure.of(gc ? 220 : 2100, "MiB"), gcCountBase + tSec / (gc ? 2 : 15),
                tSec / (gc ? 40 : 3600), (gcCountBase + tSec / (gc ? 2 : 15)) * (gc ? 180 : 12), h);
    }

    List<PlayerInfo> players(DemoScenario s, long tSec) {
        if (s == DemoScenario.EMPTY) return List.of();
        List<PlayerInfo> out = new ArrayList<>();
        out.add(new PlayerInfo(NAMES.get(ALEX), DIMS[0], 120 + (int) (8 * wave(4, tSec)), 70, -340, 7, 23));
        out.add(new PlayerInfo(NAMES.get(SAM), DIMS[0], 135, 64, -330, 7, 41));
        out.add(new PlayerInfo(NAMES.get(KIM), DIMS[1], -40, 80, 12, 2, 88));
        if (s == DemoScenario.NETWORK) for (int i = 0; i < 57; i++) out.add(new PlayerInfo("Guest" + i + "_Demo", DIMS[i % 2], i * 40, 70, i * -30, i % 12, 60 + i));
        return out;
    }

    List<DimensionInfo> dims(DemoScenario s, long tSec, Tick t) {
        List<DimensionInfo> out = new ArrayList<>();
        for (int d = 0; d < DIMS.length; d++) {
            double share = d == 0 ? 0.7 : d == 1 ? 0.2 : 0.05;
            double ms = s == DemoScenario.EMPTY ? 0.1 : t.mspt() * share;
            Map<String, Double> ph = new LinkedHashMap<>();
            ph.put("entities", ms * 0.35);
            ph.put("blockEntities", ms * 0.45);
            ph.put("chunks", ms * (s == DemoScenario.CHUNK_GENERATION && d == 0 ? 0.6 : 0.15));
            ph.put("other", ms * 0.05);
            int regions = s == DemoScenario.EMPTY ? 0 : regionsIn(d);
            out.add(new DimensionInfo(DIMS[d], Measure.of(ms, "ms"), s == DemoScenario.EMPTY ? 0 : d == 0 ? 2 : d == 1 ? 1 : 0,
                    s == DemoScenario.EMPTY ? 0 : 1400 / (d + 1), true, regions, d == 0 ? 3 : 0, ph,
                    ms > 40 ? Health.CRITICAL : ms > 30 ? Health.WARNING : Health.NORMAL));
        }
        return out;
    }

    static int regionsIn(int dimIndex) { return dimIndex == 0 ? 12 : dimIndex == 1 ? 3 : 1; }

    List<AlertInfo> alerts(DemoScenario s, long nowMs) {
        List<AlertInfo> a = new ArrayList<>();
        long since = nowMs - 95_000;
        switch (s) {
            case LOW_TPS -> a.add(new AlertInfo("lowTps", "lowTps", List.of("12.1", "60"), "TPS below 18 for 60 s (now 12.1)", since, false, Health.CRITICAL));
            case REGION_OVERLOADED -> a.add(new AlertInfo("dimSlow:minecraft:overworld", "dimSlow", List.of("minecraft:overworld", "46"),
                    "Dimension minecraft:overworld above 50 ms per tick", since, false, Health.WARNING));
            case MEMORY_GC -> {
                a.add(new AlertInfo("fullGc", "fullGc", List.of("5", "10"), "5 old-generation GCs in 10 min", since, false, Health.WARNING));
                a.add(new AlertInfo("containerPressure", "containerPressure", List.of("15580", "16384"),
                        "Container memory without reclaimable cache at 15580 of 16384 MiB limit", since, false, Health.CRITICAL));
            }
            case QUARANTINE -> a.add(new AlertInfo("event:quarantine", "event", List.of("demo_mod:broken_machine"),
                    "Machine type demo_mod:broken_machine quarantined after 5 errors", since, true, Health.WARNING));
            default -> { }
        }
        return a;
    }

    ServerOverview overview(DemoScenario s, long nowMs, long startMs) {
        long tSec = nowMs / 1000;
        Tick t = tick(s, tSec);
        Measure tps = Measure.of(Math.min(20, t.tps()), "tps"), mspt = Measure.of(t.mspt(), "ms");
        MemoryInfo mem = memory(s, tSec, 40);
        List<PlayerInfo> players = players(s, tSec);
        Health h = ServerOverview.tickHealth(tps, mspt).worst(mem.health());
        return new ServerOverview("47.4.665-demo", Math.max(0, (nowMs - startMs) / 1000 + 7200), tps, mspt, Measure.of(t.msptMax(), "ms"),
                Measure.of(t.mspt() * 0.92, "ms"), Measure.of(t.mspt() * 1.35, "ms"), Measure.of(t.mspt() * 1.7, "ms"),
                Measure.of(t.serial(), "ms"), Measure.of(t.parallel(), "ms"), mem, players.size(), players, dims(s, tSec, t),
                alerts(s, nowMs), s == DemoScenario.LOW_TPS ? 140 : s == DemoScenario.MEMORY_GC ? 22 : 1, h);
    }

    MetricHistory history(DemoScenario s, int tier, long nowMs) {
        int step = tier == 0 ? 1 : tier == 1 ? 10 : 60, n = tier == 0 ? 600 : tier == 1 ? 720 : 1440;
        long end = nowMs / 1000;
        Map<String, double[]> m = new LinkedHashMap<>();
        double[] tps = new double[n], mspt = new double[n], heap = new double[n], after = new double[n], players = new double[n];
        for (int i = 0; i < n; i++) {
            long ts = end - (long) (n - 1 - i) * step;
            Tick t = tick(s, ts);
            tps[i] = Math.min(20, t.tps());
            mspt[i] = t.mspt();
            heap[i] = memory(s, ts, 40).heapUsed().value();
            after[i] = i < 3 ? Double.NaN : memory(s, ts, 40).heapAfterGc().value();   // no GC data yet at the start: NaN, not 0
            players[i] = s == DemoScenario.EMPTY ? 0 : 3;
        }
        m.put("tps", tps);
        m.put("mspt", mspt);
        m.put("heapUsedMb", heap);
        m.put("heapAfterGcMb", after);
        m.put("players", players);
        return new MetricHistory(tier, step, end, m);
    }

    // ------------------------------------------------------------------ regions

    List<RegionSummary> regions(DemoScenario s, long tSec) {
        if (s == DemoScenario.EMPTY) return List.of();
        List<RegionSummary> out = new ArrayList<>();
        for (int d = 0; d < DIMS.length; d++) {
            for (int r = 0; r < regionsIn(d); r++) {
                int cx = (r % 4) * 32 - 64, cz = (r / 4) * 32 - 48;
                double ms = 1.5 + 3 * u(10 + d, r) + 0.5 * wave(20 + r, tSec);
                if (s == DemoScenario.REGION_OVERLOADED && d == 0 && r == 7) ms = 44 + 3 * wave(30, tSec);
                if (s == DemoScenario.HIGH_CPU) ms *= 2.6;
                Health h = ms > 40 ? Health.CRITICAL : ms > 25 ? Health.WARNING : Health.NORMAL;
                out.add(new RegionSummary(r, DIMS[d], cx, cz, cx + 31, cz + 31, Measure.of(ms, "ms"), d == 0 && r < 3,
                        (int) (40 + 400 * u(40 + d, r)), h));
            }
        }
        return out;
    }

    RegionDetails details(DemoScenario s, RegionSummary r, long tSec) {
        // SDK 0.3.0: the same counter names as the Core's core.region section
        boolean hot = s == DemoScenario.REGION_OVERLOADED && r.id() == 7;
        Map<String, Measure> c = new LinkedHashMap<>();
        c.put("roundsExecuted", Measure.of(tSec * 20, "count"));
        c.put("tps", Measure.of(hot ? 12.5 : 20, "tps"));
        c.put("pacePct", Measure.of(hot ? 62.5 : 100, "%"));
        c.put("msptAvg", r.tickMs());
        c.put("msptP95", Measure.of(r.tickMs().orElse(0) * 1.4, "ms"));
        c.put("tickDebt", Measure.of(hot ? 40 : 0, "ticks"));
        c.put("fifoDepth", Measure.of(hot ? 80 : 0, "count"));
        c.put("mailbox", Measure.of(hot ? 412 : 3, "count"));
        c.put("entities", Measure.of(r.entities(), "count"));
        c.put("mainWaitMsPerSec", Measure.of(hot ? 260 : 0, "ms/s"));
        c.put("slowestPerSec", Measure.of(hot ? 18 : 0.2, "1/s"));
        if (hot) c.put("notExecuted:overload_loss", Measure.of(0, "units"));
        if (s == DemoScenario.QUARANTINE && r.id() == 2) c.put("notExecuted:quarantine", Measure.of(5400, "units"));
        List<String> players = new ArrayList<>();
        if (r.dimension().equals(DIMS[0]) && r.id() == 7) { players.add(NAMES.get(ALEX)); players.add(NAMES.get(SAM)); }
        List<Integer> nb = new ArrayList<>();
        if (r.id() > 0) nb.add(r.id() - 1);
        if (r.id() + 1 < regionsIn(Arrays.asList(DIMS).indexOf(r.dimension()))) nb.add(r.id() + 1);
        String mode = s == DemoScenario.QUARANTINE && r.id() == 2 ? "QUARANTINE" : r.freeRunning() ? "FREE_RUNNING" : "REGION";
        return new RegionDetails(r, mode, "NestWorld-Region-" + r.id(), players, c, nb,
                Map.of("roundsRepeated", "unavailable: repeated rounds are measured only by the test probes",
                        "dependencyGroup", "unavailable: MAIN-DEPS groups run on MAIN/the keyed pool, not inside a region",
                        "machines", "unavailable: block entities are not counted per region"));
    }

    // ------------------------------------------------------------------ machines (lazy, by index)

    int machineCount(DemoScenario s) {
        return switch (s) {
            case EMPTY -> 0;
            case HUGE_MACHINES -> 100_000;
            case BIG_FACTORY -> 20_000;
            default -> 2_000;
        };
    }

    String[] typeOf(int i, DemoScenario s) {
        if (s == DemoScenario.BIG_FACTORY && u(50, i) < 0.6) return TYPES[1];
        return TYPES[(int) (u(51, i) * TYPES.length)];
    }

    /** Cost per tick in ms, heavy-tailed. */
    double cost(int i, DemoScenario s) {
        double c = 0.002 + 0.05 * Math.pow(u(52, i), 6);
        if (s == DemoScenario.MAIN_OVERLOADED && i % 97 == 0) c += 0.8;
        return c;
    }

    /** Owner of machine i; empty = undefined ownership (every 17th). */
    Optional<OwnershipProvider.Owner> ownerOf(int i, DemoOwnership own) {
        if (i % 17 == 0) return Optional.empty();
        return switch (i % 3) {
            case 0 -> Optional.of(own.player(ALEX));
            case 1 -> Optional.of(own.team("builders"));
            default -> Optional.of(own.player(KIM));
        };
    }

    int[] pos(int i) {
        return new int[] {(int) (u(53, i) * 2000) - 1000, 20 + (int) (u(54, i) * 100), (int) (u(55, i) * 2000) - 1000};
    }

    String mode(int i, DemoScenario s) {
        String[] t = typeOf(i, s);
        if (s == DemoScenario.QUARANTINE && i % 211 == 0) return "QUARANTINE";
        if (s == DemoScenario.MAIN_OVERLOADED && i % 97 == 0) return "MAIN";
        if ("ae2".equals(t[0]) && s == DemoScenario.MAIN_DEPS_CONFLICT) return "MAIN";
        return u(56, i) < 0.3 ? "SLEEP" : "REGION";
    }

    MachineSummary machine(int i, DemoScenario s, String ownerName, boolean shared, double mainMs) {
        String[] t = typeOf(i, s);
        int[] p = pos(i);
        double c = cost(i, s);
        String dim = DIMS[i % 7 == 0 ? 1 : 0];
        Health h = c > 0.5 ? Health.CRITICAL : c > 0.05 ? Health.WARNING : Health.NORMAL;
        return new MachineSummary(dim + "@" + p[0] + "," + p[1] + "," + p[2], MachineSummary.Kind.INDIVIDUAL, t[1], t[0], dim, p[0], p[1], p[2], 1,
                Measure.of(c, "ms"), Measure.of(c / mainMs, "share"), mode(i, s), ownerName, shared, h);
    }

    /** Indices of machines sorted by cost (descending), computed once per scenario on demand. */
    int[] sortedByCost(DemoScenario s, int[] candidates) {
        Integer[] boxed = new Integer[candidates.length];
        for (int k = 0; k < candidates.length; k++) boxed[k] = candidates[k];
        Arrays.sort(boxed, Comparator.comparingDouble((Integer i) -> -cost(i, s)).thenComparingInt(i -> i));
        int[] out = new int[boxed.length];
        for (int k = 0; k < out.length; k++) out[k] = boxed[k];
        return out;
    }

    // ------------------------------------------------------------------ diagnostics

    List<Issue> issues(DemoScenario s, long nowMs, boolean ownOnly) {
        List<Issue> out = new ArrayList<>();
        long since = nowMs - 95_000;
        switch (s) {
            case LOW_TPS -> out.add(issue("demo.lowTps", since, "server", Health.CRITICAL, Map.of("tps", Measure.of(12.1, "tps"),
                    "mspt", Measure.of(82, "ms")), "TPS ≥ 18, MSPT ≤ 50 ms", List.of("MSPT above the 50 ms budget for 95 s", "serial part 61 ms of 82 ms"),
                    Issue.Confidence.CORRELATED, List.of("serial work on MAIN grew (pinned machines or MAIN-DEPS groups)"),
                    List.of("Open the MAIN cost by mod", "Check pins added recently"), List.of("demo.tps-drop"), List.of("core.pin.mod.session")));
            case REGION_OVERLOADED -> out.add(issue("demo.regionSlow:overworld#7", since, "region:minecraft:overworld#7", Health.CRITICAL,
                    Map.of("regionTickMs", Measure.of(44, "ms"), "mailboxDepth", Measure.of(412, "count")), "region tick ≤ 25 ms",
                    List.of("region #7 tick 44 ms, the next slowest 4.6 ms", "412 queued mailbox items"), Issue.Confidence.SUSPECTED,
                    List.of("many machines concentrated in one region"), List.of("Split the region (admin)", "Look at the machines in this region"),
                    List.of("demo.tps-drop"), List.of("core.region.split")));
            case MEMORY_GC -> out.add(issue("demo.memory", since, "jvm", Health.CRITICAL, Map.of("heapAfterGc", Measure.of(8650, "MiB"),
                    "heapMax", Measure.of(10240, "MiB")), "heap after GC < 70 % of max", List.of("heap after GC 84 % of max", "5 old GCs in 10 min"),
                    Issue.Confidence.CONFIRMED, List.of("live data close to the heap limit"), List.of("Reduce loaded chunks or raise -Xmx after checking the container limit"),
                    List.of(), List.of()));
            case QUARANTINE -> out.add(issue("demo.quarantine", since, "type:demo_mod:broken_machine", Health.WARNING, Map.of("errors", Measure.of(5, "count")),
                    "no repeated tick errors", List.of("5 tick errors in 60 s"), Issue.Confidence.CONFIRMED,
                    List.of("the mod throws in its tick method"), List.of("Report to the mod author; the machine stays quarantined (blocks and inventories are kept)"),
                    List.of(), List.of("core.quarantine.validate", "core.quarantine.resume")));
            case MAIN_DEPS_CONFLICT -> out.add(issue("demo.maindeps", since, "maindeps", Health.WARNING, Map.of("largestGroup", Measure.of(1870, "count"),
                    "mainFallbacks", Measure.of(312, "count/s")), "largest group < 200", List.of("one group of 1870 machines joined through a shared AE2 network"),
                    Issue.Confidence.SUSPECTED, List.of("a shared storage network links most machines"), List.of("Inspect the dependency graph (P1)"), List.of(), List.of()));
            case STALE_DATA -> out.add(issue("demo.noData", since, "server", Health.UNKNOWN, Map.of(), "pushes every second",
                    List.of("last overview 5 min old"), Issue.Confidence.NO_DATA, List.of("Cause unknown"), List.of("Reconnect"), List.of(), List.of()));
            default -> { }
        }
        if (ownOnly) {
            // a player sees only findings about their own machines; demo: the shared furnace of the team
            List<Issue> own = new ArrayList<>();
            own.add(issue("demo.own.idleFurnace", since, "machine:own", Health.NORMAL, Map.of("idleShare", Measure.of(0.92, "share")),
                    "—", List.of("your team's furnace idles 92 % of the time"), Issue.Confidence.CONFIRMED, List.of("no input items"),
                    List.of("Nothing to do: idle machines cost almost nothing"), List.of(), List.of()));
            return own;
        }
        return out;
    }

    private static Issue issue(String id, long since, String comp, Health h, Map<String, Measure> m, String expected, List<String> ev,
                               Issue.Confidence c, List<String> causes, List<String> advice, List<String> articles, List<String> actions) {
        return new Issue(id, since, comp, h, m, expected, ev, c, causes, advice, articles, actions);
    }

    static String lower(String s) { return s == null ? null : s.toLowerCase(Locale.ROOT); }

    static Set<String> dims() { return Set.of(DIMS); }
}
