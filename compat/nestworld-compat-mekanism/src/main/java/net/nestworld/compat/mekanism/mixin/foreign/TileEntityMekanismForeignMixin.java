package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.prefab.TileEntityMultiblock;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import net.nestworld.compat.mekanism.foreign.ForeignOwner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * MEK-FOREIGN-THREAD-001: every Mekanism-family tile tick records its ticking thread (detector owner); a tile that owns
 * capability containers (or is a formed multiblock's master) ticks under the Mekanism guard on every thread.
 */
@Mixin(value = TileEntityMekanism.class, remap = false)
public abstract class TileEntityMekanismForeignMixin implements ForeignOwner, net.nestworld.compat.mekanism.foreign.ForeignLeafHolder {
    @org.spongepowered.asm.mixin.Unique private final net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf = net.nestworld.compat.mekanism.foreign.FineLocks.newLeaf("tile");

    @Override public net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf() { return nestworld$leaf; }

    @Unique private volatile Thread nestworld$ticker;
    /** 0 = not computed, 1 = owns containers, 2 = owns none (containers are created in the constructor and never change) */
    @Unique private byte nestworld$owns;

    @Override public Thread nestworld$ticker() { return nestworld$ticker; }
    @Override public void nestworld$ticker(Thread t) { nestworld$ticker = t; }

    @Unique
    private boolean nestworld$needsGuard() {
        TileEntityMekanism t = (TileEntityMekanism) (Object) this;
        if (t instanceof TileEntityMultiblock<?> m && m.isMaster()) return true;
        if (nestworld$owns == 0) {
            boolean owns = t.hasInventory() || t.canHandleGas() || t.canHandleInfusion() || t.canHandlePigment() || t.canHandleSlurry()
                    || !t.getEnergyContainers(null).isEmpty() || !t.getFluidTanks(null).isEmpty() || !t.getHeatCapacitors(null).isEmpty();
            nestworld$owns = (byte) (owns ? 1 : 2);
        }
        return nestworld$owns == 1;
    }

    @WrapMethod(method = "tickServer(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lmekanism/common/tile/base/TileEntityMekanism;)V")
    private static void nestworld$tick(Level level, BlockPos pos, BlockState state, TileEntityMekanism tile, Operation<Void> original) {
        ((ForeignOwner) tile).nestworld$ticker(Thread.currentThread());
        int t = ForeignGuard.enter(ForeignGuard.P_TILE_TICK, ((TileEntityMekanismForeignMixin) (Object) tile).nestworld$needsGuard());
        try {
            original.call(level, pos, state, tile);
        } finally {
            ForeignGuard.exit(t);
        }
    }
}
