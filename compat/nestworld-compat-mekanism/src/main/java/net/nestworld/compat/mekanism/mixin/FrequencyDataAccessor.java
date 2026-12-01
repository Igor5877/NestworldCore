package net.nestworld.compat.mekanism.mixin;

import mekanism.common.lib.frequency.Frequency;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** MEK-COST-001 verify mode: read FrequencyData.selectedFrequency (private nested class). */
@Mixin(targets = "mekanism.common.lib.frequency.TileComponentFrequency$FrequencyData", remap = false)
public interface FrequencyDataAccessor {
    @Accessor("selectedFrequency")
    Frequency nestworld$selected();
}
