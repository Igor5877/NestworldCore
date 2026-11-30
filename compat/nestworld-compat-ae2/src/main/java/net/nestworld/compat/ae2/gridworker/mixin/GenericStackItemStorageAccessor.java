package net.nestworld.compat.ae2.gridworker.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-UNPIN-001 IFACE-BATCH-LOCK: the interface inventory behind AE2's item-handler wrapper. */
@Mixin(value = appeng.helpers.externalstorage.GenericStackItemStorage.class, remap = false)
public interface GenericStackItemStorageAccessor {
    @Accessor("inv")
    appeng.api.behaviors.GenericInternalInventory nw$inv();
}
