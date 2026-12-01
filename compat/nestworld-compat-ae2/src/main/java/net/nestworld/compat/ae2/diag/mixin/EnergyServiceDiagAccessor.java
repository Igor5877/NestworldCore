package net.nestworld.compat.ae2.diag.mixin;

import appeng.me.service.EnergyService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001: plain field reads (the getters are kernel-guarded entries that may block). */
@Mixin(value = EnergyService.class, remap = false)
public interface EnergyServiceDiagAccessor {
    @Accessor("lastStoredPower")
    double nw$diagLastStoredPower();

    @Accessor("globalAvailablePower")
    double nw$diagGlobalAvailablePower();

    @Accessor("providerPowerSum")
    double nw$diagProviderPowerSum();
}
