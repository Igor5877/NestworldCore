package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.storage.MEStorage;
import appeng.me.storage.DelegatingMEInventory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** LIST-MEMO: the delegate a handler lists from. */
@Mixin(value = DelegatingMEInventory.class, remap = false)
public interface DelegatingMEInventoryListMemoAccessor {
    @Accessor("delegate") MEStorage nw$lmDelegate();
}
