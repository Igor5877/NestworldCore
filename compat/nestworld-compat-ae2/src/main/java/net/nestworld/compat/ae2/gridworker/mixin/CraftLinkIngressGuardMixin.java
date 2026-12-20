package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.crafting.CraftingLink;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.GridWorker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** CRAFT-INGRESS-GUARD: a requester cancelling its crafting link (writes the link nexus the grid's phase reads) under
 *  P(G) of the link's grid for non-owner callers (see {@link CraftIngressGuardMixin}). Grid not resolvable ⇒ as before. */
@Mixin(value = CraftingLink.class, remap = false)
public abstract class CraftLinkIngressGuardMixin {
    @Shadow @Final private ICraftingRequester req;
    @Shadow @Final private ICraftingCPU cpu;

    @WrapMethod(method = "cancel")
    private void nw$cancelGuarded(Operation<Void> op) {
        IGrid grid = null;
        try {
            if (cpu instanceof appeng.me.cluster.implementations.CraftingCPUCluster c) grid = c.getGrid();
            else if (req != null) {
                IGridNode n = req.getActionableNode();
                grid = n == null ? null : n.getGrid();
            }
        } catch (RuntimeException e) {
            grid = null;
        }
        if (!(grid instanceof appeng.me.Grid g)) { op.call(); return; }
        GridWorker.craftGuard(g, () -> op.call());
    }
}
