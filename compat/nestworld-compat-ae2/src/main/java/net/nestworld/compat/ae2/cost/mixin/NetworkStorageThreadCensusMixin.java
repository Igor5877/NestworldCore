package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.me.storage.NetworkStorage;
import net.nestworld.compat.ae2.glue.NetworkStorageThreadCensus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** NETWORKSTORAGE-CME-001 diagnostic (flag networkStorageThreadCensus, default off): counts NetworkStorage entries made
 *  off the server thread, attributed to the first non-AE2 caller frame. No behaviour change. */
@Mixin(value = NetworkStorage.class, remap = false)
public abstract class NetworkStorageThreadCensusMixin {
    @Inject(method = "insert", at = @At("HEAD"))
    private void nw$censusInsert(AEKey what, long amount, Actionable mode, IActionSource src, CallbackInfoReturnable<Long> cir) {
        NetworkStorageThreadCensus.enter("insert");
    }

    @Inject(method = "extract", at = @At("HEAD"))
    private void nw$censusExtract(AEKey what, long amount, Actionable mode, IActionSource src, CallbackInfoReturnable<Long> cir) {
        NetworkStorageThreadCensus.enter("extract");
    }

    @Inject(method = "getAvailableStacks", at = @At("HEAD"))
    private void nw$censusList(KeyCounter out, CallbackInfo ci) {
        NetworkStorageThreadCensus.enter("list");
    }
}
