package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.common.tile.transmitter.TileEntityTransmitter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import net.nestworld.compat.mekanism.foreign.ForeignOwner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * MEK-FOREIGN-THREAD-001: transmitter tick (pull into the network buffer), neighbour callbacks (connection refresh,
 * network merge) and lifecycle (network join/leave) run under the Mekanism guard on every thread.
 */
@Mixin(value = TileEntityTransmitter.class, remap = false)
public abstract class TileEntityTransmitterForeignMixin implements ForeignOwner {
    @Unique private volatile Thread nestworld$ticker;

    @Override public Thread nestworld$ticker() { return nestworld$ticker; }
    @Override public void nestworld$ticker(Thread t) { nestworld$ticker = t; }

    @WrapMethod(method = "tickServer(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lmekanism/common/tile/transmitter/TileEntityTransmitter;)V")
    private static void nestworld$tick(Level level, BlockPos pos, BlockState state, TileEntityTransmitter tile, Operation<Void> original) {
        ((ForeignOwner) tile).nestworld$ticker(Thread.currentThread());
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_TX_TICK, tile.getTransmitter(), false, () -> original.call(level, pos, state, tile)); return; }
        int t = ForeignGuard.enter(ForeignGuard.P_TX_TICK);
        try { original.call(level, pos, state, tile); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "onNeighborTileChange(Lnet/minecraft/core/Direction;)V")
    private void nestworld$nbTile(Direction side, Operation<Void> original) {
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_NEIGHBOR, ((TileEntityTransmitter) (Object) this).getTransmitter(), true, () -> original.call(side)); return; }
        int t = ForeignGuard.enter(ForeignGuard.P_NEIGHBOR);
        try { original.call(side); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "onNeighborBlockChange(Lnet/minecraft/core/Direction;)V")
    private void nestworld$nbBlock(Direction side, Operation<Void> original) {
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_NEIGHBOR, ((TileEntityTransmitter) (Object) this).getTransmitter(), true, () -> original.call(side)); return; }
        int t = ForeignGuard.enter(ForeignGuard.P_NEIGHBOR);
        try { original.call(side); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "m_7651_()V")
    private void nestworld$setRemoved(Operation<Void> original) {
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_TX_LIFECYCLE, ((TileEntityTransmitter) (Object) this).getTransmitter(), true, () -> original.call()); return; }
        int t = ForeignGuard.enter(ForeignGuard.P_TX_LIFECYCLE);
        try { original.call(); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "m_6339_()V")
    private void nestworld$clearRemoved(Operation<Void> original) {
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_TX_LIFECYCLE, ((TileEntityTransmitter) (Object) this).getTransmitter(), true, () -> original.call()); return; }
        int t = ForeignGuard.enter(ForeignGuard.P_TX_LIFECYCLE);
        try { original.call(); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "onChunkUnloaded()V")
    private void nestworld$unload(Operation<Void> original) {
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_TX_LIFECYCLE, ((TileEntityTransmitter) (Object) this).getTransmitter(), true, () -> original.call()); return; }
        int t = ForeignGuard.enter(ForeignGuard.P_TX_LIFECYCLE);
        try { original.call(); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "onAdded()V")
    private void nestworld$added(Operation<Void> original) {
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_TX_LIFECYCLE, ((TileEntityTransmitter) (Object) this).getTransmitter(), true, () -> original.call()); return; }
        int t = ForeignGuard.enter(ForeignGuard.P_TX_LIFECYCLE);
        try { original.call(); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "chunkAccessibilityChange(Z)V")
    private void nestworld$access(boolean loaded, Operation<Void> original) {
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_TX_LIFECYCLE, ((TileEntityTransmitter) (Object) this).getTransmitter(), true, () -> original.call(loaded)); return; }
        int t = ForeignGuard.enter(ForeignGuard.P_TX_LIFECYCLE);
        try { original.call(loaded); } finally { ForeignGuard.exit(t); }
    }
}
