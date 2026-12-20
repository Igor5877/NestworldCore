package net.nestworld.compat.ae2.glue;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * AE2-GRID-DOMAIN-001 D0: the grid-worker mixins exist only with -Dnestworld.compatAe2.gridWorker=true.
 * Also the plugin of the OPTIONAL AdvancedAE config (nestworld_compat_ae2_advancedae.mixins.json, 0.10.10): its mixins
 * apply only when the AdvancedAE CPU class is present AND its bytes are the audited build ({@link MixinProof}); the
 * server starts normally without the mod. Every applied mixin is recorded in {@link MixinProof} (postApply, transformed class).
 */
public final class GridWorkerMixinPlugin implements IMixinConfigPlugin {
    private static final boolean ENABLED = Boolean.getBoolean("nestworld.compatAe2.gridWorker");

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // AdvancedAE config: census mixins (rig flags) independent of the worker; coverage mixins need the worker
        if (mixinClassName.contains(".advancedae.mixin.")) {
            if (Boolean.getBoolean("nestworld.compatAe2.disable")) return false;
            if (GridWorkerMixinPlugin.class.getClassLoader().getResource(targetClassName.replace('.', '/') + ".class") == null) return false;
            if (mixinClassName.endsWith(".AdvCraftLedgerMixin") || mixinClassName.endsWith(".AdvCraftPushCensusMixin"))
                return RigTools.flag("ifaceLedger") || RigTools.flag("advCpuCensus");
            if (!ENABLED || !MixinProof.ADV_CPU_SWITCH) return false;
            String sha = MixinProof.classSha(MixinProof.ADV_CPU.replace('.', '/'));
            MixinProof.advClassSha = sha;
            if (!MixinProof.ADV_CPU_AUDITED_SHA.contains(sha)) {
                Ae2Compat.LOG.warn("[nestworld-compat-ae2] AdvancedAE CPU class {} is not the audited build (sha {}) — {} not applied; grids with an "
                        + "AdvancedAE CPU stay on MAIN", MixinProof.ADV_CPU, sha, mixinClassName);
                return false;
            }
            if (mixinClassName.contains("IngressGuardMixin")) return !"false".equals(System.getProperty("nestworld.compatAe2.craftIngressGuard"));
            return true;
        }
        if (!ENABLED) return false;
        if (mixinClassName.endsWith(".P2PServiceLaneMixin") || mixinClassName.endsWith(".P2PTunnelTaxDeferMixin"))
            return Boolean.getBoolean("nestworld.compatAe2.chemP2PLane");
        if (mixinClassName.endsWith(".CraftCalcSnapshotIngressMixin")) return GridWorker.MAIN_READ_SNAPSHOT;
        if (mixinClassName.contains(".Craft") && mixinClassName.endsWith("IngressGuardMixin"))
            return !"false".equals(System.getProperty("nestworld.compatAe2.craftIngressGuard"));   // CRAFT-INGRESS-GUARD
        if (mixinClassName.endsWith(".GenericStackInvLockFieldMixin")) return Boolean.getBoolean("nestworld.compatAe2.guardLockField");
        if (mixinClassName.endsWith(".ItemHandlerBatchLockMixin"))   // AE2-UNPIN-001 IFACE-BATCH-LOCK (default OFF)
            return Boolean.getBoolean("nestworld.compatAe2.ifaceBatchLock") && Boolean.getBoolean("nestworld.compatAe2.interfaceLocalLocks");
        if (mixinClassName.endsWith(".FacadeInterfaceTickMixin")) return Boolean.getBoolean("nestworld.compatAe2.interfaceLocalLocks");   // AE2-UNPIN-001
        if (mixinClassName.contains(".Facade")) return Boolean.getBoolean("nestworld.compatAe2.guardLocalLocks");   // AE2-UNPIN-001
        // optional foreign targets (ExtendedAE): apply only when the target class exists
        if (mixinClassName.contains(".ExtendedAe") || mixinClassName.contains(".SoulStorage") || mixinClassName.contains(".Sophisticated") || mixinClassName.contains(".ChemicalP2P")
                || mixinClassName.contains(".Mekanism") || mixinClassName.contains(".Titanium") || mixinClassName.contains(".AppFlux")) {
            return GridWorkerMixinPlugin.class.getClassLoader().getResource(targetClassName.replace('.', '/') + ".class") != null;
        }
        return true;
    }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        MixinProof.applied(targetClassName, mixinClassName, targetClass);
    }
}
