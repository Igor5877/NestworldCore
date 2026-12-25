package net.nestworld.inspector.sdk.world;

import java.util.List;
import net.nestworld.inspector.sdk.model.Measure;

/**
 * Current outline and load of one region for the map. Outlines change on split/merge: the page's revision bumps and
 * {@link MapPage#removedRegions()} lists region ids whose old outline must be dropped.
 *
 * @param unattributedMs work of the region that could not be attributed to a chunk (shown separately, never spread)
 * @param topGroups      most expensive group ids (only with the permission; else empty)
 */
public record RegionOutline(int regionId, String dimension, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, Measure tps,
                            Measure mspt, Measure msptP95, Measure queue, Measure lagTicks, Measure unattributedMs, List<String> topGroups) {
    public RegionOutline {
        topGroups = List.copyOf(topGroups);
    }
}
