package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;


/** MEK-FOREIGN-THREAD-001 path 2: capability access into a Mekanism tile or transmitter (any caller, any thread) under the guard. */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(value = mekanism.common.capabilities.proxy.ProxyStrictEnergyHandler.class, remap = false)
public abstract class ProxyEnergyForeignMixin {
    @WrapMethod(method = "setEnergy(ILmekanism/api/math/FloatingLong;)V")
    private void nestworld$w1(int i, mekanism.api.math.FloatingLong e, Operation<Void> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { original.call(i, e); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "insertEnergy(ILmekanism/api/math/FloatingLong;Lmekanism/api/Action;)Lmekanism/api/math/FloatingLong;")
    private mekanism.api.math.FloatingLong nestworld$w2(int i, mekanism.api.math.FloatingLong e, mekanism.api.Action a, Operation<mekanism.api.math.FloatingLong> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(i, e, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractEnergy(ILmekanism/api/math/FloatingLong;Lmekanism/api/Action;)Lmekanism/api/math/FloatingLong;")
    private mekanism.api.math.FloatingLong nestworld$w3(int i, mekanism.api.math.FloatingLong e, mekanism.api.Action a, Operation<mekanism.api.math.FloatingLong> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(i, e, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "insertEnergy(Lmekanism/api/math/FloatingLong;Lmekanism/api/Action;)Lmekanism/api/math/FloatingLong;")
    private mekanism.api.math.FloatingLong nestworld$w4(mekanism.api.math.FloatingLong e, mekanism.api.Action a, Operation<mekanism.api.math.FloatingLong> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(e, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractEnergy(Lmekanism/api/math/FloatingLong;Lmekanism/api/Action;)Lmekanism/api/math/FloatingLong;")
    private mekanism.api.math.FloatingLong nestworld$w5(mekanism.api.math.FloatingLong e, mekanism.api.Action a, Operation<mekanism.api.math.FloatingLong> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(e, a); } finally { ForeignGuard.exit(t); }
    }

}
