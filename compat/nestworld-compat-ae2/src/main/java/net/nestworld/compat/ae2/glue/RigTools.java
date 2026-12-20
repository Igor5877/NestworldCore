package net.nestworld.compat.ae2.glue;

import java.util.List;
import java.util.TreeSet;

/**
 * Master switch for every TEST-ONLY / rig-only instrument of this addon: such a flag has an effect only when
 * {@code -Dnestworld.compatAe2.rigTools=true} is ALSO set. A stray rig flag on a real server is inert and named in one
 * startup line ({@link #startupLine}). Pure Java: used by the mixin config plugins as well.
 */
public final class RigTools {
    private RigTools() {}
    public static final boolean MASTER = Boolean.getBoolean("nestworld.compatAe2.rigTools");

    /** Flags (after the {@code nestworld.compatAe2.} prefix) that are rig-only. */
    public static final List<String> RIG_FLAGS = List.of(
            "testCraftLoad", "testCraftLoadCpus", "testCraftLoadStartTick", "testIfaceLoseOne", "testNoIfacePartGuard",
            "testSophLoseOne", "testTransitLoseOne", "unpinTestCoveredTypes", "teardownHonorOverrides",
            "writeDetector", "ifaceLedger", "sophLedger", "pinnedEntryCensus", "mekInterplayCensus", "ae2LockWaitLog",
            "stallDump", "fixtures", "costFixtures", "appliedEnhFixtures", "molecularRecipeTokenFixtures",
            "molecularRecipeReplayShapeDump", "testReadRaceProbe", "testReadRaceProbeLevel", "testTerminalProbe",
            // 0.10.10
            "testAllowlistRemove", "testCraftKeyFault", "advCpuCensus", "testGateRefuse", "testManifestProblem", "testOwnershipDrop");

    public static boolean flag(String name) {
        return MASTER && Boolean.getBoolean("nestworld.compatAe2." + name);
    }

    public static String property(String name, String def) {
        return MASTER ? System.getProperty("nestworld.compatAe2." + name, def) : def;
    }

    public static Integer integer(String name, int def) {
        return MASTER ? Integer.getInteger("nestworld.compatAe2." + name, def) : def;
    }

    /** One line: which rig flags are set and whether they are active. Null when none is set. */
    public static String startupLine() {
        TreeSet<String> set = new TreeSet<>();
        for (String f : RIG_FLAGS) if (System.getProperty("nestworld.compatAe2." + f) != null) set.add(f + "=" + System.getProperty("nestworld.compatAe2." + f));
        if (set.isEmpty() && !MASTER) return null;
        return MASTER ? "RIG TOOLS ACTIVE (rigTools=true; test copies only, never on a real server): " + set
                : "rig-only flags set but INERT (no -Dnestworld.compatAe2.rigTools=true): " + set;
    }
}
