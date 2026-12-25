package net.nestworld.inspector.gui.game;

import com.mojang.blaze3d.platform.NativeImage;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.gui.logic.Terrain;

/**
 * The ground under the load map, in the colours of the game's own maps: only chunks this client has loaded anyway. They
 * are read while the map is open, a few per frame, and kept until the player leaves the server. Nothing is asked of the
 * server and nothing is written to disk.
 */
@OnlyIn(Dist.CLIENT)
final class Ground implements Terrain {
    private static final int CHUNKS = 6, LOOKS = 400, PAINTS = 2, TILES = 96, KEPT = 40_000;
    private static final long AGAIN = 30_000, REPAINT = 700;

    private static final class Tile {
        final String dimension, key;
        final int x, z, step;
        NativeImage image;
        boolean dirty = true, any;
        long painted;

        Tile(String dimension, int x, int z, int step) {
            this.dimension = dimension;
            this.x = x;
            this.z = z;
            this.step = step;
            key = key(dimension, x, z, step);
        }

        boolean has(int cx, int cz) {
            int side = SIZE * step / 16;
            return Math.floorDiv(cx, side) == x && Math.floorDiv(cz, side) == z;
        }
    }

    private final Minecraft mc = Minecraft.getInstance();
    private final Pictures pictures;
    /** Per world: 256 map colours of each chunk, one byte each, as the game packs them. */
    private final Map<String, Long2ObjectOpenHashMap<byte[]>> seen = new HashMap<>();
    private final Long2LongOpenHashMap readAt = new Long2LongOpenHashMap();
    private final Map<String, Tile> tiles = new LinkedHashMap<>(64, .75f, true);
    private Object login;
    private String world;
    private int cursor, paints;
    private boolean fresh = true;
    private long now;

    Ground(Pictures pictures) { this.pictures = pictures; }

    private static String key(String dimension, int x, int z, int step) { return "ground:" + dimension + ":" + step + ":" + x + ":" + z; }

    /** The next picture that is asked for reads some chunks first. */
    void newFrame() { fresh = true; }

    @Override
    public String tile(String dimension, int tileX, int tileZ, int step) {
        if (fresh) { fresh = false; read(System.currentTimeMillis()); }
        String k = key(dimension, tileX, tileZ, step);
        Tile t = tiles.get(k);
        if (t == null) {
            tiles.put(k, t = new Tile(dimension, tileX, tileZ, step));
            if (tiles.size() > TILES) {
                Tile old = tiles.values().iterator().next();
                tiles.remove(old.key);
                pictures.drop(old.key);
            }
        }
        if ((t.dirty || t.any && pictures.get(k) == null) && paints > 0 && now - t.painted > REPAINT) {
            paints--;
            paint(t);
        }
        return t.any && pictures.get(k) != null ? k : null;
    }

