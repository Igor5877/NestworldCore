package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.parts.storagebus.StorageBusPart;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.nestworld.compat.ae2.glue.GridWorker;
import net.nestworld.compat.ae2.glue.LateNeighbours;
import net.nestworld.compat.ae2.glue.MainService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * AE2-UNPIN-001 LATE-STORAGE-BUS: see {@link LateNeighbours}. Only marked buses on the AE2 worker are affected: AE2's
 * single "is the target chunk ticking" read inside {@code updateTarget} is answered "no" on the worker (AE2 then only
 * records SLOW_UPDATE / NullInventory — the target is never touched by the worker), and when the real answer was "yes" the
 * whole {@code updateTarget} runs once more on MAIN (synchronous MAIN service), which re-reads everything itself.
 */
@Mixin(value = StorageBusPart.class, remap = false)
public abstract class StorageBusLateNeighbourMixin {
    @Unique private boolean nw$lateTicking;

    @WrapOperation(method = "updateTarget(Z)V", at = @At(value = "INVOKE",
            target = "Lappeng/util/Platform;areBlockEntitiesTicking(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean nw$ticking(Level level, BlockPos pos, Operation<Boolean> op) {
        boolean r = op.call(level, pos);
        if (r && LateNeighbours.marked((StorageBusPart) (Object) this) && GridWorker.isWorkerThread()) {
            nw$lateTicking = true;
            return false;
        }
        return r;
    }

    @WrapMethod(method = "updateTarget(Z)V")
    private void nw$late(boolean force, Operation<Void> op) {
        nw$lateTicking = false;
        op.call(force);
        if (!nw$lateTicking) return;
        nw$lateTicking = false;
        try {
            LateNeighbours.runOnMain((StorageBusPart) (Object) this, () -> { op.call(force); return null; });
        } catch (MainService.Refused r) {
            // counted in LateNeighbours (gate 0): AE2 recorded SLOW_UPDATE above, the next updateTarget retries
        }
    }
}
