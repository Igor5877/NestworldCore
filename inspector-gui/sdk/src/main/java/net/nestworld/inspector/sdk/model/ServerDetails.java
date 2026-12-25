package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * Server telemetry details (INS-009 "server", section {@code core.server}, VIEW_SERVER). Unknown numbers are
 * {@link Measure#unknown}; added in SDK 0.3.0.
 *
 * @param versions      core, minecraft, forge, java, jvm, os, inspectorProtocol
 * @param tick1s        server tick percentiles of the last second / 10 s / 60 s (nearest rank, from vanilla tickTimes)
 * @param ticksNotRead  ticks the collector could not read (it was more than 100 ticks late); never guessed
 * @param cpuProcessPercent share of ALL available processors used by the JVM (100 = every core busy)
 * @param subsystems    subsystem → state text (regionSystem, freeRunningRegions, noLostWork, quarantine, logicalSleep, ...)
 * @param queues        frQueueDepth, frTickDebtMax, frTickDebtCap, mailboxDepth, domainPending, ...
 * @param errors        FAULT / LOAD / POLICY counters (never summed together)
 */
public record ServerDetails(Map<String, String> versions, long uptimeSeconds, Measure tps, TickWindow tick1s, TickWindow tick10s, TickWindow tick60s,
                            long ticksNotRead, Measure cpuProcessPercent, Measure cpuSystemPercent, int availableProcessors, int liveThreads,
                            MemoryInfo memory, GcInfo gc, int playerCount, int maxPlayers, List<DimensionInfo> dimensions, Map<String, String> subsystems,
                            Map<String, Measure> queues, Map<String, ErrorCounters> errors, Health health) {
    public ServerDetails {
        versions = Map.copyOf(versions);
        dimensions = List.copyOf(dimensions);
        subsystems = Map.copyOf(subsystems);
        queues = Map.copyOf(queues);
        errors = Map.copyOf(errors);
    }

    /** Percentiles of server tick durations in one window; {@code ticks} = 0 → all unknown. */
    public record TickWindow(int ticks, Measure mean, Measure p50, Measure p95, Measure p99, Measure max) {
        public static TickWindow unknown() {
            return new TickWindow(0, Measure.unknown("ms"), Measure.unknown("ms"), Measure.unknown("ms"), Measure.unknown("ms"), Measure.unknown("ms"));
        }
    }

    public record GcInfo(long count, long oldCount, long pauseMsTotal, Measure pauseMsLast60s) {}

    public record ErrorCounters(long events, long units, long lossUnits) {}
}
