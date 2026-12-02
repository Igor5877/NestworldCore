package net.nestworld.compat.mekanism.mixin.foreign;

import mekanism.api.math.FloatingLong;
import mekanism.common.capabilities.energy.VariableCapacityEnergyContainer;
import mekanism.common.content.network.EnergyNetwork;
import net.nestworld.compat.mekanism.foreign.FineLocks;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import net.nestworld.compat.mekanism.foreign.ForeignLeafHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * MEK-FOREIGN-THREAD-001 fine mode: the energy network emits from a copy of its buffer read under the buffer leaf. Stock
 * passes the live FloatingLong, which a region-thread insert mutates in place (plusEqual) -- a torn or growing value
 * could be sent and then not fully extracted. With the copy: sent <= copy <= stored (only MAIN extracts), so the following
 * extract(sent) always succeeds in full. Single-threaded behaviour is identical (the copy equals the value).
 */
@Mixin(value = EnergyNetwork.class, remap = false)
public abstract class EnergyNetworkForeignMixin {
    @Redirect(method = "onUpdate()V", at = @At(value = "INVOKE",
            target = "Lmekanism/common/capabilities/energy/VariableCapacityEnergyContainer;getEnergy()Lmekanism/api/math/FloatingLong;"))
    private FloatingLong nestworld$snapshot(VariableCapacityEnergyContainer container) {
        if (!ForeignGuard.FINE) return container.getEnergy();
        FineLocks.Leaf leaf = ((ForeignLeafHolder) (Object) this).nestworld$leaf();
        FineLocks.lockLeaf(leaf);
        try {
            return container.getEnergy().copy();
        } finally {
            FineLocks.unlockLeaf(leaf);
        }
    }
}
