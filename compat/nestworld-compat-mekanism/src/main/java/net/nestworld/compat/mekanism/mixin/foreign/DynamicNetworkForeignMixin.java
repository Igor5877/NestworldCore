package net.nestworld.compat.mekanism.mixin.foreign;

import mekanism.common.lib.transmitter.DynamicNetwork;
import net.nestworld.compat.mekanism.foreign.FineLocks;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import net.nestworld.compat.mekanism.foreign.ForeignLeafHolder;
import net.nestworld.compat.mekanism.foreign.ForeignNetworkLock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** MEK-FOREIGN-THREAD-001 fine mode: per network L1 (structure) and the leaf of its buffer containers. */
@Mixin(value = DynamicNetwork.class, remap = false)
public abstract class DynamicNetworkForeignMixin implements ForeignNetworkLock, ForeignLeafHolder {
    @Unique private final FineLocks.Leaf nestworld$l1 = net.nestworld.compat.mekanism.foreign.FineLocks.newLeaf("network");
    @Unique private final FineLocks.Leaf nestworld$leaf = net.nestworld.compat.mekanism.foreign.FineLocks.newLeaf("networkBuffer");

    @Override public FineLocks.Leaf nestworld$l1() { return nestworld$l1; }
    @Override public FineLocks.Leaf nestworld$leaf() { return nestworld$leaf; }
}
