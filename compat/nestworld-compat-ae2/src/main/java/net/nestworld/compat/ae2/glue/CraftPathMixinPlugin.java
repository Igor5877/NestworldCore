package net.nestworld.compat.ae2.glue;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * 0.10.11 CRAFT-PATH config (nestworld_compat_ae2_craftpath.mixins.json). Master switch {@code -Dnestworld.compatAe2.craftPath=false}
 * ⇒ nothing applied (0.10.10 code). The CPU hooks apply to AE2's CraftingCpuLogic and — only with the audited
 * AdvCraftingCPULogic bytes — to AdvancedAE's CPU; their behaviour switches (craftBudget / craftBusySkip / craftMainBatch)
 * are read at runtime. The provider send-list versions apply only with craftBusySkip. Flags are read here as properties:
 * no glue / AE2 class is loaded from the transformer.
 */
public final class CraftPathMixinPlugin implements IMixinConfigPlugin {
    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (Boolean.getBoolean("nestworld.compatAe2.disable")) return false;
        if ("false".equals(System.getProperty("nestworld.compatAe2.craftPath"))) return false;
        if (CraftPathMixinPlugin.class.getClassLoader().getResource(targetClassName.replace('.', '/') + ".class") == null) return false;
        if (mixinClassName.endsWith("ProviderMixin")) return !"false".equals(System.getProperty("nestworld.compatAe2.craftBusySkip"));
        if (mixinClassName.endsWith(".CraftPathAdvCpuMixin")) {
            String sha = MixinProof.classSha(MixinProof.ADV_CPU.replace('.', '/'));
            if (!MixinProof.ADV_CPU_AUDITED_SHA.contains(sha)) {
                Ae2Compat.LOG.warn("[nestworld-compat-ae2] AdvancedAE CPU class is not the audited build (sha {}) — craft path hooks not applied", sha);
                return false;
            }
        }
        return true;
    }

    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        MixinProof.applied(targetClassName, mixinClassName, targetClass);
    }
}
