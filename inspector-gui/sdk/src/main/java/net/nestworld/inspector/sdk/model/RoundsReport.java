package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * Executed / not executed work by reason (INS-009, section {@code core.rounds}, VIEW_SERVER). Categories keep apart:
 * emergency_skip (a mod threw), quarantine, overload_loss, overload_signal (executed late, not a loss), sleep (shadow:
 * never skips), save_pause. Repeated rounds are UNAVAILABLE in production (test probes only). SDK 0.3.0.
 *
 * @param window  key "CLASS/REASON/OUTCOME" → counts within the last {@code windowSeconds}
 */
public record RoundsReport(List<Entry> entries, Map<String, Counts> categories, Map<String, Counts> window, int windowSeconds,
                           Map<String, String> legend, boolean truncated) {
    public RoundsReport {
        entries = List.copyOf(entries);
        categories = Map.copyOf(categories);
        window = Map.copyOf(window);
        legend = Map.copyOf(legend);
    }

    public record Counts(long events, long units) {}

    /** One Core counter key (cumulative since start). */
    public record Entry(String cls, String reason, String outcome, boolean loss, String category, String kind, String dimension, int region,
                        long events, long units) {}
}
