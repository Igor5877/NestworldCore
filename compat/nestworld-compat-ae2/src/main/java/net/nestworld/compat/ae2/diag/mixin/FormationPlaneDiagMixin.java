package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEKey;
import appeng.parts.AEBasePart;
import appeng.parts.automation.FormationPlanePart;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** AE2-NETDIAG-001: FORMATION_PLACE (a formation plane placed a block or dropped an item). Observation only. */
@Mixin(value = FormationPlanePart.class, remap = false)
public abstract class FormationPlaneDiagMixin {
    @Inject(method = "placeInWorld", at = @At("RETURN"))
    private void nw$diagPlaced(AEKey what, long amount, Actionable mode, CallbackInfoReturnable<Long> cir) {
        DiagJournal.formationPlaced((AEBasePart) (Object) this, what, amount, mode, cir.getReturnValueJ());
    }
}
