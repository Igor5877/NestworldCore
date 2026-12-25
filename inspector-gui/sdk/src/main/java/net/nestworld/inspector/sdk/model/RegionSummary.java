package net.nestworld.inspector.sdk.model;

/**
 * One simulation region (INS-009 "region"), as served by the regions topic.
 * A region border is NEVER an ownership boundary (INS-023).
 *
 * @param id          stable within the dimension while the region exists
 * @param dimension   dimension id
 * @param minChunkX   bounds in chunks, inclusive
 * @param tickMs      ms per tick of this region
 * @param freeRunning true when the region runs on its own clock
 * @param entities    entity count (-1 unknown)
 */
public record RegionSummary(int id, String dimension, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ,
                            Measure tickMs, boolean freeRunning, int entities, Health health) {
    /** "No region" marker (same as the Core's Integer.MIN_VALUE). */
    public static final int NONE = Integer.MIN_VALUE;

    /** Area of the BOUNDS in chunks, not loaded chunks (the default region spans the whole world border). */
    public long chunkCount() { return (long) (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1); }

    public boolean contains(int cx, int cz) { return cx >= minChunkX && cx <= maxChunkX && cz >= minChunkZ && cz <= maxChunkZ; }

    public RegionId regionId() { return new RegionId(dimension, id); }
}
