package net.nestworld.inspector.sdk.world;

/**
 * A load-map request (INS-024): dimension, visible block area (inclusive), zoom, layer, interval and the revision the
 * client already has (deltas). The answer comes in pages; a newer request for the same view makes older ones stale
 * (the client cancels them). Never loads or generates chunks on the server.
 *
 * @param zoom            0 = one cell per chunk, n = 2^n×2^n chunks per cell (aggregates; detail on request)
 * @param intervalSeconds measurement window (1..600)
 * @param sinceRevision   -1 = full answer; else only cells changed after that revision
 * @param cursor          page cursor, null = first page
 * @param maxCells        page size (1..4096)
 */
public record MapQuery(String dimension, int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ, int zoom, MapLayer layer,
                       int intervalSeconds, long sinceRevision, String cursor, int maxCells) {
    public MapQuery {
        if (dimension == null) throw new IllegalArgumentException("dimension");
        if (maxBlockX < minBlockX || maxBlockZ < minBlockZ) throw new IllegalArgumentException("empty area");
        MapCoordinates.chunksPerCell(zoom);
        if (intervalSeconds < 1 || intervalSeconds > 600) throw new IllegalArgumentException("interval 1..600");
        if (maxCells < 1 || maxCells > 4096) throw new IllegalArgumentException("maxCells 1..4096");
    }

    public static MapQuery of(String dim, int minX, int minZ, int maxX, int maxZ, int zoom, MapLayer layer) {
        return new MapQuery(dim, minX, minZ, maxX, maxZ, zoom, layer, 10, -1, null, 1024);
    }

    public MapQuery next(MapPage p) { return new MapQuery(dimension, minBlockX, minBlockZ, maxBlockX, maxBlockZ, zoom, layer, intervalSeconds, sinceRevision, p.nextCursor(), maxCells); }

    public MapQuery since(long revision) { return new MapQuery(dimension, minBlockX, minBlockZ, maxBlockX, maxBlockZ, zoom, layer, intervalSeconds, revision, null, maxCells); }
}
