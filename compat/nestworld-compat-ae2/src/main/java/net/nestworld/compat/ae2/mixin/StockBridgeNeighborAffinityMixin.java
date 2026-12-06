package net.nestworld.compat.ae2.mixin;

import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.nestworld.compat.ae2.glue.NeighborAffinity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * AE2-CREATESTOCKBRIDGE-AUDIT (Create Stock Bridge 0.2.0): the bridge block entity holds an AE2 grid node and is
 * MAIN-only with the AE2 family; the Create packager next to it (any of the six sides, getPackager0) calls into the
 * bridge (preparePackages / processRequest / pull -> AE2 network extraction and insertion) from ITS tick. Unpinned, that
 * packager ticks on a region thread while AE2 runs on MAIN. The bridge therefore pins its six neighbours to MAIN while
 * it is loaded, exactly like AE2 interfaces and pattern providers do (AE2-NEIGHBOR-AFFINITY-001). Optional target: the
 * mixin is skipped when the mod is absent.
 */
@Pseudo
@Mixin(targets = "com.tom.stockbridge.ae.AbstractAEStockBridgeBlockEntity", remap = false)
public abstract class StockBridgeNeighborAffinityMixin {
    @Unique private long[] nw$affinity;
    @Unique private ServerLevel nw$affinityLevel;

    @Inject(method = "onReady", at = @At("TAIL"), require = 0)
    private void nw$pinNeighbours(CallbackInfo ci) {
        if (nw$affinity != null) return;
        BlockEntity be = (BlockEntity) (Object) this;
        if (!(be.getLevel() instanceof ServerLevel level)) return;
        Direction[] dirs = Direction.values();
        long[] positions = new long[dirs.length];
        for (int i = 0; i < dirs.length; i++) positions[i] = be.getBlockPos().relative(dirs[i]).asLong();
        if (NeighborAffinity.pin(level, positions)) {
            nw$affinity = positions;
            nw$affinityLevel = level;
        }
    }

    @Inject(method = "invalidate", at = @At("HEAD"), require = 0)
    private void nw$releaseOnInvalidate(CallbackInfo ci) {
        nw$release();
    }

    @Inject(method = "onChunkUnloaded", at = @At("HEAD"), require = 0)
    private void nw$releaseOnUnload(CallbackInfo ci) {
        nw$release();
    }

    @Unique
    private void nw$release() {
        if (nw$affinity == null) return;
        NeighborAffinity.release(nw$affinityLevel, nw$affinity);
        nw$affinity = null;
        nw$affinityLevel = null;
    }
}