    /** Once per frame while the map asks for ground. */
    private void read(long time) {
        now = time;
        paints = PAINTS;
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) return;
        if (level.registryAccess() != login) {                             // a new login: another server may call its worlds the same
            forget();
            login = level.registryAccess();
        }
        String d = level.dimension().location().toString();
        if (!d.equals(world)) {
            world = d;
            readAt.clear();
            cursor = 0;
        }
        Long2ObjectOpenHashMap<byte[]> all = seen.computeIfAbsent(d, x -> new Long2ObjectOpenHashMap<>());
        if (all.size() > KEPT) all.clear();
        int far = mc.options.getEffectiveRenderDistance() + 1, side = far * 2 + 1, total = side * side;
        ChunkPos me = mc.player.chunkPosition();
        for (int looked = 0, read = 0; looked < Math.min(LOOKS, total) && read < CHUNKS; looked++) {
            int[] o = spiral(cursor);
            cursor = (cursor + 1) % total;
            int cx = me.x + o[0], cz = me.z + o[1];
            long pos = ChunkPos.asLong(cx, cz);
            if (now - readAt.getOrDefault(pos, 0L) < AGAIN) continue;
            LevelChunk c = chunk(level, cx, cz);
            if (c == null) continue;
            readAt.put(pos, now);
            read++;
            byte[] colours = look(level, c);
            byte[] before = all.put(pos, colours);
            if (before != null && java.util.Arrays.equals(before, colours)) continue;
            for (Tile t : tiles.values()) if (t.dimension.equals(d) && t.has(cx, cz)) t.dirty = true;
        }
    }

    /** Null unless the client has it: nothing is loaded for the map's sake. */
    private static LevelChunk chunk(ClientLevel level, int x, int z) {
        LevelChunk c = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
        return c == null || c.isEmpty() ? null : c;
    }

    /** The n-th chunk around the player, nearest first. */
    static int[] spiral(int n) {
        if (n == 0) return new int[] {0, 0};
        int r = (int) Math.ceil((Math.sqrt(n + 1) - 1) / 2), side = 2 * r, i = n - (side - 1) * (side - 1);
        return switch (i / side) {
            case 0 -> new int[] {-r + i, -r};
            case 1 -> new int[] {r, -r + (i - side)};
            case 2 -> new int[] {r - (i - 2 * side), r};
            default -> new int[] {-r, r - (i - 3 * side)};
        };
    }

    private byte[] look(ClientLevel level, LevelChunk c) {
        byte[] out = new byte[256];
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        boolean roof = level.dimensionType().hasCeiling();
        int eye = mc.player.getBlockY() + 1, low = level.getMinBuildHeight(), x0 = c.getPos().getMinBlockX(), z0 = c.getPos().getMinBlockZ();
        LevelChunk north = chunk(level, c.getPos().x, c.getPos().z - 1);
        try {
            for (int x = 0; x < 16; x++) {
                int before = north == null ? Integer.MIN_VALUE : height(north, x, 15, roof, eye, low, p);
                for (int z = 0; z < 16; z++) {
                    int y = height(c, x, z, roof, eye, low, p);
                    MapColor m = MapColor.NONE;
                    for (; y > low; y--) {
                        p.set(x0 + x, y, z0 + z);
                        BlockState s = c.getBlockState(p);
                        m = s.getFluidState().isEmpty() ? s.getMapColor(level, p) : s.getFluidState().createLegacyBlock().getMapColor(level, p);
                        if (m != MapColor.NONE) break;
                    }
                    MapColor.Brightness b = MapColor.Brightness.NORMAL;
                    if (m == MapColor.WATER) {
                        int deep = 0;
                        while (deep < 12 && y - deep > low && !c.getFluidState(p.set(x0 + x, y - deep, z0 + z)).isEmpty()) deep++;
                        b = deep < 3 ? MapColor.Brightness.HIGH : deep < 9 ? MapColor.Brightness.NORMAL : MapColor.Brightness.LOW;
                    } else if (before != Integer.MIN_VALUE && y != before) {
                        b = y > before ? MapColor.Brightness.HIGH : MapColor.Brightness.LOW;
                    }
                    before = y;
                    out[z << 4 | x] = m.getPackedId(b);
                }
            }
        } catch (RuntimeException e) {
            return new byte[256];                                          // a block of some mod that does not like to be asked
        }
        return out;
    }

    /** The highest block; under a roof (Nether) the ground below the player's head. */
    private static int height(LevelChunk c, int x, int z, boolean roof, int eye, int low, BlockPos.MutableBlockPos p) {
        if (!roof) return c.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        int y = Math.min(eye, c.getMaxBuildHeight() - 1), x0 = c.getPos().getMinBlockX(), z0 = c.getPos().getMinBlockZ();
        while (y > low && !c.getBlockState(p.set(x0 + x, y, z0 + z)).isAir()) y--;
        while (y > low && c.getBlockState(p.set(x0 + x, y, z0 + z)).isAir()) y--;
        return y;
    }

    private void paint(Tile t) {
        t.dirty = false;
        t.painted = now;
        Long2ObjectOpenHashMap<byte[]> all = seen.get(t.dimension);
        if (all == null || all.isEmpty()) return;
        Pictures.Picture p = pictures.get(t.key);
        if (p == null) {
            t.image = new NativeImage(SIZE, SIZE, true);
        }
        long last = Long.MIN_VALUE;
        byte[] c = null;
        for (int z = 0; z < SIZE; z++) {
            int bz = (t.z * SIZE + z) * t.step;
            for (int x = 0; x < SIZE; x++) {
                int bx = (t.x * SIZE + x) * t.step;
                long pos = ChunkPos.asLong(bx >> 4, bz >> 4);
                if (pos != last || x == 0) { last = pos; c = all.get(pos); }
                int argb = c == null ? 0 : MapColor.getColorFromPackedId(c[(bz & 15) << 4 | bx & 15]);
                if (argb != 0) t.any = true;
                t.image.setPixelRGBA(x, z, argb);
            }
        }
        if (!t.any) {
            if (p == null) { t.image.close(); t.image = null; }
            return;
        }
        if (p == null) pictures.put(t.key, t.image); else p.texture().upload();
    }

    /** The player has left: the pictures are freed. */
    void forget() {
        List<String> old = new ArrayList<>(tiles.keySet());
        for (String k : old) pictures.drop(k);
        tiles.clear();
        seen.clear();
        readAt.clear();
        world = null;
        cursor = 0;
    }
}
