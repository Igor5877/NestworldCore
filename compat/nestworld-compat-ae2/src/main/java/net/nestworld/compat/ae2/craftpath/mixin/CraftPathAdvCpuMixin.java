package net.nestworld.compat.ae2.craftpath.mixin;

import appeng.api.config.Actionable;
import appeng.api.config.PowerMultiplier;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.inv.ICraftingInventory;
import appeng.me.service.CraftingService;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.Level;
import net.nestworld.compat.ae2.glue.CraftPath;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 0.10.11 CRAFT-PATH (AdvancedAE's crafting CPU, audited bytes only): CRAFT-BUDGET / BUSY-SKIP / MAIN-BATCH hooks around the provider loop of
 * {@code executeCrafting} (see {@link CraftPath}). Priority 1500: these wrappers are the OUTERMOST of the call-site chains,
 * so a replayed answer (MAIN-BATCH) calls neither the MAIN-service wrapper nor the provider a second time. Handler names
 * must not end with nw$isBusy / nw$push (MixinProof counts those as the MAIN-service coverage).
 */
@Pseudo
@Mixin(targets = "net.pedroksl.advanced_ae.common.logic.AdvCraftingCPULogic", remap = false, priority = 1500)
public abstract class CraftPathAdvCpuMixin {
    @Shadow(remap = false)
    public abstract ICraftingLink getLastLink();

    @Unique
    private final CraftPath.CpuState nw$cp = new CraftPath.CpuState(true);

    @Inject(method = "tickCraftingLogic", at = @At("HEAD"), remap = false)
    private void nw$cpTick(IEnergyService eg, CraftingService cc, CallbackInfo ci) {
        nw$cp.tick();
    }

    @WrapMethod(method = "executeCrafting", remap = false)
    private int nw$cpExec(int max, CraftingService cs, IEnergyService es, Level level, Operation<Integer> op) {
        nw$cp.exec(es, getLastLink());
        try {
            return op.call(max, cs, es, level);
        } finally {
            nw$cp.exit();
        }
    }

    @WrapOperation(method = "executeCrafting", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lappeng/crafting/execution/CraftingCpuHelper;calculatePatternPower([Lappeng/api/stacks/KeyCounter;)D"))
    private double nw$cpPower(KeyCounter[] in, Operation<Double> op) {
        return nw$cp.power(() -> op.call((Object) in));
    }

    @WrapOperation(method = "executeCrafting", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lappeng/crafting/execution/CraftingCpuHelper;extractPatternInputs(Lappeng/api/crafting/IPatternDetails;Lappeng/crafting/inv/ICraftingInventory;Lnet/minecraft/world/level/Level;Lappeng/api/stacks/KeyCounter;Lappeng/api/stacks/KeyCounter;)[Lappeng/api/stacks/KeyCounter;"))
    private KeyCounter[] nw$cpExtract(IPatternDetails d, ICraftingInventory inv, Level level, KeyCounter outs, KeyCounter containers,
                                      Operation<KeyCounter[]> op) {
        KeyCounter[] r = op.call(d, inv, level, outs, containers);
        nw$cp.extracted(r);
        return r;
    }

    @WrapOperation(method = "executeCrafting", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lappeng/me/service/CraftingService;getProviders(Lappeng/api/crafting/IPatternDetails;)Ljava/lang/Iterable;"))
    private Iterable<ICraftingProvider> nw$cpProviders(CraftingService cs, IPatternDetails d, Operation<Iterable<ICraftingProvider>> op) {
        return nw$cp.providers(d, op.call(cs, d));
    }

    @WrapOperation(method = "executeCrafting", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lappeng/api/networking/crafting/ICraftingProvider;isBusy()Z"))
    private boolean nw$cpBusy(ICraftingProvider p, Operation<Boolean> op) {
        return nw$cp.isBusy(p, () -> op.call(p));
    }

    @WrapOperation(method = "executeCrafting", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lappeng/api/networking/energy/IEnergyService;extractAEPower(DLappeng/api/config/Actionable;Lappeng/api/config/PowerMultiplier;)D"))
    private double nw$cpEnergy(IEnergyService es, double amt, Actionable mode, PowerMultiplier pm, Operation<Double> op) {
        return nw$cp.energy(amt, mode, pm, () -> op.call(es, amt, mode, pm));
    }

    @WrapOperation(method = "executeCrafting", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lappeng/api/networking/crafting/ICraftingProvider;pushPattern(Lappeng/api/crafting/IPatternDetails;[Lappeng/api/stacks/KeyCounter;)Z"))
    private boolean nw$cpPushPattern(ICraftingProvider p, IPatternDetails d, KeyCounter[] in, Operation<Boolean> op) {
        return nw$cp.push(p, d, in, () -> op.call(p, d, in));
    }
}
