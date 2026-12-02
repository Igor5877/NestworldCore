package net.nestworld.compat.ae2.gridworker.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.nestworld.compat.ae2.glue.LeafLocks;
import org.spongepowered.asm.mixin.Mixin;

/** LEAF-LOCKS (see {@link LeafLocks}): Level-declared block-update notifications. Outermost wrapper (priority 2000) so the
 *  existing M1 deferral / detectors see the call when it is finally delivered. */
@Mixin(value = Level.class, priority = 2000)
public abstract class LeafLevelMixin {
    @WrapMethod(method = "updateNeighbourForOutputSignal")
    private void nw$leafOutputSignal(BlockPos pos, Block block, Operation<Void> op) {
        if (LeafLocks.defer(() -> op.call(pos, block))) return;   // OFF (negative control): counted, runs inline
        op.call(pos, block);
    }

    @WrapMethod(method = "neighborShapeChanged")
    private void nw$leafShape(Direction d, BlockState s, BlockPos pos, BlockPos from, int flags, int recursion, Operation<Void> op) {
        if (LeafLocks.defer(() -> op.call(d, s, pos, from, flags, recursion))) return;
        op.call(d, s, pos, from, flags, recursion);
    }
}
