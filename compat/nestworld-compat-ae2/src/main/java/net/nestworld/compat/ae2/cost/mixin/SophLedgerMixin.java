package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.item.ItemStack;
import net.nestworld.compat.ae2.glue.SophLedger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** PINNED-REGION-WRITE ledger (flag sophLedger, rig only): see {@link SophLedger}. */
@Mixin(targets = "net.p3pp3rf1y.sophisticatedcore.inventory.InventoryHandler", remap = false, priority = 100)
public abstract class SophLedgerMixin implements SophLedger.Counted {

    @Unique
    public long nw$storedCount() {
        var h = (net.minecraftforge.items.IItemHandler) (Object) this;
        long s = 0;
        int n = h.getSlots();
        for (int i = 0; i < n; i++) s += h.getStackInSlot(i).getCount();
        return s;
    }

    @WrapMethod(method = "insertItem(ILnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nw$sl0(int slot, ItemStack stack, boolean sim, Operation<ItemStack> op) {
        SophLedger.Rec r = sim ? null : SophLedger.enter(this);
        try {
            if (r != null && SophLedger.TEST_LOSE_ONE && stack.getCount() >= 2
                    && SophLedger.TEST_DONE.compareAndSet(false, true)) {
                ItemStack less = stack.copy(); less.shrink(1);
                ItemStack rem = op.call(slot, less, sim);
                if (rem.isEmpty()) { SophLedger.testLost(); r.claimed.addAndGet(stack.getCount()); return ItemStack.EMPTY; }
                r.claimed.addAndGet(less.getCount() - rem.getCount());
                return rem;
            }
            int in = stack.getCount();
            ItemStack rem = op.call(slot, stack, sim);
            if (r != null) r.claimed.addAndGet(in - rem.getCount());
            return rem;
        } finally { if (!sim) SophLedger.exit(this); }
    }

    @WrapMethod(method = "insertItem(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nw$sl1(ItemStack stack, boolean sim, Operation<ItemStack> op) {
        SophLedger.Rec r = sim ? null : SophLedger.enter(this);
        try {
            if (r != null && SophLedger.TEST_LOSE_ONE && stack.getCount() >= 2 && SophLedger.TEST_DONE.compareAndSet(false, true)) {
                ItemStack less = stack.copy(); less.shrink(1);
                ItemStack rem = op.call(less, sim);
                if (rem.isEmpty()) { SophLedger.testLost(); r.claimed.addAndGet(stack.getCount()); return ItemStack.EMPTY; }
                r.claimed.addAndGet(less.getCount() - rem.getCount());
                return rem;
            }
            int in = stack.getCount();
            ItemStack rem = op.call(stack, sim);
            if (r != null) r.claimed.addAndGet(in - rem.getCount());
            return rem;
        } finally { if (!sim) SophLedger.exit(this); }
    }

    @WrapMethod(method = "extractItem(IIZ)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nw$sl2(int slot, int amount, boolean sim, Operation<ItemStack> op) {
        SophLedger.Rec r = sim ? null : SophLedger.enter(this);
        try {
            ItemStack out = op.call(slot, amount, sim);
            if (r != null) r.claimed.addAndGet(-out.getCount());
            return out;
        } finally { if (!sim) SophLedger.exit(this); }
    }

    @WrapMethod(method = "extractItem(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nw$sl3(ItemStack stack, boolean sim, Operation<ItemStack> op) {
        SophLedger.Rec r = sim ? null : SophLedger.enter(this);
        try {
            ItemStack out = op.call(stack, sim);
            if (r != null) r.claimed.addAndGet(-out.getCount());
            return out;
        } finally { if (!sim) SophLedger.exit(this); }
    }

    @WrapMethod(method = "setStackInSlot(ILnet/minecraft/world/item/ItemStack;)V")
    private void nw$sl4(int slot, ItemStack stack, Operation<Void> op) {
        SophLedger.Rec r = SophLedger.enter(this);
        try {
            long b = r != null ? ((net.minecraftforge.items.IItemHandler) (Object) this).getStackInSlot(slot).getCount() : 0;
            op.call(slot, stack);
            if (r != null) r.claimed.addAndGet(((net.minecraftforge.items.IItemHandler) (Object) this).getStackInSlot(slot).getCount() - b);
        } finally { SophLedger.exit(this); }
    }

    @WrapMethod(method = "setSlotStack(ILnet/minecraft/world/item/ItemStack;)V")
    private void nw$sl5(int slot, ItemStack stack, Operation<Void> op) {
        SophLedger.Rec r = SophLedger.enter(this);
        try {
            long b = r != null ? ((net.minecraftforge.items.IItemHandler) (Object) this).getStackInSlot(slot).getCount() : 0;
            op.call(slot, stack);
            if (r != null) r.claimed.addAndGet(((net.minecraftforge.items.IItemHandler) (Object) this).getStackInSlot(slot).getCount() - b);
        } finally { SophLedger.exit(this); }
    }
}
