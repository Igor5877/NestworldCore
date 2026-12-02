package net.nestworld.compat.ae2.glue;

import appeng.blockentity.crafting.CraftingBlockEntity;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.util.Platform;
import java.util.ArrayList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/**
 * AE2-PIN-LEAK-001 D4a: teardown bodies run by {@link ClusterTeardownCoordinator}, operating on the CAPTURED cluster
 * (never on a requester's cluster field at delivery time — a requester such as a crafting core can already belong to a
 * re-formed cluster by then). Faithful port of AE2 15.4.10 {@code CraftingBlockEntity.breakCluster} (version-locked by
 * the addon's AE2 manifest gate; a later admitted release must leave CraftingBlockEntity — a mixin target — unchanged,
 * see StartupGate); the only change: each {@code Platform.spawnDrops} becomes an exactly-once drop intent.
 */
public final class ClusterTeardownPorts {
    private ClusterTeardownPorts() {
    }

    /**
     * AE2-TEARDOWN-OVERRIDE-001: stock {@code CraftingCPUCluster.breakCluster} is {@code getCore().breakCluster()} — a
     * VIRTUAL call, so a crafting core whose class overrides {@code CraftingBlockEntity.breakCluster} decides what happens
     * (molecularmanipulator's OmniComputationCoreBlockEntity: a guarded no-op while it retires its CPUs on chunk unload /
     * removal). The coordinator keeps the claim and the domain; WHAT it runs for such a core is the core's own
     * {@code breakCluster()}. {@code -Dnestworld.compatAe2.teardownHonorOverrides=false} = old port-only behaviour
     * (negative control only).
     */
    public static final boolean HONOR_OVERRIDES =
            !"false".equalsIgnoreCase(net.nestworld.compat.ae2.glue.RigTools.property("teardownHonorOverrides", "true"));

