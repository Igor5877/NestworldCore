package net.nestworld.compat.ae2.gridworker.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.IItemHandler;
import net.nestworld.compat.ae2.glue.ChestGuard;
import org.spongepowered.asm.mixin.Mixin;

/**
 * AE2-UNPIN-001 IFACE-BATCH-LOCK (flag {@code ifaceBatchLock}, default OFF; needs interfaceLocalLocks): Forge's
 * {@code insertItemStacked} into an AE2 interface inventory (pipes / MM ports) reads every slot ({@code getStackInSlot}) and
 * then inserts — each call entered the interface's local lock separately. The whole helper call now holds that one lock;
 * the nested guarded calls see it held by the current thread (re-entrant, no second acquisition). Same work, same order;
 * the helper only becomes atomic against the AE2 worker (as it is on a single thread in pinned mode). No other lock is
 * taken or held longer: other inventories reached from inside keep their own per-call guard.
 */
@Mixin(value = net.minecraftforge.items.ItemHandlerHelper.class, remap = false)
public abstract class ItemHandlerBatchLockMixin {
    @WrapMethod(method = "insertItemStacked(Lnet/minecraftforge/items/IItemHandler;Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private static ItemStack nw$batch(IItemHandler inventory, ItemStack stack, boolean simulate, Operation<ItemStack> op) {
        ReentrantLock p = inventory instanceof appeng.helpers.externalstorage.GenericStackItemStorage s
                ? ChestGuard.enterBatch(((GenericStackItemStorageAccessor) s).nw$inv()) : null;
        try {
            return op.call(inventory, stack, simulate);
        } finally {
            ChestGuard.exit(p);
        }
    }
}
