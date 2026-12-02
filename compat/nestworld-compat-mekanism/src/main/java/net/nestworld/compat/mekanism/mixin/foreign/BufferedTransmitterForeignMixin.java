package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.common.content.network.transmitter.BufferedTransmitter;
import net.minecraft.core.Direction;
import net.nestworld.compat.mekanism.foreign.FineLocks;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;

/**
 * MEK-FOREIGN-THREAD-001 fine mode: the merge of two incompatible-capable networks (tubes / pipes) touches two networks
 * and the registry network set; outside S.write it is deferred to the next registry WRITE section (MAIN, ≤ 1 tick),
 * where it is re-evaluated from the then-current state (stock code, same checks).
 */
@Mixin(value = BufferedTransmitter.class, remap = false)
public abstract class BufferedTransmitterForeignMixin {
    @WrapMethod(method = "recheckConnectionPrechecked(Lnet/minecraft/core/Direction;)V")
    private void nestworld$merge(Direction side, Operation<Void> original) {
        if (!ForeignGuard.FINE || FineLocks.writeHeld()) { original.call(side); return; }
        BufferedTransmitter<?, ?, ?, ?> me = (BufferedTransmitter<?, ?, ?, ?>) (Object) this;
        FineLocks.deferMerge(() -> {
            if (!me.getTransmitterTile().isRemoved() && me.hasTransmitterNetwork()) original.call(side);
        });
    }
}
