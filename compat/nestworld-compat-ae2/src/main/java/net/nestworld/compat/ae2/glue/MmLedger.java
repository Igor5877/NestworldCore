package net.nestworld.compat.ae2.glue;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

/** Read-only MM ledger: per molecular center/pattern slot the autocrafter's cumulative crafts (PatternConfig.totalCrafts)
 *  and the server tick, so OFF/ON runs on the same world copy compare crafts executed per tick (items consumed/produced). */
public final class MmLedger {
    private MmLedger() { }

    public static String render(MinecraftServer server) {
        Map<String, Long> rows = new TreeMap<>();
        long sum = 0; int centers = 0;
        try {
            for (ServerLevel level : server.getAllLevels())
                for (long cp : level.getForcedChunks()) {
                    LevelChunk ch = level.getChunkSource().getChunkNow(ChunkPos.getX(cp), ChunkPos.getZ(cp));
                    if (ch == null) continue;
                    for (BlockEntity be : ch.getBlockEntities().values()) {
                        if (!be.getClass().getName().equals("com.atir.molecularmanipulator.blockentity.MolecularCenterBlockEntity")) continue;
                        centers++;
                        Object crafter = be.getClass().getMethod("getAutoCrafter").invoke(be);
                        Field cf = crafter.getClass().getDeclaredField("configs"); cf.setAccessible(true);
                        Map<?, ?> configs = (Map<?, ?>) cf.get(crafter);
                        for (var e : configs.entrySet()) {
                            Field t = e.getValue().getClass().getDeclaredField("totalCrafts"); t.setAccessible(true);
                            long n = t.getLong(e.getValue()); sum += n;
                            rows.put(level.dimension().location() + " " + be.getBlockPos().toShortString() + " slot" + e.getKey(), n);
                        }
                    }
                }
        } catch (Throwable t) {
            return "mmLedger error " + t;
        }
        StringBuilder b = new StringBuilder("mmLedger tick=" + server.getTickCount() + " centers=" + centers + " configs=" + rows.size() + " totalCrafts=" + sum);
        rows.forEach((k, v) -> b.append("\n  ").append(k).append(' ').append(v));
        return b.toString();
    }
}
