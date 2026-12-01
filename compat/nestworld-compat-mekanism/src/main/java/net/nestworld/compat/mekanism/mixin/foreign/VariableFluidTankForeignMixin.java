package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.api.Action;
import mekanism.common.capabilities.fluid.VariableCapacityFluidTank;
import net.nestworld.compat.mekanism.foreign.ForeignContainer;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;

/**
 * MEK-FOREIGN-THREAD-001 ledger completeness: VariableCapacityFluidTank overrides setStackSize without calling super
 * (network buffers and multiblock tanks clamp to a changed capacity there). Recorded as the real stored delta.
 */
@Mixin(value = VariableCapacityFluidTank.class, remap = false)
public abstract class VariableFluidTankForeignMixin {
    @WrapMethod(method = "setStackSize(ILmekanism/api/Action;)I")
    private int nestworld$setStackSize(int amount, Action action, Operation<Integer> original) {
        ForeignContainer c = (ForeignContainer) (Object) this;
        return ForeignGuard.mutate(c, "fluid", null, () -> original.call(amount, action),
                action.execute() ? (r, before) -> c.nestworld$amount().subtract(before) : null);
    }
}
