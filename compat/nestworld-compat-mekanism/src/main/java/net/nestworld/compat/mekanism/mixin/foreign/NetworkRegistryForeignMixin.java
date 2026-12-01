package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.common.lib.transmitter.TransmitterNetworkRegistry;
import net.minecraftforge.event.TickEvent;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;

/** MEK-FOREIGN-THREAD-001: the whole network tick (all networks, emit into acceptors) under the Mekanism guard. */
@Mixin(value = TransmitterNetworkRegistry.class, remap = false)
public abstract class NetworkRegistryForeignMixin {
    @WrapMethod(method = "onTick(Lnet/minecraftforge/event/TickEvent$ServerTickEvent;)V")
    private void nestworld$onTick(TickEvent.ServerTickEvent event, Operation<Void> original) {
        ForeignGuard.mainThread = Thread.currentThread();
        int t = ForeignGuard.enter(ForeignGuard.P_NET);
        try { original.call(event); } finally { ForeignGuard.exit(t); }
    }
}
