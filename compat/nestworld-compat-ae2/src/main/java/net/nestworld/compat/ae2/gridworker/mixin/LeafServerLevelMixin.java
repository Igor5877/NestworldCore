package net.nestworld.compat.ae2.gridworker.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.nestworld.compat.ae2.glue.LeafLocks;
import org.spongepowered.asm.mixin.Mixin;

/** LEAF-LOCKS (see {@link LeafLocks}): ServerLevel's overrides of the neighbour-update entry points. */
@Mixin(value = ServerLevel.class, priority = 2000)
public abstract class LeafServerLevelMixin {
    @WrapMethod(method = "updateNeighborsAt")
    private void nw$leafAt(BlockPos pos, Block block, Operation<Void> op) {
        if (LeafLocks.defer(() -> op.call(pos, block))) return;
        op.call(pos, block);
    }

    @WrapMethod(method = "updateNeighborsAtExceptFromFacing")
    private void nw$leafAtExcept(BlockPos pos, Block block, Direction skip, Operation<Void> op) {
        if (LeafLocks.defer(() -> op.call(pos, block, skip))) return;
        op.call(pos, block, skip);
    }

    @WrapMethod(method = "neighborChanged(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos;)V")
    private void nw$leafChanged(BlockPos pos, Block block, BlockPos from, Operation<Void> op) {
        if (LeafLocks.defer(() -> op.call(pos, block, from))) return;
        op.call(pos, block, from);
    }

    @WrapMethod(method = "neighborChanged(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos;Z)V")
    private void nw$leafChanged2(BlockState state, BlockPos pos, Block block, BlockPos from, boolean moved, Operation<Void> op) {
        if (LeafLocks.defer(() -> op.call(state, pos, block, from, moved))) return;
        op.call(state, pos, block, from, moved);
    }
}
