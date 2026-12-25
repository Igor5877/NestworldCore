package net.nestworld.inspector.sdk.model;

import java.util.Map;

/**
 * One part of a stored incident record (INS-026): summary, triggers, before, after, rounds, machines,
 * gcSaveGeneration, diagnostics, raw (VIEW_ADMIN_LOGS; MAIN stacks also need VIEW_EXECUTORS). Plain values. SDK 0.3.0.
 */
public record IncidentPart(String id, String part, Map<String, Object> data) {
    public IncidentPart {
        data = Map.copyOf(data);
    }
}
