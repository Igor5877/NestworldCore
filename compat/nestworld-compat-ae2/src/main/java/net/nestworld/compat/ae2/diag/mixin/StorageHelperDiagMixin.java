package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.energy.IEnergySource;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.storage.MEStorage;
import appeng.api.storage.StorageHelper;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** AE2-NETDIAG-001: ME_INSERT / ME_EXTRACT for player terminal menus only. Observation only, never cancels. */
@Mixin(value = StorageHelper.class, remap = false)
public abstract class StorageHelperDiagMixin {
    @Inject(method = "poweredInsert(Lappeng/api/networking/energy/IEnergySource;Lappeng/api/storage/MEStorage;Lappeng/api/stacks/AEKey;JLappeng/api/networking/security/IActionSource;Lappeng/api/config/Actionable;)J",
            at = @At("HEAD"))
    private static void nw$diagInsertHead(IEnergySource energy, MEStorage inv, AEKey what, long amount, IActionSource src, Actionable mode,
                                          CallbackInfoReturnable<Long> cir) {
        DiagJournal.terminalHead(src, mode);
    }

    @Inject(method = "poweredInsert(Lappeng/api/networking/energy/IEnergySource;Lappeng/api/storage/MEStorage;Lappeng/api/stacks/AEKey;JLappeng/api/networking/security/IActionSource;Lappeng/api/config/Actionable;)J",
            at = @At("RETURN"))
    private static void nw$diagInsertReturn(IEnergySource energy, MEStorage inv, AEKey what, long amount, IActionSource src, Actionable mode,
                                            CallbackInfoReturnable<Long> cir) {
        DiagJournal.terminalReturn(true, what, amount, src, mode, cir.getReturnValueJ());
    }

    @Inject(method = "poweredExtraction(Lappeng/api/networking/energy/IEnergySource;Lappeng/api/storage/MEStorage;Lappeng/api/stacks/AEKey;JLappeng/api/networking/security/IActionSource;Lappeng/api/config/Actionable;)J",
            at = @At("HEAD"))
    private static void nw$diagExtractHead(IEnergySource energy, MEStorage inv, AEKey what, long amount, IActionSource src, Actionable mode,
                                           CallbackInfoReturnable<Long> cir) {
        DiagJournal.terminalHead(src, mode);
    }

    @Inject(method = "poweredExtraction(Lappeng/api/networking/energy/IEnergySource;Lappeng/api/storage/MEStorage;Lappeng/api/stacks/AEKey;JLappeng/api/networking/security/IActionSource;Lappeng/api/config/Actionable;)J",
            at = @At("RETURN"))
    private static void nw$diagExtractReturn(IEnergySource energy, MEStorage inv, AEKey what, long amount, IActionSource src, Actionable mode,
                                             CallbackInfoReturnable<Long> cir) {
        DiagJournal.terminalReturn(false, what, amount, src, mode, cir.getReturnValueJ());
    }
}
