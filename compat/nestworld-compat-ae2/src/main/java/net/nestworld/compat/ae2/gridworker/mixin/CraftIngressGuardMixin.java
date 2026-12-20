package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.crafting.CraftingLink;
import appeng.me.service.CraftingService;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.GridWorker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * CRAFT-INGRESS-GUARD (correctness, model A; kill switch {@code -Dnestworld.compatAe2.craftIngressGuard=false}): the
 * CraftingService writes reachable from outside the grid's phase run under P(G) for non-owner callers
 * ({@link GridWorker#craftGuard}). Found by AE2-CUBEWARPER-PERF-001: {@code submitJob} on MAIN (rig CraftLoad; a player's
 * craft confirm takes the same path) put into {@code craftingLinks} while the worker's server END phase iterated it in
 * {@code onServerEndTick} → ConcurrentModificationException, failed phase, crafting ledger ≠ 0 at stop.
 */
@Mixin(value = CraftingService.class, remap = false)
public abstract class CraftIngressGuardMixin {
    @Shadow @Final private IGrid grid;

    @WrapMethod(method = "submitJob")
    private ICraftingSubmitResult nw$submitGuarded(ICraftingPlan plan, ICraftingRequester requester, ICraftingCPU target,
                                                   boolean prioritizePower, IActionSource src, Operation<ICraftingSubmitResult> op) {
        if (!(grid instanceof appeng.me.Grid g)) return op.call(plan, requester, target, prioritizePower, src);
        return GridWorker.craftGuard(g, () -> op.call(plan, requester, target, prioritizePower, src));
    }

    @WrapMethod(method = "addLink")
    private void nw$addLinkGuarded(CraftingLink link, Operation<Void> op) {
        if (!(grid instanceof appeng.me.Grid g)) { op.call(link); return; }
        GridWorker.craftGuard(g, () -> op.call(link));
    }

    @WrapMethod(method = "insertIntoCpus")
    private long nw$insertGuarded(AEKey what, long amount, Actionable type, Operation<Long> op) {
        if (!(grid instanceof appeng.me.Grid g)) return op.call(what, amount, type);
        return GridWorker.craftGuard(g, () -> op.call(what, amount, type));
    }
}
