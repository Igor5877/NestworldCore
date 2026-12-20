package net.nestworld.compat.ae2.advancedae.mixin;

import appeng.api.stacks.AEKey;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.function.Consumer;
import net.nestworld.compat.ae2.glue.AdvCpu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** 0.10.10 ADVCPU audit: the CPU menu (AdvancedAE MixinCraftingCPUMenu, MAIN) adds / removes listeners in the HashSet that
 *  {@code postChange} iterates during the worker's crafting phase — under P(G) for non-owner callers. */
@Pseudo
@Mixin(targets = "net.pedroksl.advanced_ae.common.logic.AdvCraftingCPULogic", remap = false)
public abstract class AdvCpuLogicIngressGuardMixin {
    @WrapMethod(method = "addListener")
    private void nw$add(Consumer<AEKey> l, Operation<Void> op) {
        AdvCpu.guard(this, () -> op.call(l));
    }

    @WrapMethod(method = "removeListener")
    private void nw$remove(Consumer<AEKey> l, Operation<Void> op) {
        AdvCpu.guard(this, () -> op.call(l));
    }
}
