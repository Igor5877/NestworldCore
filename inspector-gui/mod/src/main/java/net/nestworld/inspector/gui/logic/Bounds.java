package net.nestworld.inspector.gui.logic;

import net.nestworld.inspector.sdk.model.RegionSummary;
import net.nestworld.inspector.sdk.world.RegionOutline;

/**
 * The sides of a region in chunks, inclusive. Where the world is split only in the middle, the outer regions reach the
 * border of the world: a middle or a size counted from there would be a number without a meaning.
 */
public record Bounds(int minX, int minZ, int maxX, int maxZ) {
    /** 1.6 million blocks from the middle of the world: nobody splits regions out there. */
    private static final int FAR = 100_000, CUT = 32;

    public static Bounds of(RegionSummary r) { return new Bounds(r.minChunkX(), r.minChunkZ(), r.maxChunkX(), r.maxChunkZ()); }
    public static Bounds of(RegionOutline r) { return new Bounds(r.minChunkX(), r.minChunkZ(), r.maxChunkX(), r.maxChunkZ()); }

    /** Never split: the region is the whole dimension. */
    public boolean whole() { return minX < -FAR && maxX > FAR && minZ < -FAR && maxZ > FAR; }

    /** At least one side is the border of the world. */
    public boolean open() { return minX < -FAR || maxX > FAR || minZ < -FAR || maxZ > FAR; }

    /** The middle in blocks, or the only border that side has. */
    public String x(Digits num) { return axis(minX, maxX, num); }
    public String z(Digits num) { return axis(minZ, maxZ, num); }

    /** How a whole number is written; an own interface keeps this class free of the panel's texts. */
    public interface Digits { String whole(long v); }

    private static String axis(int min, int max, Digits num) {
        boolean low = min < -FAR, high = max > FAR;
        if (low && high) return "∞";
        if (low) return "< " + num.whole((max + 1) * 16L);
        if (high) return "≥ " + num.whole(min * 16L);
        return num.whole((min + max + 1) * 8L);
    }

    /** What a map can show: an open side ends a little past the side the region does have. */
    public Bounds near() {
        int x0 = minX < -FAR ? (maxX > FAR ? -CUT : maxX - CUT) : minX, x1 = maxX > FAR ? (minX < -FAR ? CUT : minX + CUT) : maxX;
        int z0 = minZ < -FAR ? (maxZ > FAR ? -CUT : maxZ - CUT) : minZ, z1 = maxZ > FAR ? (minZ < -FAR ? CUT : minZ + CUT) : maxZ;
        return new Bounds(x0, z0, x1, z1);
    }

    public int middleX() { return (minX + maxX + 1) * 8; }
    public int middleZ() { return (minZ + maxZ + 1) * 8; }
}
