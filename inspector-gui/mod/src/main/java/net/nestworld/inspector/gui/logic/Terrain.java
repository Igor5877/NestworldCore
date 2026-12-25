package net.nestworld.inspector.gui.logic;

/** Pictures of the ground this client itself has seen; the SDK carries no terrain and the panel asks no server for it. */
public interface Terrain {
    /** Pixels along one side of a picture. */
    int SIZE = 128;

    /**
     * The picture (a key for {@code Canvas.image}) of a square of {@link #SIZE} × {@link #SIZE} pixels with {@code step}
     * blocks per pixel; its north-west corner is block {@code tile * SIZE * step}. Null while nothing of it is known.
     *
     * @param step 1, 2, 4, 8 or 16
     */
    String tile(String dimension, int tileX, int tileZ, int step);
}
