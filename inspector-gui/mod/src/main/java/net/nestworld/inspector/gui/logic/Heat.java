package net.nestworld.inspector.gui.logic;

import net.nestworld.inspector.gui.ui.Chart;
import net.nestworld.inspector.sdk.world.MapLayer;

/**
 * How strongly a cell glows: its part of a round maximum, by square root so that a small load stays visible next to a
 * hot spot. The maximum never falls below what is worth a look, else a quiet world would glow too.
 */
public record Heat(double max) {
    public static Heat of(MapLayer layer, double largest) {
        double least = switch (layer) {
            case CPU_TIME, DURATION -> .5;
            case MACHINES, ENTITIES -> 20;
            case BLOCK_UPDATES, REDSTONE -> 50;
            case GROUPS, CROSS_REGION_DEPS -> 4;
            case FORCED, LOAD_STATUS -> 1;
        };
        return new Heat(Chart.nice(Math.max(least, Double.isNaN(largest) ? 0 : largest)));
    }

    public double at(double v) { return v > 0 ? Math.min(1, Math.sqrt(v / max)) : 0; }
}
