package net.nestworld.inspector.sdk.world;

import net.nestworld.inspector.sdk.model.PageRequest;

/**
 * Task-manager query (INS-034).
 *
 * @param filter null = all; else tasks whose owner/executor/type id contains it
 * @param sort   DURATION, QUEUED, CPU, ID
 */
public record TaskQuery(View view, String filter, Sort sort, PageRequest page) {
    public enum View { TASKS, EXECUTORS, REGIONS, GROUPS, NETWORKS }

    public enum Sort { DURATION, QUEUED, CPU, ID }

    public static TaskQuery all() { return new TaskQuery(View.TASKS, null, Sort.DURATION, PageRequest.first(100)); }
}
