package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.math.BigInteger;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.IContentsListener;
import mekanism.common.inventory.slot.BasicInventorySlot;
import net.minecraft.world.item.ItemStack;
import net.nestworld.compat.mekanism.foreign.ForeignContainer;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** MEK-FOREIGN-THREAD-001 detector + ledger (items, counted by stack size regardless of item type). */
@Mixin(value = BasicInventorySlot.class, remap = false)
public abstract class InventorySlotForeignMixin implements ForeignContainer {
    @Shadow @Final private IContentsListener listener;
    @Shadow protected ItemStack current;
    @Unique private volatile Thread nestworld$busy;
    @Unique private final net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf = net.nestworld.compat.mekanism.foreign.FineLocks.newLeaf("container");

    @Override public net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf() { return nestworld$leaf; }

    /** fine mode: no callback under a leaf -- the listener notification runs right after the leaf is released, same thread */
    @WrapMethod(method = "onContentsChanged()V")
    private void nestworld$changed(Operation<Void> original) {
        if (net.nestworld.compat.mekanism.foreign.ForeignGuard.FINE && net.nestworld.compat.mekanism.foreign.FineLocks.deferNotification(() -> original.call())) return;
        original.call();
    }

    @Override public Object nestworld$listener() { return listener; }
    @Override public Thread nestworld$busy() { return nestworld$busy; }
    @Override public void nestworld$busy(Thread t) { nestworld$busy = t; }
    @Unique private BigInteger nestworld$expected;
    @Override public BigInteger nestworld$expected() { return nestworld$expected; }
    @Override public void nestworld$expected(BigInteger v) { nestworld$expected = v; }
    @Override public String nestworld$kind() { return "item"; }
    @Override public BigInteger nestworld$amount() { return BigInteger.valueOf(current == null ? 0 : current.getCount()); }

    @WrapMethod(method = "insertItem(Lnet/minecraft/world/item/ItemStack;Lmekanism/api/Action;Lmekanism/api/AutomationType;)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nestworld$insert(ItemStack stack, Action action, AutomationType type, Operation<ItemStack> original) {
        int in = stack == null || stack.isEmpty() ? 0 : stack.getCount();
        ItemStack r = ForeignGuard.mutate(this, "item", listener, () -> original.call(stack, action, type),
                action.execute() ? (rem, before) -> BigInteger.valueOf(in - (rem == null || rem.isEmpty() ? 0 : rem.getCount())) : null);
        if (ForeignGuard.TEST_LOSE_ONE && action.execute() && in - (r == null || r.isEmpty() ? 0 : r.getCount()) > 0
                && ForeignGuard.LOSE_DONE.putIfAbsent("item", new java.util.concurrent.atomic.AtomicBoolean(true)) == null) {
            ForeignGuard.suppress(() -> { if (((BasicInventorySlot) (Object) this).extractItem(1, Action.EXECUTE, AutomationType.INTERNAL).isEmpty()) ForeignGuard.LOSE_DONE.remove("item"); });
        }
        return r;
    }

    @WrapMethod(method = "extractItem(ILmekanism/api/Action;Lmekanism/api/AutomationType;)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nestworld$extract(int amount, Action action, AutomationType type, Operation<ItemStack> original) {
        return ForeignGuard.mutate(this, "item", listener, () -> original.call(amount, action, type),
                action.execute() ? (ret, before) -> BigInteger.valueOf(-(ret == null || ret.isEmpty() ? 0 : ret.getCount())) : null);
    }

    @WrapMethod(method = "setStack(Lnet/minecraft/world/item/ItemStack;)V")
    private void nestworld$setStack(ItemStack stack, Operation<Void> original) {
        ForeignGuard.mutate(this, "item", listener, () -> { original.call(stack); return null; },
                (v, before) -> BigInteger.valueOf(stack == null || stack.isEmpty() ? 0 : stack.getCount()).subtract(before));
    }

    @WrapMethod(method = "setStackSize(ILmekanism/api/Action;)I")
    private int nestworld$setStackSize(int amount, Action action, Operation<Integer> original) {
        return ForeignGuard.mutate(this, "item", listener, () -> original.call(amount, action),
                action.execute() ? (r, before) -> nestworld$amount().subtract(before) : null);
    }

    @WrapMethod(method = "deserializeNBT(Lnet/minecraft/nbt/CompoundTag;)V")
    private void nestworld$load(net.minecraft.nbt.CompoundTag tag, Operation<Void> original) {
        original.call(tag);
        ForeignGuard.rebase(this, nestworld$amount());
    }

    @WrapMethod(method = "growStack(ILmekanism/api/Action;)I")
    private int nestworld$growStack(int amount, Action action, Operation<Integer> original) {
        return ForeignGuard.mutate(this, "item", listener, () -> original.call(amount, action),
                action.execute() ? (r, before) -> BigInteger.valueOf(r) : null);
    }
}
