package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.storage.MEStorage;
import appeng.me.storage.DelegatingMEInventory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001 (0.9.10): the wrapped inventory of a drive watcher / chest handler (read only). */
@Mixin(value = DelegatingMEInventory.class, remap = false)
public interface DelegatingMEInventoryDiagAccessor {
    @Accessor("delegate")
    MEStorage nw$diagDelegate();
}
