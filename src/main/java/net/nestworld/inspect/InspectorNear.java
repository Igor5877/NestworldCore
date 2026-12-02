package net.nestworld.inspect;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.nestworld.region.BlockEntityExecutionDomain;
import net.nestworld.region.BlockEntityGroups;
import net.nestworld.region.NestworldDimensionRegion;
import net.nestworld.region.NestworldPins;
import net.nestworld.region.NestworldRegionSystem;
import net.nestworld.region.WorldGrid;
import net.nestworld.region.WorldRegion;

/**
 * "Near" view for the world overlay: which region owns each chunk around the player, which chunks are border band,
 * and which execution domain each loaded block entity resolves to, with the reason (moved from the former server half
 * of the nestworld_inspector mod — CoreBridge/ServerInspector — into the Core; same precedence and caps).
 *
 * <p>Threading: MAIN only, on explicit request (at most once per second per player, radius ≤ {@link #MAX_RADIUS}).
 * Cost measured on the former mod: r=8 with 680 BEs ≈ 2–3 ms. A chunk whose BE map is being mutated concurrently by
 * a region thread is skipped for that round. Caps: {@link #MAX_BES} BEs, {@link #MAX_TYPES} distinct types.
 */
final class InspectorNear {
    private InspectorNear() {}

    static final int MAX_RADIUS = 8, DEFAULT_RADIUS = 4, MAX_BES = 4096, MAX_TYPES = 1024, NONE = Integer.MIN_VALUE;
    /** Reason codes (same numbering as the former mod's Snapshot). */
    static final byte R_INTERIOR = 0, R_BORDER_BAND = 1, R_NO_REGION = 2, R_TYPE_PIN = 3, R_MOD_PIN = 4, R_POSITION_PIN = 5,
            R_CASCADE_SAFE = 6, R_UNEXPLAINED = 7, R_UNMANAGED = 8, R_ERROR = 9;

    /**
     * {dim, cx, cz, r, managed, band, chunks: int[] (regionId per chunk, x-major, NONE = Integer.MIN_VALUE),
     *  flags: byte[] (bit0 band, bit1 loaded), types: [str], be: long[] pos, bt: int[] type index, bd: int[] domain region
     *  (NONE = MAIN), br: byte[] reason, bg: int[] group size, truncated}
     */
    static CompoundTag collect(ServerPlayer player, int requestedRadius) {
        CompoundTag t = new CompoundTag();
        if (player == null) return t;
        ServerLevel level = player.serverLevel();
        int radius = Math.max(1, Math.min(MAX_RADIUS, requestedRadius <= 0 ? DEFAULT_RADIUS : requestedRadius));
        int ccx = player.chunkPosition().x, ccz = player.chunkPosition().z;
        t.putString("dim", level.dimension().location().toString());
        t.putInt("cx", ccx);
        t.putInt("cz", ccz);
        t.putInt("r", radius);
        t.putInt("band", net.nestworld.region.NestworldTuning.BORDER_BAND_CHUNKS);
        NestworldRegionSystem sys = NestworldRegionSystem.isInitialised() ? NestworldRegionSystem.get() : null;
        NestworldDimensionRegion dr = sys == null || !sys.isManagedLevel(level) ? null : sys.getDimensionRegion(level);
        WorldGrid grid = dr == null ? null : dr.getGrid();
        t.putBoolean("managed", grid != null);
        NestworldPins pins = sys == null ? null : sys.getPins();
        Set<String> beIds = pins == null ? Set.of() : new HashSet<>(pins.beList());
        Set<String> mods = pins == null ? Set.of() : new HashSet<>(pins.modList());
        int side = 2 * radius + 1;
        int[] chunks = new int[side * side];
        byte[] flags = new byte[side * side];
        List<String> types = new ArrayList<>();
        Map<String, Integer> typeIdx = new HashMap<>();
        Map<String, Integer> typeFlags = new HashMap<>();
        List<long[]> rows = new ArrayList<>();   // {pos, typeIdx, domain, reason, group}
        boolean truncated = false;
        int i = 0;
        for (int cx = ccx - radius; cx <= ccx + radius; cx++) {
            for (int cz = ccz - radius; cz <= ccz + radius; cz++, i++) {
                WorldRegion region = grid == null ? null : grid.getRegionForChunk(cx, cz);
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                byte f = 0;
                if (region != null && region.isInBorderBand(cx, cz)) f |= 1;
                if (chunk != null) f |= 2;
                chunks[i] = region == null ? NONE : region.getId();
                flags[i] = f;
                if (chunk == null || truncated) continue;
                List<BlockEntity> bes;
                try {
                    Map<BlockPos, BlockEntity> m = chunk.getBlockEntities();
                    synchronized (m) { bes = new ArrayList<>(m.values()); }
                } catch (RuntimeException ex) {
                    continue;
                }
                for (BlockEntity be : bes) {
                    if (be == null || be.isRemoved()) continue;
                    if (rows.size() >= MAX_BES) { truncated = true; break; }
                    ResourceLocation key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
                    String type = key == null ? "?" : key.toString();
                    Integer ti = typeIdx.get(type);
                    if (ti == null) {
                        if (types.size() >= MAX_TYPES) { truncated = true; continue; }
                        ti = types.size();
                        types.add(type);
                        typeIdx.put(type, ti);
                    }
                    rows.add(describe(level, be.getBlockPos(), type, ti, region, grid, pins, beIds, mods, typeFlags));
                }
            }
        }
        t.putIntArray("chunks", chunks);
        t.putByteArray("flags", flags);
        ListTag tl = new ListTag();
        for (String s : types) tl.add(StringTag.valueOf(s));
        t.put("types", tl);
        long[] pos = new long[rows.size()];
        int[] bt = new int[rows.size()], bd = new int[rows.size()], bg = new int[rows.size()];
        byte[] br = new byte[rows.size()];
        for (int k = 0; k < rows.size(); k++) {
            long[] r = rows.get(k);
            pos[k] = r[0];
            bt[k] = (int) r[1];
            bd[k] = (int) r[2];
            br[k] = (byte) r[3];
            bg[k] = (int) r[4];
        }
        t.putLongArray("be", pos);
        t.putIntArray("bt", bt);
        t.putIntArray("bd", bd);
        t.putByteArray("br", br);
        t.putIntArray("bg", bg);
        t.putBoolean("truncated", truncated);
        return t;
    }

