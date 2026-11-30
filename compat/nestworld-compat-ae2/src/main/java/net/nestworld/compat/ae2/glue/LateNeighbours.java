package net.nestworld.compat.ae2.glue;

import appeng.parts.storagebus.StorageBusPart;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * AE2-UNPIN-001 LATE-STORAGE-BUS (flag {@code lateStorageBus}, default OFF).
 *
 * <p>A storage bus whose target chunk is not loaded (not FULL) when the grid's participants are computed has nothing to
 * classify. AE2 15.4 {@code StorageBusPart.updateTarget} reads the target only when the target chunk is BE-ticking
 * ({@code Platform.areBlockEntitiesTicking}); until then the bus mounts {@code NullInventory} and touches nothing. Such a
 * bus no longer refuses the whole grid when it currently holds NullInventory (marked here, MAIN at compute). The only way
 * it can reach the target later is {@code updateTarget}; on the AE2 worker that call is guarded
 * ({@code StorageBusLateNeighbourMixin}): when the target chunk has become ticking, the call runs on MAIN through the
 * synchronous MAIN service (same thread that runs it in pinned mode; no tick of delay) and the grid is sent back to B so
 * the next computation classifies the now-loaded target like any other. A bus that already holds a real inventory keeps
 * the old refusal (its target was classified while loaded or is unknown).
 */
public final class LateNeighbours {
    private LateNeighbours() {}

    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.lateStorageBus");
    private static final Map<StorageBusPart, Boolean> MARKED = Collections.synchronizedMap(new WeakHashMap<>());
    static final LongAdder accepted = new LongAdder(), heldDelegateRefused = new LongAdder(), runtimeMain = new LongAdder(),
            runtimeRefused = new LongAdder(), runtimeStillUnloaded = new LongAdder();

    /** MAIN, participant computation: may this storage bus face an unloaded chunk without refusing the grid? */
    static boolean accept(StorageBusPart bus) {
        if (!ON) return false;
        if (!(bus.getInternalHandler() instanceof appeng.me.storage.NullInventory)) { heldDelegateRefused.increment(); return false; }
        MARKED.put(bus, Boolean.TRUE);
        accepted.increment();
        return true;
    }

    public static boolean marked(StorageBusPart bus) {
        return ON && MARKED.containsKey(bus);
    }

    /** Worker, inside {@code updateTarget} of a marked bus whose target chunk is now ticking: run it on MAIN. */
    public static void runOnMain(StorageBusPart bus, Supplier<Void> body) {
        appeng.api.networking.IGrid g = bus.getMainNode().getGrid();
        if (g instanceof appeng.me.Grid grid) GridWorker.requestDemotion(grid);
        try {
            MainService.call("ae2:storageBusLateTarget", body);
            runtimeMain.increment();
            MARKED.remove(bus);
        } catch (MainService.Refused r) {
            // cannot hand it to MAIN right now (kernel section): AE2's own "not ticking yet" answer for this call; the grid
            // is already demoted, MAIN runs the next updateTarget (counted, gate: 0 on the rig)
            runtimeRefused.increment();
            throw r;
        }
    }

    static String status() {
        return "lateStorageBus{on=" + ON + " accepted=" + accepted.sum() + " heldDelegateRefused=" + heldDelegateRefused.sum()
                + " runtimeMain=" + runtimeMain.sum() + " runtimeRefused(must be 0)=" + runtimeRefused.sum()
                + " runtimeStillUnloaded=" + runtimeStillUnloaded.sum() + " marked=" + MARKED.size() + "}";
    }
}
