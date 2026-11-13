package net.nestworld.compat.ae2.cost.mixin;

import net.nestworld.compat.ae2.glue.BeLoopService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * AE2-PARALLEL-001 A2 experiment (BE-LOOP-SERVICE, see {@link BeLoopService}): after each block-entity tick, if a domain
 * worker is parked on a synchronous MAIN call, MAIN services it right here (between two BE ticks: MAIN holds no AE2
 * lock and runs no other serviced call — a top-level point) instead of at the next region-round / BE-phase / between-tick
 * service point. Flag {@code -Dnestworld.compatAe2.beLoopService=true}.
 */
@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$BoundTickingBlockEntity")
public abstract class BeLoopServiceMixin {
    @Inject(method = "tick", at = @At("RETURN"))
    private void nw$serviceAfterBeTick(CallbackInfo ci) {
        BeLoopService.afterBeTick();
    }
}
