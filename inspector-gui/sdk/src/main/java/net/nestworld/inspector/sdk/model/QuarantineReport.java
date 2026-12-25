package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * Quarantine (INS-010, section {@code core.quarantine}, VIEW_SERVER; positions need VIEW_ALL_MACHINES, error texts
 * VIEW_ADMIN_LOGS). {@code isolationLevel}: what the Core actually isolates (one block-entity ticker). Allowed actions:
 * ids of the action registry (preview first). SDK 0.3.0.
 */
public record QuarantineReport(boolean enabled, int threshold, long windowMillis, String isolationLevel, List<String> actions, int active,
                               int hiddenEntries, List<Entry> entries, List<String> history) {
    public QuarantineReport {
        actions = List.copyOf(actions);
        entries = List.copyOf(entries);
        history = List.copyOf(history);
    }

    /** {@code pos} empty when hidden; {@code lastError} "" unless VIEW_ADMIN_LOGS. */
    public record Entry(int id, String state, String dimension, int[] pos, String type, int failures, long skippedTicks, long sinceMillis,
                        long stateChangedMillis, int region, String reason, String note, String lastError) {}
}
