package net.nestworld.inspector.sdk.model;

import java.util.Map;

/**
 * Context query for the block under the crosshair (INS-010, section {@code core.block}). The server re-validates the
 * target (ray trace / reach) and never loads a chunk. A player sees only blocks the ownership providers say are theirs;
 * region and executor details are administrator data. {@code diagnosis} is "quarantined: …" (a Core fact) or
 * "cause_unknown" — never invented. SDK 0.3.0.
 */
public record BlockContext(String dimension, boolean hit, int[] pos, boolean visible, String reason, String block, String blockEntity,
                           String diagnosis, String sleep, Map<String, Object> quarantine, Measure chunkMsPerSecond, int regionId, String regionMode,
                           String executor, String executionOwner, String validatedBy) {
    public BlockContext {
        quarantine = Map.copyOf(quarantine);
    }
}