    private static long[] describe(ServerLevel level, BlockPos pos, String type, int ti, WorldRegion chunkRegion, WorldGrid grid,
            NestworldPins pins, Set<String> beIds, Set<String> mods, Map<String, Integer> typeFlags) {
        long[] g = BlockEntityGroups.groupOf(level, pos);
        int group = g == null ? 0 : g.length;
        if (grid == null) return new long[] {pos.asLong(), ti, NONE, R_UNMANAGED, group};
        int domain;
        try {
            BlockEntityExecutionDomain.Domain d = BlockEntityExecutionDomain.resolveBlockEntityExecutionDomain(level, pos, type);
            WorldRegion r = d == null ? null : d.region();
            domain = r == null ? NONE : r.getId();
        } catch (Throwable e) {
            return new long[] {pos.asLong(), ti, NONE, R_ERROR, group};
        }
        // the Core's own precedence (NestworldDimensionRegion.blockEntityPolicy), cross-checked with the resolved domain
        byte reason;
        int expected;
        int gridId = chunkRegion == null ? NONE : chunkRegion.getId();
        int tp = typeFlags.computeIfAbsent(type, x -> (pins != null && pins.isBePinned(x) ? 1 : 0)
                | (pins != null && pins.isCascadeSafeBe(x) ? 2 : 0));
        if ((tp & 1) != 0) {
            int c = type.indexOf(':');
            reason = beIds.contains(type) ? R_TYPE_PIN : mods.contains(c < 0 ? "minecraft" : type.substring(0, c)) ? R_MOD_PIN : R_TYPE_PIN;
            expected = NONE;
        } else if (pins != null && pins.isBePositionPinned(level.dimension(), pos.asLong())) {
            reason = R_POSITION_PIN;
            expected = NONE;
        } else if ((tp & 2) != 0) {
            reason = R_CASCADE_SAFE;
            expected = gridId;
        } else if (chunkRegion == null) {
            reason = R_NO_REGION;
            expected = NONE;
        } else if (chunkRegion.isInBorderBand(pos.getX() >> 4, pos.getZ() >> 4)) {
            reason = R_BORDER_BAND;
            expected = NONE;
        } else {
            reason = R_INTERIOR;
            expected = gridId;
        }
        if (expected != domain) reason = R_UNEXPLAINED;
        return new long[] {pos.asLong(), ti, domain, reason, group};
    }
}
