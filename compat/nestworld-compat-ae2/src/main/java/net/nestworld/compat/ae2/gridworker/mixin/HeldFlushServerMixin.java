package net.nestworld.compat.ae2.gridworker.mixin;

import net.minecraft.server.MinecraftServer;
import net.nestworld.compat.ae2.glue.GridWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** APPFLUX-COALESCE: held owned END phases are handed to the domain before Core's save / stop barrier (HEAD runs first). */
@Mixin(MinecraftServer.class)
public abstract class HeldFlushServerMixin {
    @Inject(method = "saveAllChunks", at = @At("HEAD"))
    private void nw$flushBeforeSave(boolean quiet, boolean flush, boolean force, CallbackInfoReturnable<Boolean> cir) {
        GridWorker.flushHeld();
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void nw$flushBeforeStop(CallbackInfo ci) {
        GridWorker.flushHeld();
    }
}
