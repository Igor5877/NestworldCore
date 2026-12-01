package net.nestworld.compat.ae2.glue;

import appeng.me.Grid;
import appeng.parts.storagebus.StorageBusPart;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * AE2-UNPIN-001 BLOCK-CB-SYNC fixture (read/trigger only; rig): on MAIN, sends one vanilla neighbour update to the host of
 * a storage bus of a worker-owned grid, from the bus's target position — exactly what a block change next to the bus does.
 * Stock AE2 runs StorageBusPart.onNeighborChanged synchronously: right after the call the bus's pending update status is
 * set. Reports that status immediately after the call (under P(G)), whether the callback ran inline or was deferred.
 */
public final class BlockCallbackFixture {
    private BlockCallbackFixture() {}

    private static java.lang.reflect.Field statusField;

    public static String run(MinecraftServer server) {
        try {
            if (statusField == null) {
                statusField = StorageBusPart.class.getDeclaredField("updateStatus");
                statusField.setAccessible(true);
            }
            for (Grid g : java.util.List.copyOf(GridWorker.promotedGrids())) {
                for (StorageBusPart sb : java.util.List.copyOf(g.getMachines(StorageBusPart.class))) {
                    if (sb.getHost() == null || !(sb.getLevel() instanceof ServerLevel level)) continue;
                    var be = sb.getHost().getBlockEntity();
                    var d = sb.getSide();
                    BlockPos host = be.getBlockPos(), target = host.relative(d);
                    if (OwnedBlockCallbacks.ownedGrid(level, host, be) != g) continue;
                    var p = ((NwGrid) g).nw$p();
                    MainService.lockOnMain(g, p);
                    Object before;
                    try { before = statusField.get(sb); } finally { p.unlock(); }
                    if (!"NO_UPDATE".equals(String.valueOf(before))) continue;   // need a quiet bus to observe the callback
                    long inl = OwnedBlockCallbacks.syncInline.sum(), def = OwnedBlockCallbacks.deferredOwned.sum();
                    level.getBlockState(host).neighborChanged(level, host, level.getBlockState(target).getBlock(), target, false);
                    MainService.lockOnMain(g, p);
                    Object after;
                    try { after = statusField.get(sb); } finally { p.unlock(); }
                    return "blockcbfx host=" + host.toShortString() + " side=" + d + " grid=" + g.size() + " statusBefore=" + before
                            + " statusAfterCall=" + after + " inline=" + (OwnedBlockCallbacks.syncInline.sum() - inl)
                            + " deferred=" + (OwnedBlockCallbacks.deferredOwned.sum() - def)
                            + " STOCK-EQUIVALENT=" + (!"NO_UPDATE".equals(String.valueOf(after)));
                }
            }
            return "blockcbfx: no storage bus of a worker-owned grid found";
        } catch (Throwable t) {
            return "blockcbfx failed: " + t;
        }
    }
}
