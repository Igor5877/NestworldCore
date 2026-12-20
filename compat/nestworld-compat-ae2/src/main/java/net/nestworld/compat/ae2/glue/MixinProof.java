package net.nestworld.compat.ae2.glue;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.tree.ClassNode;

/**
 * 0.10.10 WORKER-GATE: proof that the MAIN-service / guard mixins a role depends on were really APPLIED to the loaded
 * classes (recorded in the config plugins' {@code postApply}, i.e. on the transformed class), not only intended by flags.
 * For the crafting CPUs the proof additionally requires the merged wrapper handlers in the loaded class; the injection
 * itself is guaranteed by defaultRequire=1, and the transformed call sites are checked offline (mixin export). Written by the mixin transformer thread, read by MAIN (volatile / CHM).
 */
public final class MixinProof {
    private MixinProof() {}

    /** mixin class (simple name) → target class it was applied to. */
    static final Map<String, String> APPLIED = new ConcurrentHashMap<>();
    /** target class → call-site proof text ("ok" or why not). */
    static final Map<String, String> CALLSITES = new ConcurrentHashMap<>();

    static final String AE2_CPU = "appeng.crafting.execution.CraftingCpuLogic";
    static final String ADV_CPU = "net.pedroksl.advanced_ae.common.logic.AdvCraftingCPULogic";
    /** AdvancedAE CPU-coverage kill switch (default ON with the worker): {@code -Dnestworld.compatAe2.advCpuMainService=false}. */
    public static final boolean ADV_CPU_SWITCH = !"false".equals(System.getProperty("nestworld.compatAe2.advCpuMainService"));
    /** sha256 of the AUDITED AdvCraftingCPULogic.class (identical in AdvancedAE 1.3.5-1.20.1 and 1.3.6-1.20.1, jar diff
     *  2026-12-20); any other build ⇒ the CPU mixins are not applied ⇒ a grid with an AdvancedAE CPU stays on MAIN. */
    static final Set<String> ADV_CPU_AUDITED_SHA = Set.of("e6b7bb60ebef133ada86b5bcd40c68c2e4a505c8fe5d8631d9c734191c149b19");
    static volatile String advClassSha = "not probed";

    private static final java.util.concurrent.atomic.AtomicLong VERSION = new java.util.concurrent.atomic.AtomicLong();

    /** Changes whenever a mixin is recorded as applied (memo key of the eligibility verdicts). */
    static long version() { return VERSION.get(); }

    static void applied(String target, String mixin, ClassNode cls) {
        String simple = mixin.substring(mixin.lastIndexOf('.') + 1);
        APPLIED.put(simple, target);
        VERSION.incrementAndGet();
        // NOTE: postApply runs before MixinExtras' late injection pass, so the transformed call sites are NOT visible here;
        // injection itself is guaranteed by defaultRequire=1 (an injector that finds no target fails the class load).
        // Proof used instead: APPLIED (this hook) + the merged handler methods present in the LOADED class (handlers()).
        // The offline call-site count (mixin.debug.export + javap) is part of the rig evidence (§11).
    }

    /** Loaded class has the merged wrapper handlers (names end with nw$isBusy / nw$push); cached per class. */
    static String handlers(String className) {
        return CALLSITES.computeIfAbsent(className, c -> {
            try {
                Class<?> k = Class.forName(c, false, MixinProof.class.getClassLoader());
                int busy = 0, push = 0;
                for (var m : k.getDeclaredMethods()) {
                    if (m.getName().endsWith("nw$isBusy")) busy++;
                    if (m.getName().endsWith("nw$push")) push++;
                }
                return (busy >= 1 && push >= 1 ? "ok" : "FAILED") + " (handlers isBusy=" + busy + " push=" + push + ")";
            } catch (Throwable t) {
                return "FAILED (" + t + ")";
            }
        });
    }

    static boolean ae2CpuCovered() {
        if (!APPLIED.containsKey("CraftingCpuMainServiceMixin")) return false;
        if (GridWorker.CRAFT_GUARD && !(APPLIED.containsKey("CraftCpuIngressGuardMixin") && APPLIED.containsKey("CraftListenerIngressGuardMixin"))) return false;
        return handlers(AE2_CPU).startsWith("ok");
    }

    /** null ⇒ the AdvancedAE CPU's provider calls and its MAIN-side writes are covered (all mixins applied, audited bytes). */
    static String advCpuCoverage() {
        if (!ADV_CPU_SWITCH) return "-Dnestworld.compatAe2.advCpuMainService=false";
        if (!ADV_CPU_AUDITED_SHA.contains(advClassSha)) return "AdvCraftingCPULogic build not audited (sha " + advClassSha + ")";
        if (!APPLIED.containsKey("AdvCraftingCpuMainServiceMixin")) return "AdvCraftingCpuMainServiceMixin not applied";
        String cs = handlers(ADV_CPU);
        if (!cs.startsWith("ok")) return "AdvCraftingCPULogic wrappers: " + cs;
        if (GridWorker.CRAFT_GUARD) {
            for (String g : new String[] { "AdvCpuIngressGuardMixin", "AdvCpuClusterIngressGuardMixin", "AdvCpuLogicIngressGuardMixin" })
                if (!APPLIED.containsKey(g)) return g + " not applied";
        }
        return null;
    }

    /** sha256 of a class file as a classpath resource; "absent" / "error …". Called by the mixin plugin (no class loading). */
    static String classSha(String internalName) {
        try (var in = MixinProof.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
            if (in == null) return "absent";
            var md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(in.readAllBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "error " + e;
        }
    }

    static String status() {
        return "mixinProof{applied=" + new java.util.TreeMap<>(APPLIED).keySet() + " callSites=" + CALLSITES + " advCpuSha=" + advClassSha
                + " ae2CpuCovered=" + ae2CpuCovered() + " advCpuCoverage=" + (advCpuCoverage() == null ? "ACTIVE" : advCpuCoverage()) + "}";
    }
}
