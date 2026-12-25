package net.nestworld.inspector.sdk.world;

/**
 * Layers of the load map (INS-024). Each layer states its unit; CPU time and wall duration are different layers.
 */
public enum MapLayer {
    /** CPU time measured for work attributed to the chunk, ms per tick over the interval. */
    CPU_TIME("ms/tick"),
    /** Wall-clock duration of the chunk's work (includes waiting), ms per tick. */
    DURATION("ms/tick"),
    MACHINES("count"),
    ENTITIES("count"),
    FORCED("bool"),
    BLOCK_UPDATES("count/s"),
    REDSTONE("count/s"),
    GROUPS("count"),
    CROSS_REGION_DEPS("count"),
    LOAD_STATUS("enum");

    public final String unit;

    MapLayer(String unit) { this.unit = unit; }
}
