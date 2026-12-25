package net.nestworld.inspector.client;

import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.nestworld.inspector.model.Views;

/** Client thread only. Local blocks fill gaps in the server snapshot, never infer ownership. */
final class Machines {
    static int radius = 4, filter;
    static String query = "";
    static final String[] FILTERS = {"all", "main", "region", "unknown"};
    static Views.Near source;
    static List<Views.Be> rows = List.of();
    static int local;
    private static String lastQuery;
    private static int lastFilter;
    private static List<Views.Be> visible = List.of();

    static boolean unknown(Views.Be b) { return b.reason() >= 8; }
    static String domain(Views.Be b) {
        return unknown(b) ? "?" : b.domain() == Views.NONE ? "MAIN" : "R#" + b.domain();
    }
    static boolean matches(Views.Be b, int mode, String search) {
        int kind = unknown(b) ? 3 : b.domain() == Views.NONE ? 1 : 2;
        return (mode == 0 || mode == kind) && b.type().contains(search);
    }
    static List<Views.Be> filtered() {
        if (!query.equals(lastQuery) || filter != lastFilter) {
            String needle = query.strip().toLowerCase(Locale.ROOT);
            visible = rows.stream().filter(b -> matches(b, filter, needle)).toList();
            lastQuery = query;
            lastFilter = filter;
        }
        return visible;
    }
    static void update(Minecraft mc, Views.Near near) {
        if (near == source) return;
        source = near;
        lastQuery = null;
        local = 0;
        if (near == null) { rows = visible = List.of(); return; }
        var all = new ArrayList<>(near.bes());
        Set<Long> seen = new HashSet<>();
        for (var b : all) seen.add(b.pos());
        var level = mc.level;
        for (int x = near.cx()-near.r(); x <= near.cx()+near.r(); x++) {
            for (int z = near.cz()-near.r(); z <= near.cz()+near.r(); z++) {
                var chunk = level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
                if (chunk == null) continue;
                for (var be : chunk.getBlockEntities().values()) {
                    long pos = be.getBlockPos().asLong();
                    if (be.isRemoved() || !seen.add(pos)) continue;
                    var key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
                    all.add(new Views.Be(pos, String.valueOf(key), Views.NONE, (byte)10, 0));
                    local++;
                }
            }
        }
        var center = mc.player.position();
        all.sort(Comparator.comparingDouble(b -> BlockPos.of(b.pos()).distToCenterSqr(center)));
        rows = all;
    }
}
