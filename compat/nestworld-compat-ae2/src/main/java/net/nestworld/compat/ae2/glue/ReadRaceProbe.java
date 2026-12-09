package net.nestworld.compat.ae2.glue;

import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;
import appeng.me.Grid;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Items;

/**
 * AE2-CUBEWARPER-MODEL-A-001 TEST-ONLY probe (rig flag {@code testReadRaceProbe=N}): every server tick, on MAIN, for every
 * grid of more than 50 nodes: N whole-network listings ({@code NetworkStorage.getAvailableStacks}, what an open ME
 * terminal does each broadcast) and one crafting calculation start (what a player's craft request does), counting
 * exceptions and null keys. With MAIN-READ-SNAPSHOT these reads are serialised with the worker's grid phase; with
 * {@code -Dnestworld.compatAe2.mainReadSnapshot=false} they are not (negative control).
 */
public final class ReadRaceProbe {
    private ReadRaceProbe() {}
    static final int N = RigTools.integer("testReadRaceProbe", 0);
    /** Probe at every level's tick START too (inside MAIN's level loop, while overlapStart lets the worker run). */
    static final boolean PER_LEVEL = RigTools.flag("testReadRaceProbeLevel");
    static final LongAdder listings = new LongAdder(), listFailures = new LongAdder(), nullKeys = new LongAdder(),
            calcs = new LongAdder(), calcFailures = new LongAdder();
    static volatile String lastFailure = "-";

    public static boolean on() { return N > 0; }

    public static void levelTick(MinecraftServer server) {
        if (PER_LEVEL) tick(server);
    }

    public static void tick(MinecraftServer server) {
        if (N <= 0 || server.getTickCount() < 400) return;
        for (Grid g : appeng.hooks.ticking.TickHandler.instance().getGridList()) {
            if (g.size() < 50 || g.getPivot() == null) continue;
            for (int i = 0; i < N; i++) {
                listings.increment();
                try {
                    KeyCounter kc = g.getStorageService().getInventory().getAvailableStacks();
                    for (var e : kc) if (e.getKey() == null) nullKeys.increment();
                } catch (Throwable t) {
                    listFailures.increment();
                    lastFailure = t.toString();
                }
            }
            calcs.increment();
            try {
                var level = server.overworld();
                var f = g.getCraftingService().beginCraftingCalculation(level, () -> IActionSource.empty(),
                        AEItemKey.of(Items.STICK), 1, CalculationStrategy.REPORT_MISSING_ITEMS);
                f.cancel(true);
            } catch (Throwable t) {
                calcFailures.increment();
                lastFailure = t.toString();
            }
        }
    }

    public static String status() {
        return "readRaceProbe{n=" + N + " perLevel=" + PER_LEVEL + " mainReadSnapshot=" + GridWorker.MAIN_READ_SNAPSHOT + " listings=" + listings.sum()
                + " listFailures(must be 0)=" + listFailures.sum() + " nullKeys(must be 0)=" + nullKeys.sum() + " calcs=" + calcs.sum()
                + " calcFailures(must be 0)=" + calcFailures.sum() + " last=" + lastFailure + "}";
    }
}
