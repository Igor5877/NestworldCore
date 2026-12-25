package net.nestworld.inspector.sdk.model;

/**
 * A player as visible to the current user. Position fields are absent (null / NONE) when the user may not see them.
 *
 * @param name     player name
 * @param dimension dimension id, null when hidden
 * @param x        block x (only meaningful when {@code dimension != null})
 * @param regionId simulation region id, {@link RegionSummary#NONE} when none/unknown
 * @param pingMs   -1 unknown
 */
public record PlayerInfo(String name, String dimension, int x, int y, int z, int regionId, int pingMs) {}
