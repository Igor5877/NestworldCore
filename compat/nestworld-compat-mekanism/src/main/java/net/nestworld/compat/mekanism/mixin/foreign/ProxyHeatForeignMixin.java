package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;


/** MEK-FOREIGN-THREAD-001 path 2: capability access into a Mekanism tile or transmitter (any caller, any thread) under the guard. */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(value = mekanism.common.capabilities.proxy.ProxyHeatHandler.class, remap = false)
public abstract class ProxyHeatForeignMixin {
    @WrapMethod(method = "handleHeat(ID)V")
    private void nestworld$w21(int i, double h, Operation<Void> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { original.call(i, h); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "handleHeat(D)V")
    private void nestworld$w22(double h, Operation<Void> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { original.call(h); } finally { ForeignGuard.exit(t); }
    }

}
