package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * Logical sleep (INS-010, section {@code core.sleep}). The Core's sleep layer is SHADOW only: it records what WOULD be
 * skipped and never skips. {@code availability} is UNAVAILABLE when the layer is not in the server's Core build,
 * DISABLED when it is off. SDK 0.3.0.
 */
public record SleepReport(Availability availability, String reason, String mode, String nextTick, List<TypeInfo> types) {
    public SleepReport {
        types = List.copyOf(types);
    }

    /**
     * One contracted block-entity type. {@code reasonSleepImpossible} = why the contract is disabled (null when enabled);
     * {@code mismatches} = shadow violations + predicted wake misses; {@code savingUpperBoundMs} = time of ticks predicted
     * idle minus prediction cost (cumulative, an upper bound).
     */
    public record TypeInfo(String type, boolean enabled, String reasonSleepImpossible, String adapter, List<String> wakeSources,
                           Map<String, Long> wakeEvents, long ticks, long skippedEmptyCallsIfReal, long mismatches, Measure savingUpperBoundMs,
                           Map<String, Object> raw) {
        public TypeInfo {
            wakeSources = List.copyOf(wakeSources);
            wakeEvents = Map.copyOf(wakeEvents);
            raw = Map.copyOf(raw);
        }
    }
}
