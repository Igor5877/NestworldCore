package net.nestworld.inspector.sdk.world;

import java.util.List;
import net.nestworld.inspector.sdk.model.Measure;

/**
 * One map cell (a chunk at zoom 0, an aggregate above).
 *
 * @param status       LOADED, PARTLY_LOADED, NOT_LOADED (never loaded for the map), HIDDEN (not allowed for this user — no
 *                     terrain, no objects), UNKNOWN
 * @param regionId     region of the cell; {@link #MIXED} when the cell spans several regions; NONE when none
 * @param value        the layer value with unit; unknown when not measured (NEVER a share of the region's time split
 *                     evenly over its chunks)
 * @param machines     machines in the cell (-1 unknown/hidden)
 * @param entities     active entities (-1 unknown/hidden)
 * @param objects      up to a few object refs for jumping map → object (only allowed ones)
 */
public record MapCell(int cellX, int cellZ, int zoom, int chunks, int loadedChunks, Status status, int regionId, Measure value,
                      int machines, int entities, List<WorldObjectRef> objects) {
    public enum Status { LOADED, PARTLY_LOADED, NOT_LOADED, HIDDEN, UNKNOWN }

    public static final int MIXED = Integer.MIN_VALUE + 1;

    public MapCell {
        objects = List.copyOf(objects);
    }
}
