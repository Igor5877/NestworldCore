package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.me.storage.NetworkStorage;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * AE2-NETDIAG-001 (0.9.10): stockBefore / stockAfter of the exact key, read by the thread that runs the outermost
 * MODULATE network insert/extract, only while a journal probe is armed (player terminal op, annihilation drop) and only
 * when that thread already has exclusive access (see {@link DiagJournal#stockSafe}). Observation only, never cancels.
 */
@Mixin(value = NetworkStorage.class, remap = false)
public abstract class NetworkStorageDiagMixin {
    @Inject(method = "insert", at = @At("HEAD"))
    private void nw$diagInsertHead(AEKey what, long amount, Actionable type, IActionSource src, CallbackInfoReturnable<Long> cir) {
        if (type == Actionable.MODULATE) DiagJournal.storageHead(this, what, src);
    }

    @Inject(method = "insert", at = @At("RETURN"))
    private void nw$diagInsertReturn(AEKey what, long amount, Actionable type, IActionSource src, CallbackInfoReturnable<Long> cir) {
        if (type == Actionable.MODULATE) DiagJournal.storageReturn(this, what);
    }

    @Inject(method = "extract", at = @At("HEAD"))
    private void nw$diagExtractHead(AEKey what, long amount, Actionable mode, IActionSource source, CallbackInfoReturnable<Long> cir) {
        if (mode == Actionable.MODULATE) DiagJournal.storageHead(this, what, source);
    }

    @Inject(method = "extract", at = @At("RETURN"))
    private void nw$diagExtractReturn(AEKey what, long amount, Actionable mode, IActionSource source, CallbackInfoReturnable<Long> cir) {
        if (mode == Actionable.MODULATE) DiagJournal.storageReturn(this, what);
    }
}
