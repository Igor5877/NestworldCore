package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * Result of settings validate/apply/reset (all-or-nothing).
 *
 * @param operation validate, apply, reset
 * @param ok        true when the whole batch was accepted
 * @param errorCode first failure (server code, e.g. out_of_range, conflict), null when ok
 * @param duplicate true when this was a replay of an already processed requestId (nothing re-applied)
 * @param revision  global revision after the operation
 */
public record SettingsResult(String operation, String scope, String requestId, boolean ok, String errorCode, String detail,
                             boolean duplicate, long revision, List<Item> items) {
    /** Per key: old/effective/pending values; effective = would-be for validate. */
    public record Item(String key, boolean ok, String errorCode, String detail, String oldValue, String requested,
                       String effective, String pending, long revision, boolean requiresRestart) {}

    public SettingsResult {
        items = List.copyOf(items);
    }
}
