package net.nestworld.inspector.gui.logic;

/** Where the map looks and how large a block is on it. North is up, so Z grows downwards. */
public final class View {
    /** Blocks (inclusive) to ask the server for, at the zoom that goes with the scale. */
    public record Area(int minX, int minZ, int maxX, int maxZ, int zoom) {}

    private static final double[] SCALES = {1 / 16., 1 / 8., 1 / 4., 1 / 2., 1, 2, 4};
    /** The server refuses a larger area, and more cells than this are too small to tell apart. */
    static final long MOST_CHUNKS = 1_048_576, MOST_CELLS = 5000;
    private static final int LEAST_CELL = 6, SNAP = 8, EDGE = 30_000_000;
    private double x, z;
    private int scale = 2, w = 1, h = 1;

    public void size(int width, int height) {
        w = Math.max(1, width);
        h = Math.max(1, height);
        while (scale < SCALES.length - 1 && !allowed(scale)) scale++;
    }

    public double perBlock() { return SCALES[scale]; }
    public double x() { return x; }
    public double z() { return z; }

    public void to(double blockX, double blockZ) {
        x = Math.max(-EDGE, Math.min(EDGE, blockX));
        z = Math.max(-EDGE, Math.min(EDGE, blockZ));
    }

    /** One chunk 16 pixels large: near enough to recognise a place. */
    public void near() { scale = 4; }

    /** Moves the ground by so many pixels. */
    public void drag(double dx, double dz) { to(x - dx / perBlock(), z - dz / perBlock()); }

    public boolean canZoom(int by) { return scale + by >= 0 && scale + by < SCALES.length && allowed(scale + by); }

    /** One step nearer or farther; the block under pixel (px, pz) stays where it is. */
    public boolean zoom(int by, double px, double pz) {
        if (!canZoom(by)) return false;
        double bx = x + (px - w / 2.) / perBlock(), bz = z + (pz - h / 2.) / perBlock();
        scale += by;
        to(bx - (px - w / 2.) / perBlock(), bz - (pz - h / 2.) / perBlock());
        return true;
    }

    /** Shows all of these blocks, as large as they fit. */
    public void fit(int minX, int minZ, int maxX, int maxZ) {
        to((minX + maxX + 1) / 2., (minZ + maxZ + 1) / 2.);
        int s = SCALES.length - 1;
        while (s > 0 && ((maxX - minX + 1.) * SCALES[s] > w * .9 || (maxZ - minZ + 1.) * SCALES[s] > h * .9)) s--;
        while (s < SCALES.length - 1 && !allowed(s)) s++;
        scale = s;
    }

    private double left(double k) { return x - w / 2. / k; }
    private double upper(double k) { return z - h / 2. / k; }

    /** Pixel of the west (north) side of a block. */
    public int px(double blockX) { return (int) Math.round(Math.max(-1e6, Math.min(1e6, (blockX - left(perBlock())) * perBlock()))); }
    public int pz(double blockZ) { return (int) Math.round(Math.max(-1e6, Math.min(1e6, (blockZ - upper(perBlock())) * perBlock()))); }
    public int blockX(double px) { return (int) Math.floor(left(perBlock()) + px / perBlock()); }
    public int blockZ(double pz) { return (int) Math.floor(upper(perBlock()) + pz / perBlock()); }

    /** How many chunks one cell joins (2^zoom per side), so that cells stay large enough to see and to hit. */
    public int cellZoom() { return cellZoom(scale); }

    private int cellZoom(int s) {
        for (int k = 0; k < 6; k++) {
            double cell = 16 * SCALES[s] * (1 << k);
            if (cell >= LEAST_CELL && w / cell * (h / cell) <= MOST_CELLS) return k;
        }
        return 6;
    }

    private boolean allowed(int s) { return chunks(area(s, 1)) <= MOST_CHUNKS; }

    private static long chunks(Area a) { return (long) ((a.maxX - a.minX + 1) / 16) * ((a.maxZ - a.minZ + 1) / 16); }

    /** What is visible, widened to a coarse grid so that a small move needs no new request. */
    public Area area() {
        Area a = area(scale, SNAP);
        return chunks(a) <= MOST_CHUNKS ? a : area(scale, 1);
    }

    private Area area(int s, int snap) {
        int zoom = cellZoom(s), side = (16 << zoom) * snap;
        double k = SCALES[s];
        int ax = Math.floorDiv((int) Math.floor(left(k)), side), az = Math.floorDiv((int) Math.floor(upper(k)), side);
        int bx = Math.floorDiv((int) Math.floor(left(k) + w / k), side), bz = Math.floorDiv((int) Math.floor(upper(k) + h / k), side);
        return new Area(ax * side, az * side, bx * side + side - 1, bz * side + side - 1, zoom);
    }
}
