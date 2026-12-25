package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * Immutable snapshot of the whole server (INS-009 "server"). Unknown numbers are {@link Measure#unknown}.
 *
 * @param coreVersion   NestWorld Core version string ("" when the server did not tell)
 * @param uptimeSeconds seconds since start, -1 unknown
 * @param tps           ticks per wall second
 * @param msptMean      mean tick time (ms) over the last second
 * @param msptMax       max tick time (ms) over the last second
 * @param msptP50       percentile tick times (unknown when the source does not compute them)
 * @param serialMs      serial part of the tick (KPI, 10 s window)
 * @param parallelMs    parallel part of the tick (KPI)
 * @param memory        heap / container memory
 * @param playerCount   players online (-1 unknown)
 * @param players       players visible to this user (may be empty when denied; never other users' private data)
 * @param dimensions    per-dimension load
 * @param alerts        active alerts
 * @param longTicks10m  ticks above the long-tick threshold in the last 10 min (-1 unknown)
 * @param health        overall assessment (worst of TPS / MSPT / memory), UNKNOWN when not enough data
 */
public record ServerOverview(String coreVersion, long uptimeSeconds, Measure tps, Measure msptMean, Measure msptMax,
                             Measure msptP50, Measure msptP95, Measure msptP99, Measure serialMs, Measure parallelMs,
                             MemoryInfo memory, int playerCount, List<PlayerInfo> players, List<DimensionInfo> dimensions,
                             List<AlertInfo> alerts, int longTicks10m, Health health) {
    public ServerOverview {
        players = List.copyOf(players);
        dimensions = List.copyOf(dimensions);
        alerts = List.copyOf(alerts);
    }

    /** Tick budget at 20 TPS. */
    public static final double TICK_BUDGET_MS = 50.0;

    /**
     * Health of a TPS/MSPT pair: CRITICAL when TPS &lt; 15 or MSPT &gt; 50 ms, WARNING when TPS &lt; 19 or MSPT &gt; 40 ms,
     * NORMAL otherwise, UNKNOWN without data. Idle CPU at stable 20 TPS is NORMAL (INS-007).
     */
    public static Health tickHealth(Measure tps, Measure mspt) {
        Health h = Health.UNKNOWN;
        if (tps.isKnown()) h = h.worst(tps.value() < 15 ? Health.CRITICAL : tps.value() < 19 ? Health.WARNING : Health.NORMAL);
        if (mspt.isKnown()) h = h.worst(mspt.value() > TICK_BUDGET_MS ? Health.CRITICAL : mspt.value() > 40 ? Health.WARNING : Health.NORMAL);
        return h;
    }
}
