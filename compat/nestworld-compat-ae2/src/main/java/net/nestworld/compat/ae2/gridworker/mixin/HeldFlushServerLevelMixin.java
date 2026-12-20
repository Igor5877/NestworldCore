package net.nestworld.compat.ae2.gridworker.mixin;

import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerLevel;
import net.nestworld.compat.ae2.glue.GridWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** APPFLUX-COALESCE: before a level with claimed positions ticks (its chunk unloads may await the domain). */
@Mixin(ServerLevel.class)
public abstract class HeldFlushServerLevelMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private void nw$flushBeforeLevelTick(BooleanSupplier hasTime, CallbackInfo ci) {
        GridWorker.beforeLevelTick((ServerLevel) (Object) this);
    }
}
