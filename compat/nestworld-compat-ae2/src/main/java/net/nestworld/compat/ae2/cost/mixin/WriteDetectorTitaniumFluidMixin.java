package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.WriteDetector;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 WRITE-DETECTOR (flag writeDetector, rig only): mutators of com.hrznstudio.titanium.component.fluid.FluidTankComponent. Low priority = applied first = innermost
 *  wrapper, so guard locks taken by the ChestGuard wrappers are already held when the write is classified. */
@Mixin(targets = "com.hrznstudio.titanium.component.fluid.FluidTankComponent", priority = 100, remap = false)
public abstract class WriteDetectorTitaniumFluidMixin {

    @WrapMethod(method = "fill(Lnet/minecraftforge/fluids/FluidStack;Lnet/minecraftforge/fluids/capability/IFluidHandler$FluidAction;)I")
    private int nw$wd0(net.minecraftforge.fluids.FluidStack a0, net.minecraftforge.fluids.capability.IFluidHandler.FluidAction a1, Operation<Integer> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "drain(Lnet/minecraftforge/fluids/FluidStack;Lnet/minecraftforge/fluids/capability/IFluidHandler$FluidAction;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nw$wd1(net.minecraftforge.fluids.FluidStack a0, net.minecraftforge.fluids.capability.IFluidHandler.FluidAction a1, Operation<net.minecraftforge.fluids.FluidStack> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "drain(ILnet/minecraftforge/fluids/capability/IFluidHandler$FluidAction;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nw$wd2(int a0, net.minecraftforge.fluids.capability.IFluidHandler.FluidAction a1, Operation<net.minecraftforge.fluids.FluidStack> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "fillForced(Lnet/minecraftforge/fluids/FluidStack;Lnet/minecraftforge/fluids/capability/IFluidHandler$FluidAction;)I")
    private int nw$wd3(net.minecraftforge.fluids.FluidStack a0, net.minecraftforge.fluids.capability.IFluidHandler.FluidAction a1, Operation<Integer> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "drainForced(Lnet/minecraftforge/fluids/FluidStack;Lnet/minecraftforge/fluids/capability/IFluidHandler$FluidAction;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nw$wd4(net.minecraftforge.fluids.FluidStack a0, net.minecraftforge.fluids.capability.IFluidHandler.FluidAction a1, Operation<net.minecraftforge.fluids.FluidStack> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "drainForced(ILnet/minecraftforge/fluids/capability/IFluidHandler$FluidAction;)Lnet/minecraftforge/fluids/FluidStack;")
    private net.minecraftforge.fluids.FluidStack nw$wd5(int a0, net.minecraftforge.fluids.capability.IFluidHandler.FluidAction a1, Operation<net.minecraftforge.fluids.FluidStack> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "setFluidStack(Lnet/minecraftforge/fluids/FluidStack;)V")
    private void nw$wd6(net.minecraftforge.fluids.FluidStack a0, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0); } finally { WriteDetector.end(t); }
    }
}
