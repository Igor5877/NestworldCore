package net.nestworld.example.antipattern;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.nestworld.example.ExampleMod;

/**
 * ANTIPATTERN — do not copy. Every mistake the guide warns about, on purpose:
 * <ol>
 *   <li>static mutable state shared by all block entities ({@link #BINS}, a plain HashMap written from whatever thread
 *       loads a chunk and read on the server thread);</li>
 *   <li>cached references to OTHER block entities kept across ticks ({@link #TARGETS});</li>
 *   <li>a global {@code ServerTickEvent} handler that writes into block entities which tick elsewhere.</li>
 * </ol>
 */
public final class StaticNetworkRegistry {
    private static final Map<BlockPos, AntiBinBlockEntity> BINS = new HashMap<>();
    private static final Map<AntiBinBlockEntity, AntiBinBlockEntity> TARGETS = new HashMap<>();

    private StaticNetworkRegistry() {}

    static synchronized void add(AntiBinBlockEntity be) { BINS.put(be.getBlockPos(), be); }

    static synchronized void remove(AntiBinBlockEntity be) {
        BINS.remove(be.getBlockPos(), be);
        TARGETS.remove(be);
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        List<AntiBinBlockEntity> sources;
        synchronized (StaticNetworkRegistry.class) {
            sources = new ArrayList<>(BINS.values());
        }
        for (AntiBinBlockEntity src : sources) {
            if (!src.push || src.isRemoved()) continue;
            AntiBinBlockEntity dst = TARGETS.computeIfAbsent(src, StaticNetworkRegistry::findTarget);   // cached (wrong)
            if (dst == null) continue;
            for (int n = 0; n < 4; n++) move(src, dst);
        }
    }

    private static void move(AntiBinBlockEntity src, AntiBinBlockEntity dst) {
        boolean a = src.detector.enter(), b = dst.detector.enter();
        try {
            for (int slot = 0; slot < src.inventory.getSlots(); slot++) {
                ItemStack one = src.inventory.extractItem(slot, 1, true);
                if (one.isEmpty()) continue;
                ItemStack rest = net.minecraftforge.items.ItemHandlerHelper.insertItem(dst.inventory, one, true);
                if (!rest.isEmpty()) return;
                ItemStack taken = src.inventory.extractItem(slot, 1, false);
                ItemStack left = net.minecraftforge.items.ItemHandlerHelper.insertItem(dst.inventory, taken, false);
                if (!left.isEmpty()) src.inventory.insertItem(slot, left, false);
                src.moved++;
                return;
            }
        } finally {
            dst.detector.exit(b);
            src.detector.exit(a);
        }
    }

    private static AntiBinBlockEntity findTarget(AntiBinBlockEntity src) {
        if (src.getLevel() == null) return null;
        BlockPos start = src.getBlockPos();
        java.util.ArrayDeque<BlockPos> cables = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        seen.add(start);
        cables.add(start);
        int visited = 0;
        while (!cables.isEmpty() && visited <= 8) {
            BlockPos from = cables.poll();
            for (Direction d : Direction.values()) {
                BlockPos p = from.relative(d);
                if (!seen.add(p)) continue;
                var s = src.getLevel().getBlockState(p);
                if (s.is(ExampleMod.ANTI_BIN.get())) {
                    synchronized (StaticNetworkRegistry.class) {
                        return BINS.get(p);
                    }
                }
                if (s.is(ExampleMod.CABLE.get())) cables.add(p);
            }
            visited++;
        }
        return null;
    }
}
