package net.nestworld.compat.dimpockets.mixin;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.nestworld.compat.dimpockets.NestworldCompatDimPockets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** DIMPOCKETS-ROOMS-DIM-001: pocket rooms are kept loaded only in the pocket dimension. */
@Pseudo
@Mixin(targets = "com.tcn.dimensionalpocketsii.pocket.core.registry.ChunkLoadingManager", remap = false)
public abstract class ChunkLoadingManagerMixin {
    @Inject(method = "tickLoadedRooms", at = @At("HEAD"), cancellable = true)
    private static void nw$roomsOnlyInPocketDimension(ServerLevel level, ServerChunkCache chunkSource, int randomTickSpeed, CallbackInfo ci) {
        if (!NestworldCompatDimPockets.allow(level.dimension().location())) ci.cancel();
    }
}
