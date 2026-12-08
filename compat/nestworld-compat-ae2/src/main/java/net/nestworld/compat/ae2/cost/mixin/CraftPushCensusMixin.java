package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.KeyCounter;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.nestworld.compat.ae2.glue.IfaceLedger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** AE2-UNPIN-001 census (flag ifaceLedger): units pushed by crafting CPUs into pattern providers (volume of that path). */
@Mixin(targets = "appeng.crafting.execution.CraftingCpuLogic", remap = false)
public abstract class CraftPushCensusMixin {
    @WrapOperation(method = "executeCrafting", at = @At(value = "INVOKE",
            target = "Lappeng/api/networking/crafting/ICraftingProvider;pushPattern(Lappeng/api/crafting/IPatternDetails;[Lappeng/api/stacks/KeyCounter;)Z"))
    private boolean nw$census(ICraftingProvider provider, IPatternDetails details, KeyCounter[] inputs, Operation<Boolean> op) {
        // count BEFORE the call: a provider that hands the inputs to an ICraftingMachine (molecular assembler) may drain the
        // KeyCounters, which made the census read 0 units (AE2-CUBEWARPER-MODEL-A-001 rig finding: execMismatch on a base
        // whose crafting goes through assemblers; instrument only)
        long units = 0;
        for (KeyCounter kc : inputs) if (kc != null) for (var e : kc) units += e.getLongValue();
        boolean ok = op.call(provider, details, inputs);
        if (ok) {
            IfaceLedger.craftPush(units);
            net.nestworld.compat.ae2.glue.CraftLedger.pushedUnits(units);
        }
        return ok;
    }
}
