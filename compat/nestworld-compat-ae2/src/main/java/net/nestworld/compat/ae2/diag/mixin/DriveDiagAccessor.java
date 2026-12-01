package net.nestworld.compat.ae2.diag.mixin;

import appeng.blockentity.storage.DriveBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001: the drive's own view of its online state (updated only by onMainNodeStateChanged). */
@Mixin(value = DriveBlockEntity.class, remap = false)
public interface DriveDiagAccessor {
    @Accessor("wasOnline")
    boolean nw$diagWasOnline();
}
