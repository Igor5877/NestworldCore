package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * Pins (thread choices) the server reports.
 *
 * @param mods          pinned mod namespaces with their origin (world, config, session, auto, inspector)
 * @param positionPins  number of pinned positions
 */
public record MachinePinState(List<Pin> mods, List<Pin> blockEntityTypes, List<Pin> entityTypes, int positionPins, boolean truncated) {
    public record Pin(String id, String origin, String session, boolean inspectorOwned, String auto) {}

    public MachinePinState {
        mods = List.copyOf(mods);
        blockEntityTypes = List.copyOf(blockEntityTypes);
        entityTypes = List.copyOf(entityTypes);
    }
}
