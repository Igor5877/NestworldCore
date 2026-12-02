package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.common.lib.multiblock.MultiblockData;
import net.minecraft.world.level.Level;
import net.nestworld.compat.mekanism.foreign.ForeignOwner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** MEK-FOREIGN-THREAD-001 detector: owner thread of a multiblock's shared containers = the thread ticking its master. */
@Mixin(value = MultiblockData.class, remap = false)
public abstract class MultiblockDataForeignMixin implements ForeignOwner, net.nestworld.compat.mekanism.foreign.ForeignLeafHolder {
    @org.spongepowered.asm.mixin.Unique private final net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf = net.nestworld.compat.mekanism.foreign.FineLocks.newLeaf("multiblock");

    @Override public net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf() { return nestworld$leaf; }

    @Unique private volatile Thread nestworld$ticker;

    @Override public Thread nestworld$ticker() { return nestworld$ticker; }
    @Override public void nestworld$ticker(Thread t) { nestworld$ticker = t; }

    @WrapMethod(method = "tick(Lnet/minecraft/world/level/Level;)Z")
    private boolean nestworld$tick(Level level, Operation<Boolean> original) {
        nestworld$ticker = Thread.currentThread();
        return original.call(level);
    }
}
