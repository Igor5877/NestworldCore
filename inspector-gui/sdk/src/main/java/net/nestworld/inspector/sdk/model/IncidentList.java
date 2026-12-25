package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/** Incident records (INS-026, section {@code core.incidents}, VIEW_SERVER): newest first, open ones included. SDK 0.3.0. */
public record IncidentList(List<Summary> incidents, Map<String, Object> status) {
    public IncidentList {
        incidents = List.copyOf(incidents);
        status = Map.copyOf(status);
    }

    /**
     * {@code kind}: HANG, BUDGET, QUEUE, FAILURE, MANUAL. {@code complete} false = cut short (server stopped) with
     * {@code incompleteReason}. {@code repeats}: merged triggers; {@code suppressedBefore}: triggers suppressed by the
     * cooldown / hourly cap since the previous record of that kind.
     */
    public record Summary(String id, String kind, long openedMillis, long closedMillis, boolean open, boolean complete, String incompleteReason,
                          int repeats, long suppressedBefore, long bytes, String headline, boolean jfr) {}
}
