package net.nestworld.compat.mekanism.glue;

import java.util.List;
import java.util.Set;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * MEK-FOREIGN-THREAD-001 activation. Nothing applies unless one of -Dnestworld.compatMek.foreignGuard / foreignDetect /
 * foreignLedger is set AND the exact-version gate (jar sha256 of Mekanism 10.4.16.80) is ELIGIBLE. Container mixins
 * (detector / ledger) apply only with foreignDetect or foreignLedger; entry-point mixins with foreignGuard or foreignDetect.
 */
public final class ForeignMixinPlugin implements IMixinConfigPlugin {
    private static volatile boolean active;
    private static final String PKG = "net.nestworld.compat.mekanism.mixin.foreign.";
    private static final Set<String> CONTAINER = Set.of(PKG + "EnergyContainerForeignMixin", PKG + "ChemicalTankForeignMixin",
            PKG + "FluidTankForeignMixin", PKG + "VariableChemicalTankForeignMixin", PKG + "VariableFluidTankForeignMixin", PKG + "InventorySlotForeignMixin", PKG + "MultiblockDataForeignMixin");
    public static volatile String state = "OFF";
    private static final Set<String> FINE_ONLY = Set.of(PKG + "DynamicNetworkForeignMixin", PKG + "EnergyNetworkForeignMixin",
            PKG + "BufferedTransmitterForeignMixin", PKG + "PathfinderCacheForeignMixin", PKG + "AcceptorCacheAccessor", PKG + "AcceptorInfoAccessor");

    @Override
    public void onLoad(String mixinPackage) {
        if (!ForeignGuard.GUARD && !ForeignGuard.DETECT && !ForeignGuard.LEDGER) { state = "OFF (no flag)"; return; }
        if (Boolean.getBoolean("nestworld.compatMekanism.disable")) { state = "OFF (addon disabled)"; return; }
        boolean eligible;
        if ("ACTIVE".equals(MekCompat.mode)) eligible = true;
        else if ("NOT_EVALUATED".equals(MekCompat.mode)) {
            try { eligible = MekGateV2.evaluate().eligible(); } catch (Throwable t) { eligible = false; }
        } else eligible = false;
        active = eligible;
        state = eligible ? "ACTIVE mode=" + ForeignGuard.MODE + " detect=" + ForeignGuard.DETECT + " ledger=" + ForeignGuard.LEDGER
                + (ForeignGuard.TEST_LOSE_ONE ? " TEST-ONLY testLoseOne" : "") : "INELIGIBLE (gate)";
        if (eligible) MekCompat.LOG.info("[NW-MEK] MEK-FOREIGN-THREAD-001 {}", state);
        else MekCompat.LOG.error("[NW-MEK] MEK-FOREIGN-THREAD-001 requested but the Mekanism gate is not ELIGIBLE: feature OFF");
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!active) return false;
        if (CONTAINER.contains(mixinClassName)) return ForeignGuard.DETECT || ForeignGuard.LEDGER || ForeignGuard.FINE;
        if (FINE_ONLY.contains(mixinClassName)) return ForeignGuard.FINE;
        return ForeignGuard.GUARD || ForeignGuard.DETECT;
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String t, ClassNode c, String m, IMixinInfo i) { }
    @Override public void postApply(String t, ClassNode c, String m, IMixinInfo i) { }
}
