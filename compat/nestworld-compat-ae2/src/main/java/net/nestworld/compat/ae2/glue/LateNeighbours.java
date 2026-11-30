package net.nestworld.compat.ae2.glue;

import appeng.me.Grid;
import appeng.parts.storagebus.StorageBusPart;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

/**
 * AE2-UNPIN-001 LATE-STORAGE-BUS (flag {@code lateStorageBus}, default OFF).
 *
 * <p>AE2's tick manager keeps ticking the parts of a grid whose chunk dropped below FULL (the chunk stays in memory,
 * its block entities do not tick). A storage bus there keeps working against the inventory it mounted earlier (or
 * NullInventory) exactly as stock AE2 does — nothing else can reach that target: block entities, entities and pipes only
 * tick in BE-ticking chunks, and a chunk below FULL is never adjacent to one.
 *
 * <p>Such a bus no longer refuses the whole grid. While its target chunk is below FULL its device tick is MAIN-serviced
 * ({@link MainServiced#part}: same thread and same code as pinned AE2; network operations through its handler stay under
 * P(G) like every other storage provider of an owned grid). The rest of the grid stays on the worker. MAIN re-checks the
 * target chunk before every phase of the grid ({@link #recheck}, from {@code GridWorker.ownedNow}); as soon as it is FULL
 * again the bus is unmarked, the participant cache is dropped and that phase runs model B, so the next computation
 * classifies the now-reachable target like any other neighbour (claimed / guarded / transit, or the grid stays B).
 * Nothing is skipped, deferred or force-loaded.
 */
public final class LateNeighbours {
    private LateNeighbours() {}

    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.lateStorageBus");

    private record Target(ResourceKey<Level> dim, int cx, int cz, boolean mounted) {}
    /** Identity keys (AE2 parts do not override equals/hashCode); entries removed on recheck / grid change. */
    private static final Map<StorageBusPart, Target> MARKED = new ConcurrentHashMap<>();
    static final LongAdder acceptedNull = new LongAdder(), acceptedMounted = new LongAdder(), mainTicks = new LongAdder(),
            returnedFull = new LongAdder(), droppedGone = new LongAdder();
    static volatile String lastHeld = "-", lastReturn = "-";

    /** MAIN, participant computation: storage bus {@code bus} faces {@code np} in a chunk that is not FULL. */
    static boolean accept(StorageBusPart bus, ServerLevel level, BlockPos np) {
        if (!ON) return false;
        var held = bus.getInternalHandler();
        boolean mounted = !(held instanceof appeng.me.storage.NullInventory);
        if (mounted) {
            acceptedMounted.increment();
            lastHeld = held == null ? "null" : held.getClass().getName();
        } else acceptedNull.increment();
        MARKED.put(bus, new Target(level.dimension(), np.getX() >> 4, np.getZ() >> 4, mounted));
        return true;
    }

    /** Any thread, per device tick: is this part a marked storage bus (device tick served on MAIN)? */
    static boolean mainServiced(Object part) {
        if (MARKED.isEmpty() || !(part instanceof StorageBusPart sb) || !MARKED.containsKey(sb)) return false;
        mainTicks.increment();
        return true;
    }

    /** MAIN, before every phase of {@code grid}: a marked bus of this grid whose target chunk is FULL again (or that left
     *  the grid) is unmarked; non-null return = this phase must run model B and the participants be recomputed. */
    static String recheck(Grid grid) {
        if (MARKED.isEmpty()) return null;
        String why = null;
        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        for (var it = MARKED.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            StorageBusPart bus = e.getKey();
            Grid g;
            try { g = bus.getMainNode().getGrid() instanceof Grid gg ? gg : null; } catch (RuntimeException destroyed) { g = null; }
            if (g == null || bus.getHost() == null) { it.remove(); droppedGone.increment(); continue; }   // part removed / no grid
            if (g != grid) continue;
            Target t = e.getValue();
            ServerLevel level = server == null ? null : server.getLevel(t.dim());
            if (level != null && level.getChunkSource().getChunkNow(t.cx(), t.cz()) == null) continue;   // still below FULL
            it.remove();
            returnedFull.increment();
            why = "late storage bus target chunk FULL again at " + t.dim().location() + " " + t.cx() + "," + t.cz();
            lastReturn = why;
        }
        return why;
    }

    static String status() {
        return "lateStorageBus{on=" + ON + " acceptedNull=" + acceptedNull.sum() + " acceptedMounted=" + acceptedMounted.sum()
                + " mainTicks=" + mainTicks.sum() + " returnedFull=" + returnedFull.sum() + " droppedGone=" + droppedGone.sum()
                + " marked=" + MARKED.size() + " lastHeld=" + lastHeld + " lastReturn=" + lastReturn + "}";
    }
}
