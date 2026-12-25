package net.nestworld.inspector.sdk.model;

/**
 * Filter + sort + page for region lists.
 *
 * @param dimension null = all dimensions
 * @param minTickMs only regions at least this slow (0 = all)
 * @param sort      TICK_MS, ENTITIES, CHUNKS, ID
 */
public record RegionQuery(String dimension, double minTickMs, Sort sort, SortDirection direction, PageRequest page) {
    public enum Sort { TICK_MS, ENTITIES, CHUNKS, ID }

    public static RegionQuery all() { return new RegionQuery(null, 0, Sort.TICK_MS, SortDirection.DESCENDING, PageRequest.first(100)); }
}
