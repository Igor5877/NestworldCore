package net.nestworld.compat.ae2.advancedae.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.List;
import java.util.UUID;
import net.nestworld.compat.ae2.glue.AdvCpu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * 0.10.10 ADVCPU audit (AdvancedAE 1.3.5/1.3.6): MAIN-reachable writes of the cluster —
 * {@code getActiveCPUs} KILLS job-less CPUs (cancel + markForDeletion + grid event) and is called by AE2's
 * {@code CraftingService.getCpus} (terminals' CPU lists, craft confirm), the CPU menu and the rig; {@code cancelJob(UUID)},
 * {@code cancelJobs}, {@code destroy} (multiblock break). All under P(G) for non-owner callers; the phase itself passes
 * straight through (owner).
 */
@Pseudo
@Mixin(targets = "net.pedroksl.advanced_ae.common.cluster.AdvCraftingCPUCluster", remap = false)
public abstract class AdvCpuClusterIngressGuardMixin {
    @WrapMethod(method = "getActiveCPUs")
    private List<?> nw$active(Operation<List<?>> op) {
        return AdvCpu.guard(this, () -> op.call());
    }

    @WrapMethod(method = "cancelJob")
    private void nw$cancelOne(UUID id, Operation<Void> op) {
        AdvCpu.guard(this, () -> op.call(id));
    }

    @WrapMethod(method = "cancelJobs")
    private void nw$cancelAll(Operation<Void> op) {
        AdvCpu.guard(this, () -> op.call());
    }

    @WrapMethod(method = "destroy")
    private void nw$destroy(Operation<Void> op) {
        AdvCpu.guard(this, () -> op.call());
    }
}
