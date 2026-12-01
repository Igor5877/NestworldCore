package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** AE2-NETDIAG-001: which ME chest accepted a player terminal insert. Observation only. */
@Mixin(targets = "appeng.blockentity.storage.ChestBlockEntity$ChestMonitorHandler", remap = false)
public abstract class ChestMonitorHandlerDiagMixin {
    @Inject(method = "insert", at = @At("RETURN"))
    private void nw$diagInsert(AEKey what, long amount, Actionable mode, IActionSource source, CallbackInfoReturnable<Long> cir) {
        if (mode == Actionable.MODULATE) DiagJournal.accepted(this, cir.getReturnValueJ());
    }
}
