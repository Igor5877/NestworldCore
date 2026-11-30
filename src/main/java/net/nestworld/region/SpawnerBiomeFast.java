package net.nestworld.region;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SPAWNER-BIOME-FAST-001 (live JFR 2026-11-30, player at base): {@code NaturalSpawner.spawnCategoryForPosition}
 * spends ~2.8 % of MAIN in {@code Level.getBiome}:
 * <ol>
 * <li>the FIRST attempt of every pack looks the biome up twice at the same position — once in
 *     {@code getRandomSpawnMobAt} and again in {@code isValidSpawnPostitionForType → canSpawnMobAt → mobsAt(null)};</li>
 * <li>each lookup goes {@code BiomeManager.getBiome → Level.getNoiseBiome → ServerChunkCache.getChunk(cx, cz,
 *     BIOMES, false)}, a hash/holder walk, even when the fiddled quart lies in the very chunk that is being ticked.</li>
 * </ol>
 * With the flag on, the biome inside one {@code spawnCategoryForPosition} invocation is computed by the SAME
 * {@link BiomeManager#getBiome} algorithm (same zoom seed — {@code withDifferentSource} keeps it), but the final
 * noise-biome read goes straight to the spawning {@link LevelChunk} when the chosen quart lies in that chunk
 * (otherwise the stock {@code level.getNoiseBiome}), and the last (level, position) → holder result is reused
 * when the immediately following lookup asks for the same position with no spawn in between.
 * <p>
 * Equivalence: the stock path resolves the quart's chunk via {@code getChunk(cx, cz, BIOMES, false)}; for the
 * ticking FULL chunk this is that LevelChunk itself or an {@code ImposterProtoChunk} delegating
 * {@code getNoiseBiome} to it — the same biome palette object, so the identical {@code Holder}. Biomes are not
 * mutated between the two lookups of a pair (only mob-list computation / the Forge PotentialSpawns event run
 * between them); the memo is dropped after every successful spawn and on any nested invocation. No RNG is
 * touched: biome lookups never consume {@code level.random}, and every vanilla method / mixin target
 * (getRandomSpawnMobAt, isValidSpawnPostitionForType, canSpawnMobAt, mobsAt, the Forge event) still runs
 * exactly as before — only the {@code getBiome} call inside them is redirected.
 * <p>
 * Verify mode ({@code -Dnestworld.spawnerBiomeFastVerify=N}): every N-th fast lookup also computes
 * {@code level.getBiome(pos)}; on the first identity mismatch the fast path is disabled for the rest of the run,
 * ERROR is logged and the stock value is returned.
 */
public final class SpawnerBiomeFast implements BiomeManager.NoiseBiomeSource {
    private static final Logger LOGGER = LogUtils.getLogger();

    static volatile boolean disabled;
    private static final CopyOnWriteArrayList<SpawnerBiomeFast> ALL = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<SpawnerBiomeFast> CTX = ThreadLocal.withInitial(() -> {
        SpawnerBiomeFast c = new SpawnerBiomeFast();
        ALL.add(c);
        return c;
    });

    // ---- per-thread state (only touched by the owning thread) ----
    private int depth;
    private ServerLevel level;
    private LevelChunk chunk;        // null = no chunk-direct read (not a plain LevelChunk of this level)
    private int chunkX, chunkZ;
    private ServerLevel bmLevel;
    private BiomeManager bm;
    private boolean memoValid;
    private long memoPos;
    private Holder<Biome> memoHolder;
    private long verifyCounter;
    // ---- per-thread counters (racy reads for /nestworld reporting only) ----
    private volatile long lookups, memoHits, chunkDirect, levelFallback, verified, mismatches;
    private long lookupsL, memoHitsL, chunkDirectL, levelFallbackL;

    private SpawnerBiomeFast() {}

    /** Called at the top of spawnCategoryForPosition. Returns the context to pass to {@link #exit}. */
    public static SpawnerBiomeFast enter(ServerLevel level, ChunkAccess chunk) {
        if (!NestworldTuning.SPAWNER_BIOME_FAST || disabled) return null;
        SpawnerBiomeFast c = CTX.get();
        if (c.depth++ == 0) {
            c.level = level;
            if (chunk != null && chunk.getClass() == LevelChunk.class && ((LevelChunk) chunk).getLevel() == level) {
                c.chunk = (LevelChunk) chunk;
                c.chunkX = chunk.getPos().x;
                c.chunkZ = chunk.getPos().z;
            } else {
                c.chunk = null;
            }
            if (c.bmLevel != level) {
                c.bm = level.getBiomeManager().withDifferentSource(c);
                c.bmLevel = level;
            }
        }
        c.memoValid = false;
        return c;
    }

    public static void exit(SpawnerBiomeFast c) {
        if (c == null) return;
        c.memoValid = false;
        if (--c.depth == 0) {
            c.level = null;
            c.chunk = null;
            c.flushCounters();
        }
    }

    /** Called after every successful spawn: the world changed, forget the memo. */
    public static void afterSpawn() {
        if (!NestworldTuning.SPAWNER_BIOME_FAST) return;
        SpawnerBiomeFast c = CTX.get();
        c.memoValid = false;
    }

    /** Replacement for {@code level.getBiome(pos)} inside NaturalSpawner's per-position spawn logic. */
    public static Holder<Biome> getBiome(ServerLevel level, BlockPos pos) {
        if (!NestworldTuning.SPAWNER_BIOME_FAST || disabled) return level.getBiome(pos);
        SpawnerBiomeFast c = CTX.get();
        if (c.depth != 1 || c.level != level) return level.getBiome(pos);   // outside a spawn invocation, or nested
        c.lookupsL++;
        long key = pos.asLong();
        Holder<Biome> h;
        if (c.memoValid && c.memoPos == key) {
            c.memoHitsL++;
            h = c.memoHolder;
        } else {
            h = c.bm.getBiome(pos);
            c.memoValid = true;
            c.memoPos = key;
            c.memoHolder = h;
        }
        if (NestworldTuning.SPAWNER_BIOME_FAST_TEST_CORRUPT) h = corrupt(level, h);
        int every = NestworldTuning.SPAWNER_BIOME_FAST_VERIFY;
        if (every > 0 && ++c.verifyCounter % every == 0) {
            Holder<Biome> stock = level.getBiome(pos);
            c.verified++;
            if (stock != h) {
                c.mismatches++;
                disabled = true;
                c.memoValid = false;
                LOGGER.error("SPAWNER-BIOME-FAST verify MISMATCH in {} at {} (thread {}, chunk {}): fast {} != stock {} "
                                + "— fast path disabled for the rest of the run",
                        level.dimension().location(), pos.immutable(), Thread.currentThread().getName(),
                        c.chunk == null ? "none" : c.chunk.getPos(), describe(h), describe(stock));
                return stock;
            }
        }
        return h;
    }

    /** BiomeManager.NoiseBiomeSource for {@link #bm}: the in-chunk quart is read from the spawning chunk. */
    @Override
    public Holder<Biome> getNoiseBiome(int qx, int qy, int qz) {
        LevelChunk ch = this.chunk;
        if (ch != null && QuartPos.toSection(qx) == this.chunkX && QuartPos.toSection(qz) == this.chunkZ) {
            this.chunkDirectL++;
            return ch.getNoiseBiome(qx, qy, qz);
        }
        this.levelFallbackL++;
        return this.level.getNoiseBiome(qx, qy, qz);
    }

    private void flushCounters() {
        if (lookupsL != 0) { lookups += lookupsL; lookupsL = 0; }
        if (memoHitsL != 0) { memoHits += memoHitsL; memoHitsL = 0; }
        if (chunkDirectL != 0) { chunkDirect += chunkDirectL; chunkDirectL = 0; }
        if (levelFallbackL != 0) { levelFallback += levelFallbackL; levelFallbackL = 0; }
    }

    /** Negative control: any registered biome other than {@code h}. */
    private static Holder<Biome> corrupt(ServerLevel level, Holder<Biome> h) {
        var reg = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
        for (var other : reg.holders().toList()) {
            if (other != h) return other;
        }
        return h;
    }

    private static String describe(Holder<Biome> h) {
        return h == null ? "null" : h.unwrapKey().map(k -> k.location().toString()).orElse(String.valueOf(h));
    }

    public static String status() {
        long l = 0, m = 0, d = 0, f = 0, v = 0, mm = 0;
        for (SpawnerBiomeFast c : ALL) {
            l += c.lookups; m += c.memoHits; d += c.chunkDirect; f += c.levelFallback; v += c.verified; mm += c.mismatches;
        }
        return "spawnerBiomeFast=" + (NestworldTuning.SPAWNER_BIOME_FAST && !disabled ? "on" : "off")
                + (disabled ? "(disabled by verify mismatch)" : "")
                + " lookups=" + l + " memoHits=" + m + " chunkDirect=" + d + " levelFallback=" + f
                + " verified=" + v + " mismatches=" + mm + " verifyEvery=" + NestworldTuning.SPAWNER_BIOME_FAST_VERIFY;
    }

    public static void reset() {
        for (SpawnerBiomeFast c : ALL) {
            c.lookups = 0; c.memoHits = 0; c.chunkDirect = 0; c.levelFallback = 0; c.verified = 0; c.mismatches = 0;
        }
    }
}
