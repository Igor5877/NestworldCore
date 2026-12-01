package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.MainService;
import net.nestworld.compat.ae2.glue.MainServicedCounters;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** AE2-UNPIN-001 SOUL-ADAPTER (replaces the TEST-ONLY unpinTestCoveredTypes on the rig): Soulplied Energistics storage-bus
 *  facade on an Industrial Foregoing Souls laser base (SLBSoulCap → SoulLaserBaseBlockEntity.useSoul / getSoulAmount,
 *  whose own tick adds souls on its owner thread). Same pattern as the Mekanism chemical facade: every op from the AE2
 *  worker is ONE synchronous MAIN call; GridOwnership accepts the target only when its BE domain is MAIN. Off the worker
 *  the call runs directly. Refused (kernel section) ⇒ nothing moved / listed for that op (counted, gate 0). */
@Pseudo
@Mixin(targets = "com.buuz135.industrialforegoingsouls.soulplied_energistics.applied.strategies.SoulExternalStorageStrategy$SoulLaserDrillMEStorage", remap = false)
public abstract class SoulStorageMainServiceMixin {
    @WrapMethod(method = "insert(Lappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;Lappeng/api/networking/security/IActionSource;)J")
    private long nw$insert(AEKey what, long amount, Actionable mode, IActionSource src, Operation<Long> op) {
        try { return MainService.call("soul storage insert", () -> op.call(what, amount, mode, src)); }
        catch (MainService.Refused r) { MainServicedCounters.refused(); return 0L; }
    }

    @WrapMethod(method = "extract(Lappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;Lappeng/api/networking/security/IActionSource;)J")
    private long nw$extract(AEKey what, long amount, Actionable mode, IActionSource src, Operation<Long> op) {
        try { return MainService.call("soul storage extract", () -> op.call(what, amount, mode, src)); }
        catch (MainService.Refused r) { MainServicedCounters.refused(); return 0L; }
    }

    @WrapMethod(method = "getAvailableStacks(Lappeng/api/stacks/KeyCounter;)V")
    private void nw$list(KeyCounter out, Operation<Void> op) {
        try { MainService.call("soul storage list", () -> { op.call(out); return null; }); }
        catch (MainService.Refused r) { MainServicedCounters.refused(); }
    }
}
