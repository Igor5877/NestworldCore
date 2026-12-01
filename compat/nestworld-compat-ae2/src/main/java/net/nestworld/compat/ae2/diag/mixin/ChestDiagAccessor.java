package net.nestworld.compat.ae2.diag.mixin;

import appeng.blockentity.storage.ChestBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001: the ME chest's own view of its online state. */
@Mixin(value = ChestBlockEntity.class, remap = false)
public interface ChestDiagAccessor {
    @Accessor("wasOnline")
    boolean nw$diagWasOnline();
}