    private static final ClassValue<Boolean> OVERRIDES_BREAK_CLUSTER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("breakCluster").getDeclaringClass() != CraftingBlockEntity.class;
            } catch (Throwable t) {
                return Boolean.FALSE;
            }
        }
    };

    /** The cluster whose teardown is being executed through the core's own (overridden) breakCluster on this thread. */
    private static final ThreadLocal<CraftingCPUCluster> OVERRIDE_DISPATCH = new ThreadLocal<>();

    /** Depth of {@code LevelChunk.clearAllBlockEntities} on this thread (chunk unload); diagnostics only (trigger label). */
    private static final ThreadLocal<int[]> UNLOAD_DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    public static boolean overridesBreakCluster(CraftingBlockEntity core) {
        return core != null && HONOR_OVERRIDES && OVERRIDES_BREAK_CLUSTER.get(core.getClass());
    }

    /** True while {@code cluster} is being torn down through its core's overridden breakCluster on this thread. */
    public static boolean inOverrideDispatch(CraftingCPUCluster cluster) {
        return cluster != null && OVERRIDE_DISPATCH.get() == cluster;
    }

    public static void enterChunkUnload() {
        UNLOAD_DEPTH.get()[0]++;
    }

    public static void exitChunkUnload() {
        UNLOAD_DEPTH.get()[0]--;
    }

    /**
     * Teardown transition for a core that overrides breakCluster: exactly what stock AE2 runs ({@code core.breakCluster()},
     * virtual), on the thread/domain the coordinator selected. The override's {@code super.breakCluster()} re-enters the
     * {@code CraftingBlockEntity.breakCluster} wrapper, which recognises the claimed cluster and runs the port inline.
     * If the override decided to do nothing (cluster not destroyed), the claim is released so a later request for the
     * same cluster behaves as in stock (where a no-op breakCluster leaves the cluster intact).
     */
    public static void craftingOverrideBreakCluster(CraftingBlockEntity core, CraftingCPUCluster cluster) {
        var k = Ae2Compat.COUNTERS;
        if (core.getCluster() != cluster) {
            // the core already belongs to another cluster (re-formation): keep the D4a captured-cluster port
            k.tdOverrideStale.increment();
            craftingBreakCluster(core, cluster);
            return;
        }
        k.tdOverrideDispatched.increment();
        CraftingCPUCluster prev = OVERRIDE_DISPATCH.get();
        OVERRIDE_DISPATCH.set(cluster);
        try {
            core.breakCluster();
        } finally {
            if (prev == null) OVERRIDE_DISPATCH.remove();
            else OVERRIDE_DISPATCH.set(prev);
        }
        if (!cluster.isDestroyed()) {
            k.tdOverrideNoop.increment();
            if ((Object) cluster instanceof NwCluster c) c.nw$releaseTeardown();
        }
    }

    /** Why the cluster is torn down (diagnostics only, never a decision). */
    static String trigger(CraftingBlockEntity requester, Level level) {
        if (level == null) return "unknown";
        MinecraftServer server = level.getServer();
        if (server != null && !server.isRunning()) return "server-stop";
        if (UNLOAD_DEPTH.get()[0] > 0) return "chunk-unload";
        try {
            BlockPos pos = requester.getBlockPos();
            if (level.getBlockState(pos).getBlock() != requester.getBlockState().getBlock()
                    || level.getBlockEntity(pos) != requester) return "block-removed";
            return "structure-invalid";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /** {@code CraftingBlockEntity.breakCluster} of {@code requester} for the captured {@code cluster}. */
    public static void craftingBreakCluster(CraftingBlockEntity requester, CraftingCPUCluster cluster) {
        cluster.cancelJob();
        var inv = cluster.craftingLogic.getInventory();
        Level level = requester.getLevel();

        // Drop stacks
        var places = new ArrayList<BlockPos>();
        for (var blockEntity : (Iterable<CraftingBlockEntity>) cluster::getBlockEntities) {
            if (requester == blockEntity) {
                places.add(requester.getBlockPos());
            } else {
                for (var d : Direction.values()) {
                    var p = blockEntity.getBlockPos().relative(d);
                    if (level.isEmptyBlock(p)) {
                        places.add(p);
                    }
                }
            }
        }

        if (places.isEmpty()) {
            throw new IllegalStateException(cluster + " does not contain any kind of blocks, which were destroyed.");
        }

        long nStacks = 0, nItems = 0;
        for (var entry : inv.list) {
            var position = Util.getRandom(places, level.getRandom());
            var stacks = new ArrayList<ItemStack>();
            entry.getKey().addDrops(entry.getLongValue(), stacks, level, position);
            nStacks += stacks.size();
            for (ItemStack st : stacks) nItems += st.getCount();
            ClusterTeardownCoordinator.drop(level, position, stacks, () -> Platform.spawnDrops(level, position, stacks));
        }
        if (nStacks > 0) reportDrop(requester, cluster, level, nStacks, nItems);

        inv.clear(); // Ensure items only ever get dropped once

        cluster.destroy();
    }

    /** AE2-TEARDOWN-OVERRIDE-001 visibility: one WARN per teardown that drops a CPU inventory into the world. */
    private static void reportDrop(CraftingBlockEntity requester, CraftingCPUCluster cluster, Level level, long stacks, long items) {
        var k = Ae2Compat.COUNTERS;
        String trig = trigger(requester, level);
        k.tdDropTeardowns.increment();
        k.tdDropStacks.add(stacks);
        k.tdDropItems.add(items);
        if ("chunk-unload".equals(trig) || "server-stop".equals(trig)) k.tdDropOnUnloadOrStop.increment();
        CraftingBlockEntity core = ((net.nestworld.compat.ae2.mixin.CraftingCPUClusterAccessor) (Object) cluster).nw$getCore();
        String coreClass = (core != null ? core : requester).getClass().getName();
        String dim = level.dimension().location().toString();
        BlockPos pos = requester.getBlockPos();
        Ae2Compat.LOG.warn("[nestworld-compat-ae2] cluster teardown dropped {} stacks / {} items at {} {} (trigger={}, core={})",
                stacks, items, dim, pos.toShortString(), trig, coreClass);
        if (DiagJournal.active()) {
            DiagJournal.offer("CLUSTER_TEARDOWN_DROP", null, null, stacks, items, level, pos, coreClass, "trigger=" + trig);
        }
    }
}
