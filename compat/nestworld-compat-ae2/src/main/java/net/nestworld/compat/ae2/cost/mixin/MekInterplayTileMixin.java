package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.MekInterplay;
import org.spongepowered.asm.mixin.Mixin;

/** MEK-GUARD interplay census (flag mekInterplayCensus, rig only): transmitter neighbour callbacks (S.read + L1). */
@Mixin(targets = "mekanism.common.tile.transmitter.TileEntityTransmitter", remap = false)
public abstract class MekInterplayTileMixin {
    @WrapMethod(method = "onNeighborTileChange(Lnet/minecraft/core/Direction;)V")
    private void nw$mn0(net.minecraft.core.Direction d, Operation<Void> op) { MekInterplay.entry("TileEntityTransmitter.onNeighborTileChange"); op.call(d); }

    @WrapMethod(method = "onNeighborBlockChange(Lnet/minecraft/core/Direction;)V")
    private void nw$mn1(net.minecraft.core.Direction d, Operation<Void> op) { MekInterplay.entry("TileEntityTransmitter.onNeighborBlockChange"); op.call(d); }
}
