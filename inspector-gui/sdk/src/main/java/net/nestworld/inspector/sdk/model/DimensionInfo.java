package net.nestworld.inspector.sdk.model;

import java.util.Map;

/**
 * Load of one dimension.
 *
 * @param tickMs      ms per tick spent in this dimension
 * @param managed     true when the Core region system manages it
 * @param regions     region count (-1 unknown)
 * @param freeRunning free-running regions (-1 unknown)
 * @param phasesMs    tick phases → ms per tick
 */
public record DimensionInfo(String id, Measure tickMs, int players, int loadedChunks, boolean managed, int regions,
                            int freeRunning, Map<String, Double> phasesMs, Health health) {
    public DimensionInfo {
        phasesMs = Map.copyOf(phasesMs);
    }
}
