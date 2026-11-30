package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.AEKey;
import appeng.me.service.CraftingService;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.concurrent.Future;
import net.minecraft.world.level.Level;
import net.nestworld.compat.ae2.glue.CraftCalcCensus;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 measurement only (flag craftCalcCensus): observes every crafting calculation start; result unchanged. */
@Mixin(value = CraftingService.class, remap = false)
public abstract class CraftCalcCensusMixin {
    @WrapMethod(method = "beginCraftingCalculation")
    private Future<ICraftingPlan> nw$census(Level level, ICraftingSimulationRequester requester, AEKey what, long amount,
                                            CalculationStrategy strategy, Operation<Future<ICraftingPlan>> op) {
        long t0 = System.nanoTime();
        Future<ICraftingPlan> f = op.call(level, requester, what, amount, strategy);
        CraftCalcCensus.record(this, requester, what, System.nanoTime() - t0, f);
        return f;
    }
}
