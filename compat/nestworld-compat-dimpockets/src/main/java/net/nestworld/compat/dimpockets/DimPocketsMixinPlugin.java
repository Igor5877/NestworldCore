package net.nestworld.compat.dimpockets;

import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Fail-closed gate: the mixin exists only for the audited Dimensional Pockets II jar (version + sha256). */
public final class DimPocketsMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOG = LogManager.getLogger("nestworld-compat-dimpockets");
    static final String MOD = "dimensionalpocketsii", VERSION = "9.1.0.0",
            SHA256 = "c5ed094da15f9153b1f664574b53270bfe64db9b312df7bc098520b79d2cc900";
    private boolean active;

    @Override
    public void onLoad(String mixinPackage) {
        try {
            for (ModFileInfo mf : FMLLoader.getLoadingModList().getModFiles()) {
                if (mf.getMods().isEmpty() || !MOD.equals(mf.getMods().get(0).getModId())) continue;
                String version = mf.getMods().get(0).getVersion().toString();
                String sha;
                try (InputStream in = Files.newInputStream(mf.getFile().getFilePath())) {
                    sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));
                }
                active = VERSION.equals(version) && SHA256.equals(sha);
                GateState.gate = active ? "PASS (" + MOD + " " + version + ")"
                        : "FAIL: " + MOD + " " + version + " sha256 " + sha + " is not the audited build — addon inactive";
                LOG.info("[nestworld-compat-dimpockets] startup gate {}", GateState.gate);
                return;
            }
            LOG.info("[nestworld-compat-dimpockets] {} not loaded — addon inactive", MOD);
        } catch (Throwable t) {
            active = false;
            LOG.error("[nestworld-compat-dimpockets] startup gate failed — addon inactive", t);
        }
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return active; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
