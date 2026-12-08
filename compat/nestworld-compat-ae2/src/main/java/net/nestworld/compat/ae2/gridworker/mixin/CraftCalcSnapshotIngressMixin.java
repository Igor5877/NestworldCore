package net.nestworld.compat.ae2.gridworker.mixin;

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
import net.nestworld.compat.ae2.glue.GridWorker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * AE2-CUBEWARPER-MODEL-A-001 MAIN-READ-SNAPSHOT (finding SOAK-A 2026-12-09, CONFIRMED by the crash report
 * tick-skipped-2026-12-09_00.25.29): {@code beginCraftingCalculation} builds {@code NetworkCraftingSimulationState}, which
 * iterates the grid's cached inventory ({@code IStorageService.getCachedInventory()}) on the CALLER's thread. A player's
 * crafting request (or any MAIN caller) did that while the worker's grid phase rebuilt the same KeyCounter →
 * {@code KeyCounter.add} NPE "key" → exception in the server tick (tick skipped). The start is now taken under P(G) for a
 * caller that is not the grid's owner (same rule as NetworkStorage insert/extract); the calculation itself still runs on
 * AE2's calculation executor as before. Worker off / owner thread: straight through.
 */
@Mixin(value = CraftingService.class, remap = false)
public abstract class CraftCalcSnapshotIngressMixin {
    @Shadow @Final private IGrid grid;

    @WrapMethod(method = "beginCraftingCalculation")
    private Future<ICraftingPlan> nw$snapshotUnderP(Level level, ICraftingSimulationRequester requester, AEKey what, long amount,
                                                   CalculationStrategy strategy, Operation<Future<ICraftingPlan>> op) {
        if (!(grid instanceof appeng.me.Grid g)) return op.call(level, requester, what, amount, strategy);
        return GridWorker.ingressCall(g, () -> op.call(level, requester, what, amount, strategy));
    }
}
