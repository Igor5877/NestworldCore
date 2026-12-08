package net.nestworld.compat.ae2.glue;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.forgespi.language.IModInfo;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

/**
 * Version-scoped fixes of upstream AE2 bugs (owner rule 2026-12-06: mod-specific fixes live in an addon, never in Core).
 * Independent of the startup gate and of every flag: a fix applies exactly when its bytecode precondition holds.
 *
 * <p>AE2-IBLOCKTOOL-USEON-001 (AE2 15.4.12): see {@code fixes.mixin.BlockToolDispenseUseOnMixin}. Precondition: the loaded
 * AE2 is 15.4.12 AND {@code appeng.hooks.IBlockTool} declares {@code useOn(UseOnContext)} and no {@code m_6225_} (the
 * shipped 15.4.12 jar). 15.4.10 / 15.4.11 (interface method {@code m_6225_}) never get the mixin.
 * Kill switch: {@code -Dnestworld.compatAe2.upstreamFixes=false}.
 */
public final class UpstreamFixes implements IMixinConfigPlugin {
    static final String USE_ON_DESC = "(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;";
    static final Set<String> BLOCK_TOOL_VERSIONS = Set.of("15.4.12");
    public static final LongAdder blockToolBridged = new LongAdder();
    private static volatile Boolean blockToolBroken;
    static volatile String blockToolWhy = "not evaluated";

    public static boolean enabled() {
        return !"false".equals(System.getProperty("nestworld.compatAe2.upstreamFixes"));
    }

    /** True only for the broken shipped 15.4.12 interface. Never throws (fail-closed: false). */
    public static boolean blockToolUseOnBroken() {
        Boolean b = blockToolBroken;
        if (b != null) return b;
        boolean r = false;
        try {
            String v = ae2Version();
            if (!BLOCK_TOOL_VERSIONS.contains(v)) {
                blockToolWhy = "AE2 " + v + " not in " + BLOCK_TOOL_VERSIONS;
            } else {
                ClassNode cn = MixinService.getService().getBytecodeProvider().getClassNode("appeng.hooks.IBlockTool");
                boolean useOn = false, srg = false;
                for (MethodNode m : cn.methods) {
                    if (m.desc.equals(USE_ON_DESC) && m.name.equals("useOn")) useOn = true;
                    if (m.desc.equals(USE_ON_DESC) && m.name.equals("m_6225_")) srg = true;
                }
                r = useOn && !srg;
                blockToolWhy = "AE2 " + v + " IBlockTool{useOn=" + useOn + " m_6225_=" + srg + "}";
            }
        } catch (Throwable t) {
            blockToolWhy = "probe failed: " + t;
            r = false;
        }
        blockToolBroken = r;
        return r;
    }

    static String ae2Version() {
        for (var mf : FMLLoader.getLoadingModList().getModFiles()) {
            for (IModInfo mi : mf.getMods()) if (mi.getModId().equals("ae2")) return mi.getVersion().toString();
        }
        return "absent";
    }

    public static String status() {
        return "upstreamFixes{on=" + enabled() + " AE2-IBLOCKTOOL-USEON-001 applied=" + (enabled() && Boolean.TRUE.equals(blockToolBroken))
                + " (" + blockToolWhy + ") bridged=" + blockToolBridged.sum() + "}";
    }

    // ---------------------------------------------------------------- IMixinConfigPlugin

    @Override
    public void onLoad(String mixinPackage) {
        if (enabled() && blockToolUseOnBroken()) {
            Ae2Compat.LOG.warn("[nestworld-compat-ae2] AE2-IBLOCKTOOL-USEON-001: {} — dispenser use of entropy manipulator / "
                    + "color applicator bridged to Item.useOn (upstream AE2 15.4.12 bug)", blockToolWhy);
        }
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!enabled()) return false;
        if (mixinClassName.endsWith(".BlockToolDispenseUseOnMixin")) return blockToolUseOnBroken();
        return false;
    }

    @Override
    public String getRefMapperConfig() { return null; }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() { return null; }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
