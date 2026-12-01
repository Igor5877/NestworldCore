package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.api.Action;
import mekanism.common.capabilities.chemical.variable.VariableCapacityChemicalTank;
import net.nestworld.compat.mekanism.foreign.ForeignContainer;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;

/**
 * MEK-FOREIGN-THREAD-001 ledger completeness: VariableCapacityChemicalTank overrides setStackSize without calling super
 * (network buffers and multiblock tanks clamp to a changed capacity there). Recorded as the real stored delta.
 */
@Mixin(value = VariableCapacityChemicalTank.class, remap = false)
public abstract class VariableChemicalTankForeignMixin {
    @WrapMethod(method = "setStackSize(JLmekanism/api/Action;)J")
    private long nestworld$setStackSize(long amount, Action action, Operation<Long> original) {
        ForeignContainer c = (ForeignContainer) (Object) this;
        return ForeignGuard.mutate(c, "chemical", null, () -> original.call(amount, action),
                action.execute() ? (r, before) -> c.nestworld$amount().subtract(before) : null);
    }
}
