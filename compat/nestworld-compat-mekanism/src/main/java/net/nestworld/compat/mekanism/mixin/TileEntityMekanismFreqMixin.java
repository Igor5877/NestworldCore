package net.nestworld.compat.mekanism.mixin;

import mekanism.common.lib.frequency.TileComponentFrequency;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.nestworld.compat.mekanism.glue.FreqTick;
import net.nestworld.compat.mekanism.glue.FreqTileFlag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** MEK-COST-001: tracked flag + redirect of the frequency tick in TileEntityMekanism.tickServer (see FreqTick). */
@Mixin(value = TileEntityMekanism.class, remap = false)
public abstract class TileEntityMekanismFreqMixin implements FreqTileFlag {
    /** no initializer on purpose: track(..) runs inside the constructor and must not be overwritten */
    @Unique
    private boolean nestworld$freqTracked;

    @Override
    public boolean nestworld$freqTracked() {
        return nestworld$freqTracked;
    }

    @Override
    public void nestworld$markFreqTracked() {
        nestworld$freqTracked = true;
    }

    @Redirect(method = "tickServer(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lmekanism/common/tile/base/TileEntityMekanism;)V",
            at = @At(value = "INVOKE", target = "Lmekanism/common/lib/frequency/TileComponentFrequency;tickServer()V"))
    private static void nestworld$frequencyTick(TileComponentFrequency component, Level level, BlockPos pos, BlockState state, TileEntityMekanism tile) {
        FreqTick.tick(component, tile);
    }
}
