package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.networking.IGridNode;
import appeng.me.Grid;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * AE2-UNPIN-001 CONC-STATIC-001: {@code Grid.notifyAllNodes} copies the nodes into ONE static {@code ITERATION_BUFFER}
 * shared by every grid. Stock AE2 ticks one grid at a time; with the grid worker two grids' phases can run at once
 * (worker: owned grid; MAIN: inlineUnownedGrids / async device service) and both fill and iterate the same list
 * (CME in notifyAllNodes, "Recursively trying to notify all nodes" — rig comparison-20261130-182059). The buffer becomes
 * per thread: on one thread every read/write is the same as before (same-thread recursion is still refused).
 */
@Mixin(value = Grid.class, remap = false)
public abstract class GridIterationBufferMixin {
    @Unique private static final ThreadLocal<List<IGridNode>> nw$ITERATION_BUFFER = ThreadLocal.withInitial(ArrayList::new);

    @Redirect(method = "notifyAllNodes", at = @At(value = "FIELD", target = "Lappeng/me/Grid;ITERATION_BUFFER:Ljava/util/List;",
            opcode = Opcodes.GETSTATIC), require = 1, allow = 8)
    private List<IGridNode> nw$threadBuffer() {
        return nw$ITERATION_BUFFER.get();
    }
}
