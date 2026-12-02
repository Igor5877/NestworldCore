package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.math.BigInteger;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.IContentsListener;
import mekanism.api.chemical.BasicChemicalTank;
import mekanism.api.chemical.ChemicalStack;
import net.nestworld.compat.mekanism.foreign.ForeignContainer;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** MEK-FOREIGN-THREAD-001 detector + ledger (chemicals, amount in mB regardless of type). */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(value = BasicChemicalTank.class, remap = false)
public abstract class ChemicalTankForeignMixin implements ForeignContainer {
    @Shadow @Final private IContentsListener listener;
    @Shadow protected ChemicalStack stored;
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
    @Override public String nestworld$kind() { return "chemical"; }
    @Override public BigInteger nestworld$amount() { ChemicalStack s = stored; return BigInteger.valueOf(s == null || s.isEmpty() ? 0 : s.getAmount()); }

    @Unique
    private static long nestworld$amt(ChemicalStack s) { return s == null || s.isEmpty() ? 0 : s.getAmount(); }

    @WrapMethod(method = "insert(Lmekanism/api/chemical/ChemicalStack;Lmekanism/api/Action;Lmekanism/api/AutomationType;)Lmekanism/api/chemical/ChemicalStack;")
    private ChemicalStack nestworld$insert(ChemicalStack stack, Action action, AutomationType type, Operation<ChemicalStack> original) {
        long in = nestworld$amt(stack);
        ChemicalStack r = ForeignGuard.mutate(this, "chemical", listener, () -> original.call(stack, action, type),
                action.execute() ? (rem, before) -> BigInteger.valueOf(in - nestworld$amt(rem)) : null);
        if (ForeignGuard.TEST_LOSE_ONE && action.execute() && in - nestworld$amt(r) > 0 && ForeignGuard.LOSE_DONE.putIfAbsent("chemical", new java.util.concurrent.atomic.AtomicBoolean(true)) == null) {
            ForeignGuard.suppress(() -> { if (((BasicChemicalTank) (Object) this).extract(1, Action.EXECUTE, AutomationType.INTERNAL).isEmpty()) ForeignGuard.LOSE_DONE.remove("chemical"); });
        }
        return r;
    }

    @WrapMethod(method = "extract(JLmekanism/api/Action;Lmekanism/api/AutomationType;)Lmekanism/api/chemical/ChemicalStack;")
    private ChemicalStack nestworld$extract(long amount, Action action, AutomationType type, Operation<ChemicalStack> original) {
        return ForeignGuard.mutate(this, "chemical", listener, () -> original.call(amount, action, type),
                action.execute() ? (ret, before) -> BigInteger.valueOf(-nestworld$amt(ret)) : null);
    }

    @WrapMethod(method = "setStack(Lmekanism/api/chemical/ChemicalStack;)V")
    private void nestworld$setStack(ChemicalStack stack, Operation<Void> original) {
        ForeignGuard.mutate(this, "chemical", listener, () -> { original.call(stack); return null; },
                (v, before) -> BigInteger.valueOf(nestworld$amt(stack)).subtract(before));
    }

    @WrapMethod(method = "setStackUnchecked(Lmekanism/api/chemical/ChemicalStack;)V")
    private void nestworld$setStackUnchecked(ChemicalStack stack, Operation<Void> original) {
        ForeignGuard.mutate(this, "chemical", listener, () -> { original.call(stack); return null; },
                (v, before) -> BigInteger.valueOf(nestworld$amt(stack)).subtract(before));
    }

    @WrapMethod(method = "setStackSize(JLmekanism/api/Action;)J")
    private long nestworld$setStackSize(long amount, Action action, Operation<Long> original) {
        return ForeignGuard.mutate(this, "chemical", listener, () -> original.call(amount, action),
                action.execute() ? (r, before) -> nestworld$amount().subtract(before) : null);
    }

    @WrapMethod(method = "growStack(JLmekanism/api/Action;)J")
    private long nestworld$growStack(long amount, Action action, Operation<Long> original) {
        return ForeignGuard.mutate(this, "chemical", listener, () -> original.call(amount, action),
                action.execute() ? (r, before) -> BigInteger.valueOf(r) : null);
    }
}
