package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.math.BigInteger;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.IContentsListener;
import mekanism.common.capabilities.fluid.BasicFluidTank;
import net.minecraft.nbt.CompoundTag;
import net.minecraftforge.fluids.FluidStack;
import net.nestworld.compat.mekanism.foreign.ForeignContainer;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** MEK-FOREIGN-THREAD-001 detector + ledger (fluids, mB). */
@Mixin(value = BasicFluidTank.class, remap = false)
public abstract class FluidTankForeignMixin implements ForeignContainer {
    @Shadow @Final private IContentsListener listener;
    @Shadow protected FluidStack stored;
    @Unique private volatile Thread nestworld$busy;
    @Unique private final net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf = net.nestworld.compat.mekanism.foreign.FineLocks.newLeaf("container");

    @Override public net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf() { return nestworld$leaf; }

    /** fine mode: no callback under a leaf -- the listener notification runs right after the leaf is released, same thread */
    @WrapMethod(method = "onContentsChanged()V")
    private void nestworld$changed(Operation<Void> original) {
        if (net.nestworld.compat.mekanism.foreign.ForeignGuard.FINE && net.nestworld.compat.mekanism.foreign.FineLocks.deferNotification(() -> original.call())) return;
        original.call();
    }
    @Unique private BigInteger nestworld$expected;

    @Override public Object nestworld$listener() { return listener; }
    @Override public Thread nestworld$busy() { return nestworld$busy; }
    @Override public void nestworld$busy(Thread t) { nestworld$busy = t; }
    @Override public BigInteger nestworld$expected() { return nestworld$expected; }
    @Override public void nestworld$expected(BigInteger v) { nestworld$expected = v; }
    @Override public String nestworld$kind() { return "fluid"; }
    @Override public BigInteger nestworld$amount() { FluidStack s = stored; return BigInteger.valueOf(s == null || s.isEmpty() ? 0 : s.getAmount()); }

    @Unique
    private static int nestworld$amt(FluidStack s) { return s == null || s.isEmpty() ? 0 : s.getAmount(); }

    @WrapMethod(method = "insert(Lnet/minecraftforge/fluids/FluidStack;Lmekanism/api/Action;Lmekanism/api/AutomationType;)Lnet/minecraftforge/fluids/FluidStack;")
    private FluidStack nestworld$insert(FluidStack stack, Action action, AutomationType type, Operation<FluidStack> original) {
        int in = nestworld$amt(stack);
        FluidStack r = ForeignGuard.mutate(this, "fluid", listener, () -> original.call(stack, action, type),
                action.execute() ? (rem, before) -> BigInteger.valueOf(in - nestworld$amt(rem)) : null);
        if (ForeignGuard.TEST_LOSE_ONE && action.execute() && in - nestworld$amt(r) > 0 && ForeignGuard.LOSE_DONE.putIfAbsent("fluid", new java.util.concurrent.atomic.AtomicBoolean(true)) == null) {
            ForeignGuard.suppress(() -> { if (((BasicFluidTank) (Object) this).extract(1, Action.EXECUTE, AutomationType.INTERNAL).isEmpty()) ForeignGuard.LOSE_DONE.remove("fluid"); });
        }
        return r;
    }

    @WrapMethod(method = "extract(ILmekanism/api/Action;Lmekanism/api/AutomationType;)Lnet/minecraftforge/fluids/FluidStack;")
    private FluidStack nestworld$extract(int amount, Action action, AutomationType type, Operation<FluidStack> original) {
        return ForeignGuard.mutate(this, "fluid", listener, () -> original.call(amount, action, type),
                action.execute() ? (ret, before) -> BigInteger.valueOf(-nestworld$amt(ret)) : null);
    }

    @WrapMethod(method = "setStack(Lnet/minecraftforge/fluids/FluidStack;)V")
    private void nestworld$setStack(FluidStack stack, Operation<Void> original) {
        ForeignGuard.mutate(this, "fluid", listener, () -> { original.call(stack); return null; },
                (v, before) -> BigInteger.valueOf(nestworld$amt(stack)).subtract(before));
    }

    @WrapMethod(method = "setStackUnchecked(Lnet/minecraftforge/fluids/FluidStack;)V")
    private void nestworld$setStackUnchecked(FluidStack stack, Operation<Void> original) {
        ForeignGuard.mutate(this, "fluid", listener, () -> { original.call(stack); return null; },
                (v, before) -> BigInteger.valueOf(nestworld$amt(stack)).subtract(before));
    }

    @WrapMethod(method = "setStackSize(ILmekanism/api/Action;)I")
    private int nestworld$setStackSize(int amount, Action action, Operation<Integer> original) {
        return ForeignGuard.mutate(this, "fluid", listener, () -> original.call(amount, action),
                action.execute() ? (r, before) -> nestworld$amount().subtract(before) : null);
    }

    @WrapMethod(method = "growStack(ILmekanism/api/Action;)I")
    private int nestworld$growStack(int amount, Action action, Operation<Integer> original) {
        return ForeignGuard.mutate(this, "fluid", listener, () -> original.call(amount, action),
                action.execute() ? (r, before) -> BigInteger.valueOf(r) : null);
    }

    @WrapMethod(method = "deserializeNBT(Lnet/minecraft/nbt/CompoundTag;)V")
    private void nestworld$load(CompoundTag tag, Operation<Void> original) {
        original.call(tag);
        ForeignGuard.rebase(this, nestworld$amount());
    }
}
