package net.nestworld.compat.ae2.advancedae.mixin;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.KeyCounter;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.nestworld.compat.ae2.glue.AdvCpu;
import net.nestworld.compat.ae2.glue.MainService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 0.10.10 ADVCPU (worker only; applied only to the audited AdvCraftingCPULogic bytes, {@code MixinProof}): the AdvancedAE
 * crafting CPU's calls into providers run on MAIN as ONE synchronous call each — exactly as {@code CraftingCpuMainServiceMixin}
 * does for AE2's CPU. Same calls, same order, same arguments; the surrounding CPU logic (input extraction, energy simulate /
 * extract, waitingFor, markDirty, progress) is unchanged and stays on the phase thread. A refusal happens BEFORE the
 * provider is called and maps to AdvancedAE's own "busy" / "not pushed" answers (counted, gate 0); an exception thrown by
 * the provider propagates unchanged (never turned into false or a retry). Not on the worker: the call runs directly.
 */
@Pseudo
@Mixin(targets = "net.pedroksl.advanced_ae.common.logic.AdvCraftingCPULogic", remap = false)
public abstract class AdvCraftingCpuMainServiceMixin {
    @WrapMethod(method = "executeCrafting")
    private int nw$exec(int max, appeng.me.service.CraftingService cs, appeng.api.networking.energy.IEnergyService es,
                        net.minecraft.world.level.Level level, Operation<Integer> op) {
        AdvCpu.execEntered();
        return op.call(max, cs, es, level);
    }

    @WrapOperation(method = "executeCrafting", at = @At(value = "INVOKE",
            target = "Lappeng/api/networking/crafting/ICraftingProvider;isBusy()Z"))
    private boolean nw$isBusy(ICraftingProvider provider, Operation<Boolean> op) {
        AdvCpu.busyWrapped.increment();
        try {
            return AdvCpu.serviced("advcraft isBusy", () -> op.call(provider));
        } catch (MainService.Refused r) {
            AdvCpu.refused.increment();
            net.nestworld.compat.ae2.glue.MainServicedCounters.refused();
            return true;
        }
    }

    @WrapOperation(method = "executeCrafting", at = @At(value = "INVOKE",
            target = "Lappeng/api/networking/crafting/ICraftingProvider;pushPattern(Lappeng/api/crafting/IPatternDetails;[Lappeng/api/stacks/KeyCounter;)Z"))
    private boolean nw$push(ICraftingProvider provider, IPatternDetails details, KeyCounter[] inputs, Operation<Boolean> op) {
        AdvCpu.pushWrapped.increment();
        try {
            net.nestworld.compat.ae2.glue.MainServicedCounters.crafting();
            return AdvCpu.serviced("advcraft pushPattern", () -> op.call(provider, details, inputs));
        } catch (MainService.Refused r) {
            AdvCpu.refused.increment();
            net.nestworld.compat.ae2.glue.MainServicedCounters.refused();
            return false;
        }
    }
}
