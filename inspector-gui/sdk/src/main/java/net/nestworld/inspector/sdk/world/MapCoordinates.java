package net.nestworld.inspector.sdk.world;

/**
 * World ↔ chunk ↔ map-cell coordinates (INS-024). All conversions use FLOOR division, so negative coordinates work:
 * block x = -1 is chunk -1 (not 0), chunk -1 is cell -1 at any zoom. Coordinates are per dimension: the SDK never
 * converts between dimensions (no automatic Nether 1:8 scaling — a map of the Nether uses Nether block coordinates).
 * <pre>
 *   chunkX = floorDiv(blockX, 16)                 blockMinX(chunk) = chunkX * 16
 *   cellX  = floorDiv(chunkX, chunksPerCell)      chunksPerCell = 2^zoom  (zoom 0 = 1 chunk per cell)
 *   cell covers chunks [cellX*chunksPerCell, cellX*chunksPerCell + chunksPerCell - 1]
 *   map pixel (top-left origin, ppb pixels per block): px = (blockX - originBlockX) * ppb, Z grows downward (south)
 * </pre>
 */
public final class MapCoordinates {
    private MapCoordinates() {}

    public static final int MAX_ZOOM = 6;

    public static int blockToChunk(int block) { return Math.floorDiv(block, 16); }

    public static int chunkMinBlock(int chunk) { return chunk * 16; }

    public static int chunksPerCell(int zoom) {
        if (zoom < 0 || zoom > MAX_ZOOM) throw new IllegalArgumentException("zoom 0.." + MAX_ZOOM);
        return 1 << zoom;
    }

    public static int chunkToCell(int chunk, int zoom) { return Math.floorDiv(chunk, chunksPerCell(zoom)); }

    public static int blockToCell(int block, int zoom) { return chunkToCell(blockToChunk(block), zoom); }

    public static int cellMinChunk(int cell, int zoom) { return cell * chunksPerCell(zoom); }

    /** Map pixel of a block coordinate (one axis). */
    public static double blockToPixel(double block, double originBlock, double pixelsPerBlock) { return (block - originBlock) * pixelsPerBlock; }

    /** Block coordinate under a map pixel (one axis; floor = the block that contains the pixel). */
    public static int pixelToBlock(double pixel, double originBlock, double pixelsPerBlock) {
        return (int) Math.floor(originBlock + pixel / pixelsPerBlock);
    }
}
