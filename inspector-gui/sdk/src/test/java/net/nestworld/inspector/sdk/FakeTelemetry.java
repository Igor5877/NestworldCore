package net.nestworld.inspector.sdk;

import static net.nestworld.inspector.sdk.FakeCoreServer.map;

import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.network.Nbt;

/**
 * Payloads of the Core telemetry sections (net.nestworld.inspect.telemetry, Core INS-009/010/012/013/026) in the SDK's
 * NBT representation, mirrored key by key from the Core builders. The bot run against a real Core (INSPECTOR-STATUS,
 * INS-03) checks the same mapping on real frames.
 */
final class FakeTelemetry {
    private FakeTelemetry() {}

    static Map<String, Object> win(int n, float mean) {
        return map("n", n, "mean", mean, "p50", mean * 0.9f, "p95", mean * 1.4f, "p99", mean * 1.8f, "max", mean * 2f);
    }

    static Map<String, Object> data(String sec, Map<String, Object> a, int op) {
        String view = Nbt.str(a, "view");
        return switch (sec) {
            case "core.server" -> map("t", 1L, "versions", map("core", "47.4.700-test", "minecraft", "1.20.1", "forge", "47.4.700", "java", "17",
                            "jvm", "test", "os", "test", "inspectorProtocol", 3), "uptimeS", 60L,
                    "tick", map("tps", 20f, "w1s", win(20, 12f), "w10s", win(200, 12f), "w60s", win(1200, 11f), "budgetMs", 50f, "ticksNotRead", 0L,
                            "method", "vanilla tickTimes"),
                    "cpu", map("processPct", 23f, "availableProcessors", 4, "liveThreads", 80, "note", "share of all processors"),
                    "memory", map("usedMb", 1000, "maxMb", 4096, "afterGcMb", 800, "gcCount", 12L, "oldGcCount", 0L, "gcPauseMsTotal", 120L, "afterGcHeapOnly", (byte) 1),
                    "gc", map("count", 12L, "oldCount", 0L, "pauseMsTotal", 120L, "pauseMsLast60s", 8f),
                    "players", map("count", 1, "max", 20),
                    "dims", Nbt.NbtList.ofCompounds(List.of(map("id", "minecraft:overworld", "ms", 9f, "players", 1, "chunks", 400, "managed", (byte) 1,
                            "regions", 4, "freeRunning", 0))),
                    "subsystems", map("regionSystem", (byte) 1, "noLostWork", (byte) 1, "logicalSleep", "UNAVAILABLE: not in this build"),
                    "queues", map("frQueueDepth", 0, "frTickDebtMax", 0, "mailboxDepth", 2, "frTickDebtCap", 40),
                    "errors", map("FAULT", map("events", 0L, "units", 0L, "lossUnits", 0L), "LOAD", map("events", 3L, "units", 30L, "lossUnits", 0L),
                            "POLICY", map("events", 0L, "units", 0L, "lossUnits", 0L)),
                    "longTicks10m", 0);
            case "core.region" -> Nbt.has(a, "id")
                    ? map("t", 1L, "region", map("id", Nbt.i(a, "id", 0), "dim", Nbt.str(a, "dim"), "b", new int[] {0, 0, 15, 15}, "chunks", 256L,
                            "mode", "BARRIER", "executor", "NestWorld-Region-3", "owner", "none", "localTick", 1200L, "msptAvg", 4f, "msptP95", 6f,
                            "msptMax", 9f, "tickDebt", 0, "fifoDepth", 0, "mailbox", 1, "outboundPending", 0, "players", 1, "entities", 10, "tps", 20f,
                            "pacePct", 100f, "mainWaitMsPerSec", 0f, "rateWindowS", 2f,
                            "rounds", map("executed", 1200L, "notExecuted", map("emergency_skip", map("MOD_EXCEPTION/SKIPPED", 2L)),
                                    "sleep", "shadow", "repeated", "unavailable: repeated rounds are measured only by the test probes"),
                            "health", "NORMAL", "influence", map("mainWaitMsTotal", 0L, "slowestInBarrierRounds", 5L, "barrierRounds", 6000L, "meaning", "x"),
                            "lag", map("batches", 0L, "lateBatches", 0L, "lagTicksSum", 0L, "lagTicksMax", 0L),
                            "neighbours", Nbt.NbtList.ofCompounds(List.of(map("id", 4, "msptAvg", 30f, "mode", "FREE_RUNNING"))),
                            "dependencyGroup", "unavailable: MAIN-DEPS groups run on MAIN", "machines", "unavailable: not counted per region"),
                    "chunks", map("list", Nbt.NbtList.ofCompounds(List.of(map("c", new int[] {0, 0}, "decayedMs", 1.5f, "borderBand", (byte) 1))),
                            "page", 0, "size", 128, "total", 256L, "next", (byte) 1, "method", "decayed"))
                    : map("t", 1L, "r:minecraft:overworld#3", map("id", 3, "dim", "minecraft:overworld", "mode", "BARRIER", "msptAvg", 4f),
                    "page", map("page", 0, "size", 64, "total", 1, "next", (byte) 0, "sort", "tick"));
            case "core.rounds" -> map("keys", Nbt.NbtList.ofCompounds(List.of(map("class", "FAULT", "reason", "MOD_EXCEPTION", "outcome", "SKIPPED",
                            "loss", (byte) 1, "category", "emergency_skip", "kind", "BLOCK_ENTITY", "dim", "minecraft:overworld", "region", 3, "events", 2L, "units", 2L))),
                    "truncated", (byte) 0, "categories", map("emergency_skip", map("events", 2L, "units", 2L)),
                    "window", map("FAULT/MOD_EXCEPTION/SKIPPED", map("events", 1L, "units", 1L)), "windowS", Nbt.i(a, "windowS", 60),
                    "legend", map("repeated", "unavailable"), "t", 1L);
            case "core.threads" -> map("t:1", map("name", "Server thread", "group", "MAIN", "state", "RUNNING", "jvmState", "RUNNABLE", "cpuMs", 600f,
                            "cpuPct", 30f, "iv", new long[] {1000L, 3000L, 600_000L, 0L}),
                    "t:40", map("name", "NestWorld-Region-3", "group", "REGION", "state", "WAITING_FOR_WORK", "jvmState", "WAITING", "lock", "queue",
                            "cpu", "warming", "regionId", 3, "fifoDepth", 0, "tickDebt", 0),
                    "groups", map("MAIN", map("threads", 1, "cpuMs", 600f, "busy", 1), "REGION", map("threads", 1)),
                    "states", map("RUNNING", 1, "WAITING_FOR_WORK", 1),
                    "mainWaits", map("barrier.block_entity", map("rounds", 100L, "waitMsTotal", 50f, "pollTaskMsTotal", 1f, "timeouts", 0L, "waitMsPerSec", 2f),
                            "freeRunningBackpressure", map("waitMsTotal", 0f, "meaning", "MAIN waited for a full queue"),
                            "notMeasured", map("saveRendezvous", "not measured separately"), "kpi", map("tickMs", 12f, "serialMs", 8f, "waitMs", 4f, "parallelMs", 2f)),
                    "domains", Nbt.NbtList.ofCompounds(List.of(map("name", "grid", "thread", "NestWorld-Domain-grid", "alive", (byte) 1, "pending", 0,
                            "jobs", 10L, "ownedJobs", 0L, "failures", 0L, "refused", 0L, "jobMsTotal", 3f))),
                    "keyed", map("poolSize", 4L), "t", 1L, "windowMs", 2000f, "contention", "unknown: off");
            case "core.maindeps" -> "graph".equals(view)
                    ? map("nodes", Nbt.NbtList.ofCompounds(List.of(map("id", "pipez/g1", "provider", "pipez", "dim", "minecraft:overworld", "state", "ACTIVE",
                            "positions", 12, "workers", 2, "bounds", new int[] {0, 60, 0, 10, 64, 10}, "types", map("pipez:item_pipe", 10), "jobs", 100L, "ms", 5f,
                            "tickFailures", 0L, "stockPhases", 0L))),
                    "edges", Nbt.NbtList.ofCompounds(List.of(map("from", "pipez/g1", "to", "pipez/g2", "type", "serialized_with", "active", (byte) 1))),
                    "potential", Nbt.NbtList.ofCompounds(List.of(map("from", "type:a:b", "to", "type:c:d", "type", "contact", "active", (byte) 0, "observations", 7L))),
                    "page", map("page", 0, "size", 64, "total", 1, "next", (byte) 0, "edgesTruncated", (byte) 0), "t", 1L)
                    : map("state", map("hooks", (byte) 0, "apply", (byte) 0, "groupsActive", (byte) 0, "policy", "- (conservative)",
                            "providers", Nbt.NbtList.ofStrings(List.of())), "sizeDistribution", map(), "summary", map("groups", 0, "active", 0, "independent", 0),
                    "largest", Nbt.NbtList.ofCompounds(List.of()), "shareDenominator", map("name", "x", "ms", 0f),
                    "returnsToMain", map("stockReturns", 0L, "submitRefusals", 0L, "demotedGroups", 0L, "releasedGroups", 0L, "verifyFailures", 0L, "byGroupReason", map()),
                    "cost", map("verifyCalls", 0L, "mainAwaitMs", 0f), "activeConflicts", map("concurrentWriters", 0L, "foreignAccess", 0L),
                    "survey", "unavailable: no MAIN-DEPS survey finished in this session", "t", 1L);
            case "core.machines" -> map("m:minecraft:overworld", map("key", "minecraft:overworld", "dim", "minecraft:overworld", "decayedMs", 40f,
                            "estMsPerSec", 20f, "chunksWithCost", 12, "share", 1f),
                    "page", map("page", 0, "size", 64, "total", 1, "next", (byte) 0), "meta", map("by", "dimension"), "t", 1L);
            case "core.block" -> map("dim", "minecraft:overworld", "hit", (byte) 1, "pos", new int[] {1, 64, 2}, "visible", (byte) 1, "block", "minecraft:furnace",
                    "be", "minecraft:furnace", "diagnosis", "cause_unknown", "sleep", "unavailable", "cost", map("chunkEstMsPerSec", 0.2f),
                    "region", map("id", 3, "mode", "BARRIER"), "validatedBy", "server ray trace");
            case "core.sleep" -> map("availability", "UNAVAILABLE", "reason", "the logical-sleep layer is not part of this Core build",
                    "mode", "SHADOW", "nextTick", "unavailable");
            case "core.quarantine" -> map("enabled", (byte) 1, "threshold", 20, "windowMs", 60000L, "isolationLevel", "BLOCK_ENTITY_TICKER",
                    "actions", Nbt.NbtList.ofStrings(List.of("core.quarantine.validate", "core.quarantine.resume")), "active", 0,
                    "history", Nbt.NbtList.ofStrings(List.of()), "t", 1L);
            case "core.telemetry" -> switch (view) {
                case "compare" -> map("series", "mspt", "unit", "ms", "a", map("from", 1L, "to", 2L, "tier", 1, "n", 2, "mean", 10.0, "min", 9.0, "p95", 11.0, "max", 11.0),
                        "b", map("from", 3L, "to", 4L, "tier", 1, "n", 2, "mean", 20.0, "min", 19.0, "p95", 21.0, "max", 21.0), "deltaMean", 10.0, "ratioMean", 2.0);
                case "events" -> map("events", Nbt.NbtList.ofCompounds(List.of(map("t", 5L, "kind", "GC", "component", "jvm", "value", 4.0, "unit", "ms", "text", "1 collection(s)"))),
                        "total", 1L, "dropped", 0L);
                default -> map("tier", Nbt.i(a, "tier", 1), "step", 1, "n", 3, "end", 1_766_400_000L, "t", new long[] {1L, 2L, 3L},
                        "s", map("mspt", new int[] {1200, Integer.MIN_VALUE, 1300}), "units", map("mspt", "ms"));
            };
            case "core.diagnostics" -> map("f:diag.main.overload", map("id", "diag.main.overload", "rule", "diag.main.overload", "title", "MAIN over budget",
                            "since", 1L, "component", "server", "level", "WARNING", "verdict", "MATCH", "measurements", map("msptMean", map("v", 70.0, "u", "ms")),
                            "expected", "≤ 50 ms", "evidence", Nbt.NbtList.ofStrings(List.of("MSPT above 50 ms for 12 s")), "confidence", "CONFIRMED",
                            "causes", Nbt.NbtList.ofStrings(List.of("x")), "advice", Nbt.NbtList.ofStrings(List.of()), "articles", Nbt.NbtList.ofStrings(List.of("core.tps-mspt")),
                            "actions", Nbt.NbtList.ofStrings(List.of("core.incident.record"))),
                    "summary", map("active", 1, "rules", 13, "noData", 4, "level", "WARNING", "windowS", 60, "text", "1 finding(s)"), "t", 1L);
            case "core.incidents" -> Nbt.has(a, "id")
                    ? map("id", Nbt.str(a, "id"), "part", Nbt.str(a, "part"), "kind", "BUDGET", "complete", (byte) 1)
                    : map("i:inc-20261222-200000-budget-1", map("id", "inc-20261222-200000-budget-1", "kind", "BUDGET", "openedMs", 10L, "closedMs", 20L,
                            "open", (byte) 0, "complete", (byte) 1, "repeats", 2, "suppressedBefore", 0L, "bytes", 4000L, "headline", "MSPT above 50 ms", "jfr", (byte) 0),
                    "status", map("auto", (byte) 1, "beforeS", 30, "afterS", 15, "jfr", "OFF"));
            default -> null;
        };
    }
}
