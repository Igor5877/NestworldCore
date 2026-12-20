package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.GridWorker;
import org.spongepowered.asm.mixin.Mixin;

/** CRAFT-INGRESS-GUARD: crafting-CPU writes from outside the grid's phase (CPU menu cancel, crafting block removal,
 *  direct submit / insert) under P(G) for non-owner callers (see {@link CraftIngressGuardMixin}). */
@Mixin(value = CraftingCPUCluster.class, remap = false)
public abstract class CraftCpuIngressGuardMixin {
    @WrapMethod(method = "cancelJob")
    private void nw$cancelGuarded(Operation<Void> op) {
        IGrid grid = ((CraftingCPUCluster) (Object) this).getGrid();
        if (!(grid instanceof appeng.me.Grid g)) { op.call(); return; }
        GridWorker.craftGuard(g, () -> op.call());
    }

    @WrapMethod(method = "submitJob")
    private ICraftingSubmitResult nw$submitGuarded(IGrid grid, ICraftingPlan plan, IActionSource src, ICraftingRequester requester,
                                                   Operation<ICraftingSubmitResult> op) {
        if (!(grid instanceof appeng.me.Grid g)) return op.call(grid, plan, src, requester);
        return GridWorker.craftGuard(g, () -> op.call(grid, plan, src, requester));
    }

    @WrapMethod(method = "insert")
    private long nw$insertGuarded(AEKey what, long amount, Actionable type, IActionSource src, Operation<Long> op) {
        IGrid grid = ((CraftingCPUCluster) (Object) this).getGrid();
        if (!(grid instanceof appeng.me.Grid g)) return op.call(what, amount, type, src);
        return GridWorker.craftGuard(g, () -> op.call(what, amount, type, src));
    }
}
