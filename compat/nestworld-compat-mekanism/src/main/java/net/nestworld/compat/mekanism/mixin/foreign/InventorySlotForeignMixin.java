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

/** MEK-FOREIGN-THREAD-001 detector only (items: no ledger). */
@Mixin(value = BasicInventorySlot.class, remap = false)
public abstract class InventorySlotForeignMixin implements ForeignContainer {
    @Shadow @Final private IContentsListener listener;
    @Shadow protected ItemStack current;
    @Unique private volatile Thread nestworld$busy;

    @Override public Thread nestworld$busy() { return nestworld$busy; }
    @Override public void nestworld$busy(Thread t) { nestworld$busy = t; }
    @Override public BigInteger nestworld$expected() { return null; }
    @Override public void nestworld$expected(BigInteger v) { }
    @Override public String nestworld$kind() { return "item"; }
    @Override public BigInteger nestworld$amount() { return BigInteger.valueOf(current == null ? 0 : current.getCount()); }

    @WrapMethod(method = "insertItem(Lnet/minecraft/world/item/ItemStack;Lmekanism/api/Action;Lmekanism/api/AutomationType;)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nestworld$insert(ItemStack stack, Action action, AutomationType type, Operation<ItemStack> original) {
        return ForeignGuard.mutate(this, "item", listener, () -> original.call(stack, action, type), null);
    }

    @WrapMethod(method = "extractItem(ILmekanism/api/Action;Lmekanism/api/AutomationType;)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nestworld$extract(int amount, Action action, AutomationType type, Operation<ItemStack> original) {
        return ForeignGuard.mutate(this, "item", listener, () -> original.call(amount, action, type), null);
    }

    @WrapMethod(method = "setStack(Lnet/minecraft/world/item/ItemStack;)V")
    private void nestworld$setStack(ItemStack stack, Operation<Void> original) {
        ForeignGuard.mutate(this, "item", listener, () -> { original.call(stack); return null; }, null);
    }

    @WrapMethod(method = "setStackSize(ILmekanism/api/Action;)I")
    private int nestworld$setStackSize(int amount, Action action, Operation<Integer> original) {
        return ForeignGuard.mutate(this, "item", listener, () -> original.call(amount, action), null);
    }

    @WrapMethod(method = "growStack(ILmekanism/api/Action;)I")
    private int nestworld$growStack(int amount, Action action, Operation<Integer> original) {
        return ForeignGuard.mutate(this, "item", listener, () -> original.call(amount, action), null);
    }
}
