package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.item.ItemStack;
import net.nestworld.compat.ae2.glue.IfaceFlowCensus;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 census (flag ifaceFlowCensus, read-only): items inserted into AE2 interface inventories through the Forge
 *  item handler (pipes / MM ports), real inserts only — compares the gameplay flow of pinned vs model A per tick. */
@Mixin(value = appeng.helpers.externalstorage.GenericStackItemStorage.class, remap = false)
public abstract class IfaceFlowCensusMixin {
    @WrapMethod(method = "insertItem(ILnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private ItemStack nw$flow(int slot, ItemStack stack, boolean simulate, Operation<ItemStack> op) {
        int before = stack.getCount();
        ItemStack r = op.call(slot, stack, simulate);
        if (!simulate) IfaceFlowCensus.insert(before - r.getCount());
        return r;
    }
}
