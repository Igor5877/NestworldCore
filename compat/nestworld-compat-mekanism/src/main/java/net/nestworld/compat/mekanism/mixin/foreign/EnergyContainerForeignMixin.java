package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.math.BigInteger;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.IContentsListener;
import mekanism.api.math.FloatingLong;
import mekanism.common.capabilities.energy.BasicEnergyContainer;
import net.minecraft.nbt.CompoundTag;
import net.nestworld.compat.mekanism.foreign.ForeignContainer;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** MEK-FOREIGN-THREAD-001 detector + ledger (energy). Units: FloatingLong value * 10 000 + decimal. */
@Mixin(value = BasicEnergyContainer.class, remap = false)
public abstract class EnergyContainerForeignMixin implements ForeignContainer {
    @Shadow @Final private IContentsListener listener;
    @Shadow private FloatingLong stored;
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

    @Unique
    private static BigInteger nestworld$u(FloatingLong f) {
        return f == null ? BigInteger.ZERO : BigInteger.valueOf(f.getValue()).multiply(BigInteger.valueOf(10000)).add(BigInteger.valueOf(f.getDecimal()));
    }

    @Override public Object nestworld$listener() { return listener; }
    @Override public Thread nestworld$busy() { return nestworld$busy; }
    @Override public void nestworld$busy(Thread t) { nestworld$busy = t; }
    @Override public BigInteger nestworld$expected() { return nestworld$expected; }
    @Override public void nestworld$expected(BigInteger v) { nestworld$expected = v; }
    @Override public String nestworld$kind() { return "energy"; }
    @Override public BigInteger nestworld$amount() { return nestworld$u(stored); }

    @WrapMethod(method = "insert(Lmekanism/api/math/FloatingLong;Lmekanism/api/Action;Lmekanism/api/AutomationType;)Lmekanism/api/math/FloatingLong;")
    private FloatingLong nestworld$insert(FloatingLong amount, Action action, AutomationType type, Operation<FloatingLong> original) {
        FloatingLong in = amount.copy();
        FloatingLong r = ForeignGuard.mutate(this, "energy", listener, () -> original.call(amount, action, type),
                action.execute() ? (rem, before) -> nestworld$u(in).subtract(nestworld$u(rem)) : null);
        if (ForeignGuard.TEST_LOSE_ONE && action.execute() && r.smallerThan(in) && ForeignGuard.LOSE_DONE.putIfAbsent("energy", new java.util.concurrent.atomic.AtomicBoolean(true)) == null) {
            ForeignGuard.suppress(() -> { if (((BasicEnergyContainer) (Object) this).extract(FloatingLong.ONE, Action.EXECUTE, AutomationType.INTERNAL).isZero()) ForeignGuard.LOSE_DONE.remove("energy"); });
        }
        return r;
    }

    @WrapMethod(method = "extract(Lmekanism/api/math/FloatingLong;Lmekanism/api/Action;Lmekanism/api/AutomationType;)Lmekanism/api/math/FloatingLong;")
    private FloatingLong nestworld$extract(FloatingLong amount, Action action, AutomationType type, Operation<FloatingLong> original) {
        return ForeignGuard.mutate(this, "energy", listener, () -> original.call(amount, action, type),
                action.execute() ? (ret, before) -> nestworld$u(ret).negate() : null);
    }

    @WrapMethod(method = "setEnergy(Lmekanism/api/math/FloatingLong;)V")
    private void nestworld$setEnergy(FloatingLong energy, Operation<Void> original) {
        ForeignGuard.mutate(this, "energy", listener, () -> { original.call(energy); return null; },
                (v, before) -> nestworld$u(energy).subtract(before));
    }

    @WrapMethod(method = "deserializeNBT(Lnet/minecraft/nbt/CompoundTag;)V")
    private void nestworld$load(CompoundTag tag, Operation<Void> original) {
        original.call(tag);
        ForeignGuard.rebase(this, nestworld$amount());
    }
}
