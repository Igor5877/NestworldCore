package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * Context query for the block under the crosshair (Core v2 {@code lookAt}). The server validates the target.
 *
 * @param hit          false when nothing was hit (reason says why, e.g. not_loaded)
 * @param blockEntity  block-entity type id or null
 * @param ownerKind    REGION, MAIN or UNKNOWN (the thread that ticks it)
 * @param reason       why it runs there (Core near reason name), "unknown" when the server has no source
 * @param pins         pin origins that apply
 */
public record BlockInspection(boolean hit, String dimension, int x, int y, int z, String block, String blockEntity,
                              String ownerKind, int regionId, String thread, String reason, int groupSize, List<String> pins,
                              String missReason) {
    public BlockInspection {
        pins = List.copyOf(pins);
    }
}
