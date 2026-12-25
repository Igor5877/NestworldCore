package net.nestworld.inspector.sdk.world;

import java.util.List;

/**
 * One page of a load-map answer.
 *
 * @param revision        revision of the map data of this dimension/layer (pass as sinceRevision for deltas)
 * @param delta           true when only cells changed since the requested revision are included
 * @param precision       e.g. "±0.05 ms" or "exact count"
 * @param attribution     how values were attributed (e.g. "per-chunk measurement; unattributed work per region")
 * @param complete        false when the server cut the answer (budget); nextCursor continues it
 * @param removedRegions  region ids whose outline is gone (split/merge) since sinceRevision
 */
public record MapPage(String dimension, MapLayer layer, int zoom, int intervalSeconds, long revision, boolean delta, String unit,
                      String precision, String attribution, List<MapCell> cells, List<RegionOutline> regions, List<Integer> removedRegions,
                      String nextCursor, boolean complete) {
    public MapPage {
        cells = List.copyOf(cells);
        regions = List.copyOf(regions);
        removedRegions = List.copyOf(removedRegions);
    }
}
