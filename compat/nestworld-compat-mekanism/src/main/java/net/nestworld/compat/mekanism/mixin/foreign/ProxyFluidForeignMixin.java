package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;


/** MEK-FOREIGN-THREAD-001 path 2: capability access into a Mekanism tile or transmitter (any caller, any thread) under the guard. */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(value = mekanism.common.capabilities.proxy.ProxyFluidHandler.class, remap = false)
public abstract class ProxyFluidForeignMixin {
    @WrapMethod(method = "setFluidInTank(ILnet/minecraftforge/fluids/FluidStack;)V")
    private void nestworld$w12(int i, net.minecraftforge.fluids.FluidStack s, Operation<Void> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { original.call(i, s); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "insertFluid(ILnet/minecraftforge/fluids/FluidStack;Lmekanism/api/Action;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nestworld$w13(int i, net.minecraftforge.fluids.FluidStack s, mekanism.api.Action a, Operation<net.minecraftforge.fluids.FluidStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(i, s, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractFluid(IILmekanism/api/Action;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nestworld$w14(int i, int n, mekanism.api.Action a, Operation<net.minecraftforge.fluids.FluidStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(i, n, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "insertFluid(Lnet/minecraftforge/fluids/FluidStack;Lmekanism/api/Action;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nestworld$w15(net.minecraftforge.fluids.FluidStack s, mekanism.api.Action a, Operation<net.minecraftforge.fluids.FluidStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(s, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractFluid(ILmekanism/api/Action;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nestworld$w16(int n, mekanism.api.Action a, Operation<net.minecraftforge.fluids.FluidStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(n, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractFluid(Lnet/minecraftforge/fluids/FluidStack;Lmekanism/api/Action;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nestworld$w17(net.minecraftforge.fluids.FluidStack s, mekanism.api.Action a, Operation<net.minecraftforge.fluids.FluidStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(s, a); } finally { ForeignGuard.exit(t); }
    }

}
