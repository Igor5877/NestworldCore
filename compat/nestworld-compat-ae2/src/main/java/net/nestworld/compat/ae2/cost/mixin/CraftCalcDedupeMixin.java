package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.AEKey;
import appeng.me.service.CraftingService;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.concurrent.Future;
import net.minecraft.world.level.Level;
import net.nestworld.compat.ae2.glue.CraftCalcDedupe;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** AE2-UNPIN-001 CRAFT-CALC-DEDUPE (flag craftCalcDedupe): identical same-tick requests share the first missing-items plan. */
@Mixin(value = CraftingService.class, remap = false)
public abstract class CraftCalcDedupeMixin {
    @Shadow @Final private IGrid grid;

    @WrapMethod(method = "beginCraftingCalculation")
    private Future<ICraftingPlan> nw$dedupe(Level level, ICraftingSimulationRequester requester, AEKey what, long amount,
                                            CalculationStrategy strategy, Operation<Future<ICraftingPlan>> op) {
        java.util.function.Supplier<Future<ICraftingPlan>> start = () -> CraftCalcDedupe.ON
                ? CraftCalcDedupe.begin(this, grid.getStorageService().getCachedInventory(), what, amount, strategy,
                        () -> op.call(level, requester, what, amount, strategy))
                : op.call(level, requester, what, amount, strategy);
        // AE2-UNPIN-001 CRAFT-CALC-OFF-MAIN (model A): MAIN running a device tick for the worker hands the start to the worker
        if (net.nestworld.compat.ae2.glue.CraftCalcOffMain.ON && grid instanceof appeng.me.Grid g
                && net.nestworld.compat.ae2.glue.AsyncMainDevices.runningFor(g)) {
            Future<ICraftingPlan> d = net.nestworld.compat.ae2.glue.CraftCalcOffMain.defer(g, start);
            if (d != null) return d;
        }
        return start.get();
    }

    @Inject(method = "submitJob", at = @At("HEAD"))
    private void nw$epoch(CallbackInfoReturnable<?> cir) {
        CraftCalcDedupe.submitted(this);
    }

    /** AE2-UNPIN-001 census: submitJob outcomes (all callers), so pinned vs model A crafting orders are comparable. */
    @Inject(method = "submitJob", at = @At("RETURN"))
    private void nw$submitResult(CallbackInfoReturnable<appeng.api.networking.crafting.ICraftingSubmitResult> cir) {
        CraftCalcDedupe.submitResult(cir.getReturnValue());
    }
}
