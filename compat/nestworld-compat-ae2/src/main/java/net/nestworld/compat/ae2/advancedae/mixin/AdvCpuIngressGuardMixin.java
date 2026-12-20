package net.nestworld.compat.ae2.advancedae.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.AdvCpu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** 0.10.10 ADVCPU audit: {@code AdvCraftingCPU.cancelJob} (CPU menu cancel, MAIN) cancels the job, stores items back into
 *  the network and kills the CPU in its cluster — under P(G) for non-owner callers (like AE2's CraftingCPUCluster.cancelJob). */
@Pseudo
@Mixin(targets = "net.pedroksl.advanced_ae.common.cluster.AdvCraftingCPU", remap = false)
public abstract class AdvCpuIngressGuardMixin {
    @WrapMethod(method = "cancelJob")
    private void nw$cancel(Operation<Void> op) {
        AdvCpu.guard(this, () -> op.call());
    }
}
