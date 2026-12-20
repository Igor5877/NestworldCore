package net.nestworld.compat.ae2.gridworker.mixin;

import net.minecraft.world.level.Level;
import net.nestworld.compat.ae2.glue.GridWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** APPFLUX-COALESCE: before a level with claimed positions runs its BE phase (Core diverts owned BE ticks there). */
@Mixin(Level.class)
public abstract class HeldFlushLevelMixin {
    @Inject(method = "tickBlockEntities", at = @At("HEAD"))
    private void nw$flushBeforeBlockEntities(CallbackInfo ci) {
        GridWorker.beforeLevelTick((Level) (Object) this);
    }
}
