package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.stacks.AEKey;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.function.Consumer;
import net.nestworld.compat.ae2.glue.GridWorker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** 0.10.10 CRAFT-INGRESS-GUARD addition (audit of the AdvancedAE CPU menu hooks found the same class in AE2): the CPU menu
 *  (MAIN) adds / removes listeners in the HashSet that {@code postChange} iterates during the worker's crafting phase —
 *  under P(G) for non-owner callers. */
@Mixin(targets = "appeng.crafting.execution.CraftingCpuLogic", remap = false)
public abstract class CraftListenerIngressGuardMixin {
    @Shadow @Final CraftingCPUCluster cluster;

    @WrapMethod(method = "addListener")
    private void nw$add(Consumer<AEKey> l, Operation<Void> op) {
        if (!(cluster.getGrid() instanceof appeng.me.Grid g)) { op.call(l); return; }
        GridWorker.craftGuard(g, () -> op.call(l));
    }

    @WrapMethod(method = "removeListener")
    private void nw$remove(Consumer<AEKey> l, Operation<Void> op) {
        if (!(cluster.getGrid() instanceof appeng.me.Grid g)) { op.call(l); return; }
        GridWorker.craftGuard(g, () -> op.call(l));
    }
}
