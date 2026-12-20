package net.nestworld.compat.cucumber.gate;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Early fail-closed gate. Runs before any game class is loaded. Decides ACTIVE/INACTIVE once; ACTIVE applies every mixin of
 * the config (the config is "required" with defaultRequire=1, so a missing injection point aborts the start instead of a
 * partial patch); INACTIVE applies none.
 */
public final class CucumberMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOG = LogManager.getLogger("nestworld-compat-cucumber");
    /** Methods (name + exact descriptor) that must exist unchanged in the target class right before our mixin is applied. */
    private static final Map<String, List<String>> REQUIRED_METHODS = Map.of(
            "com.blakebr0.cucumber.crafting.TagMapper", List.of(
                    "onTagsUpdated(Lnet/minecraftforge/event/TagsUpdatedEvent;)V",
                    "reloadTagMappings()V",
                    "getItemForTag(Ljava/lang/String;)Lnet/minecraft/world/item/Item;",
                    "getItemStackForTag(Ljava/lang/String;I)Lnet/minecraft/world/item/ItemStack;",
                    "addTagToFile(Ljava/lang/String;Lcom/google/gson/JsonObject;Ljava/io/File;)Lnet/minecraft/world/item/Item;",
                    "addTagToFile(Ljava/lang/String;Lcom/google/gson/JsonObject;Ljava/io/File;Z)Lnet/minecraft/world/item/Item;",
                    "saveToFile(Lcom/google/gson/JsonObject;Ljava/io/File;)V",
                    "generateNewConfig(Ljava/io/File;)V"));
    private boolean active;

    @Override
    public void onLoad(String mixinPackage) {
        try {
            boolean dedicated = FMLLoader.getDist().isDedicatedServer();
            String version = null, jarSha = null;
            Map<String, String> classShas = Map.of();
            for (ModFileInfo mf : FMLLoader.getLoadingModList().getModFiles()) {
                if (mf.getMods().isEmpty() || !Gate.MOD.equals(mf.getMods().get(0).getModId())) continue;
                version = mf.getMods().get(0).getVersion().toString();
                jarSha = Gate.sha256(Files.readAllBytes(mf.getFile().getFilePath()));
                classShas = Gate.classShas(mf.getFile().getFilePath());
                break;
            }
            Gate.Decision d = Gate.decide(dedicated, version, jarSha, classShas);
            active = d.active();
            GateState.active = active;
            GateState.mode = active ? "ACTIVE" : "INACTIVE";
            GateState.reason = d.reason();
            LOG.info("[nestworld-compat-cucumber] startup gate {} — {}", GateState.mode, GateState.reason);
        } catch (Throwable t) {
            active = false;
            GateState.active = false;
            GateState.mode = "INACTIVE";
            GateState.reason = "gate failed: " + t;
            LOG.error("[nestworld-compat-cucumber] startup gate failed — addon INACTIVE", t);
        }
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return active; }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
        for (String t : myTargets)
            if (otherTargets.contains(t)) GateState.FOREIGN_TARGETS.add(t);
        if (!GateState.FOREIGN_TARGETS.isEmpty())
            LOG.warn("[nestworld-compat-cucumber] other mixin configs also target {}", GateState.FOREIGN_TARGETS);
    }

    @Override public List<String> getMixins() { return null; }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        List<String> req = REQUIRED_METHODS.get(targetClassName);
        if (req == null) return;
        for (String sig : req) {
            boolean found = false;
            for (MethodNode m : targetClass.methods)
                if (sig.equals(m.name + m.desc)) { found = true; break; }
            if (!found)
                throw new IllegalStateException("[nestworld-compat-cucumber] " + targetClassName + " lacks " + sig
                        + " — refusing a partial patch (gate said ACTIVE)");
        }
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        GateState.APPLIED.put(simple, targetClassName);
        LOG.info("[nestworld-compat-cucumber] applied {} -> {}", simple, targetClassName);
    }
}
