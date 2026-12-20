package net.nestworld.compat.ae2.advancedae.mixin;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.nestworld.compat.ae2.glue.AdvCpu;
import net.nestworld.compat.ae2.glue.CraftLedger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 0.10.10 rig census for the AdvancedAE CPU (flag ifaceLedger / advCpuCensus; no behaviour change): pushed units per key
 * (snapshot of the KeyCounter[] BEFORE the call — a provider may drain it — booked only on success, in the calling
 * context), per-provider-class isBusy / push counts and time, tickCraftingLogic passes and time.
 */
@Pseudo
@Mixin(targets = "net.pedroksl.advanced_ae.common.logic.AdvCraftingCPULogic", remap = false)
public abstract class AdvCraftPushCensusMixin {
    @WrapOperation(method = "executeCrafting", at = @At(value = "INVOKE",
            target = "Lappeng/api/networking/crafting/ICraftingProvider;pushPattern(Lappeng/api/crafting/IPatternDetails;[Lappeng/api/stacks/KeyCounter;)Z"))
    private boolean nw$census(ICraftingProvider provider, IPatternDetails details, KeyCounter[] inputs, Operation<Boolean> op) {
        java.util.Map<AEKey, Long> snap = new java.util.HashMap<>();
        long units = 0;
        for (KeyCounter kc : inputs) if (kc != null) for (var e : kc) { units += e.getLongValue(); snap.merge(e.getKey(), e.getLongValue(), Long::sum); }
        long t0 = System.nanoTime();
        boolean ok = op.call(provider, details, inputs);
        AdvCpu.census(provider, true, ok, System.nanoTime() - t0);
        if (ok) {
            net.nestworld.compat.ae2.glue.IfaceLedger.craftPush(units);
            CraftLedger.pushedUnits(units);
            CraftLedger.pushedKeys(snap, "adv");
        }
        return ok;
    }

    @WrapOperation(method = "executeCrafting", at = @At(value = "INVOKE", target = "Lappeng/api/networking/crafting/ICraftingProvider;isBusy()Z"))
    private boolean nw$busyCensus(ICraftingProvider provider, Operation<Boolean> op) {
        long t0 = System.nanoTime();
        boolean b = op.call(provider);
        AdvCpu.census(provider, false, b, System.nanoTime() - t0);
        return b;
    }

    @WrapMethod(method = "tickCraftingLogic")
    private void nw$tick(appeng.api.networking.energy.IEnergyService es, appeng.me.service.CraftingService cs, Operation<Void> op) {
        long t0 = System.nanoTime();
        try { op.call(es, cs); } finally { AdvCpu.tickCalls.increment(); AdvCpu.tickNanos.add(System.nanoTime() - t0); }
    }
}
