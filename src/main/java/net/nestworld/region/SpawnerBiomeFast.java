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
        Holder<Biome> h = c.lookup(level, pos);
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

    /** Fast lookup with the single-entry memo (context already entered for {@code level}). */
    private Holder<Biome> lookup(ServerLevel level, BlockPos pos) {
        lookupsL++;
        long key = pos.asLong();
        Holder<Biome> h;
        if (memoValid && memoPos == key) {
            memoHitsL++;
            h = memoHolder;
        } else {
            h = bm.getBiome(pos);
            memoValid = true;
            memoPos = key;
            memoHolder = h;
        }
        if (NestworldTuning.SPAWNER_BIOME_FAST_TEST_CORRUPT) h = corrupt(level, h);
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

    /**
     * Read-only benchmark + equivalence check (no player needed — natural spawning only runs near players). Samples
     * spawn-like positions (random column in a loaded FULL chunk, y between min build height and surface+1, then a
     * 1..4-step ±5 random walk, exactly the shape spawnCategoryForPosition probes) with a PRIVATE Random (never
     * level.random), compares fast vs stock {@code level.getBiome} for every sample, and times the vanilla
     * first-attempt pair (2 stock lookups) vs the fast pair (chunk-direct + memo) and single lookups.
     */
    public static String bench(ServerLevel level, int samples, long seed) {
        var chunks = new java.util.ArrayList<>(level.getChunkSource().nestworldLoadedFull.values());
        if (chunks.isEmpty()) return "spawnerbiomebench: no loaded FULL chunks in " + level.dimension().location();
        java.util.Random rnd = new java.util.Random(seed);
        int n = samples;
        BlockPos[] pos = new BlockPos[n];
        LevelChunk[] owner = new LevelChunk[n];
        int minY = level.getMinBuildHeight();
        for (int i = 0; i < n; i++) {
            LevelChunk ch = chunks.get(rnd.nextInt(chunks.size()));
            int x = ch.getPos().getMinBlockX() + rnd.nextInt(16);
            int z = ch.getPos().getMinBlockZ() + rnd.nextInt(16);
            int top = ch.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z) + 1;
            int y = minY + rnd.nextInt(Math.max(1, top - minY + 1));
            int steps = 1 + rnd.nextInt(4);
            for (int s = 0; s < steps; s++) { x += rnd.nextInt(6) - rnd.nextInt(6); z += rnd.nextInt(6) - rnd.nextInt(6); }
            pos[i] = new BlockPos(x, y, z);
            owner[i] = ch;
        }
        SpawnerBiomeFast c = new SpawnerBiomeFast();
        c.bm = level.getBiomeManager().withDifferentSource(c);
        c.bmLevel = level;
        // equivalence: every sample, single lookup and memo repeat
        long mismatches = 0, compared = 0;
        String firstMismatch = null;
        for (int i = 0; i < n; i++) {
            c.benchBegin(level, owner[i]);
            Holder<Biome> f1 = c.lookup(level, pos[i]);
            Holder<Biome> f2 = c.lookup(level, pos[i]);
            Holder<Biome> s = level.getBiome(pos[i]);
            compared += 2;
            if (f1 != s || f2 != s) {
                mismatches++;
                if (firstMismatch == null) firstMismatch = pos[i] + " fast=" + describe(f1) + "/" + describe(f2) + " stock=" + describe(s);
            }
        }
        // production path: enter/getBiome/exit exactly as spawnCategoryForPosition does (flag, verify mode, auto-disable)
        long prodCompared = 0, prodMismatches = 0;
        for (int i = 0; i < n; i++) {
            SpawnerBiomeFast ctx = enter(level, owner[i]);
            Holder<Biome> p1, p2;
            try {
                p1 = getBiome(level, pos[i]);
                p2 = getBiome(level, pos[i]);
            } finally {
                exit(ctx);
            }
            Holder<Biome> s = level.getBiome(pos[i]);
            prodCompared += 2;
            if (p1 != s || p2 != s) prodMismatches++;
        }
        long sink = 0;
        long[] stockPair = new long[3], fastPair = new long[3], stockOne = new long[3], fastOne = new long[3];
        for (int round = 0; round < 3; round++) {
            long t = System.nanoTime();
            for (int i = 0; i < n; i++) { sink += System.identityHashCode(level.getBiome(pos[i])); sink += System.identityHashCode(level.getBiome(pos[i])); }
            stockPair[round] = System.nanoTime() - t;
            t = System.nanoTime();
            for (int i = 0; i < n; i++) { c.benchBegin(level, owner[i]); sink += System.identityHashCode(c.lookup(level, pos[i])); sink += System.identityHashCode(c.lookup(level, pos[i])); }
            fastPair[round] = System.nanoTime() - t;
            t = System.nanoTime();
            for (int i = 0; i < n; i++) { sink += System.identityHashCode(level.getBiome(pos[i])); }
            stockOne[round] = System.nanoTime() - t;
            t = System.nanoTime();
            for (int i = 0; i < n; i++) { c.benchBegin(level, owner[i]); sink += System.identityHashCode(c.lookup(level, pos[i])); }
            fastOne[round] = System.nanoTime() - t;
        }
        double sp = stockPair[2] / (double) n, fp = fastPair[2] / (double) n, so = stockOne[2] / (double) n, fo = fastOne[2] / (double) n;
        String r = String.format("spawnerbiomebench %s chunks=%d samples=%d compared=%d mismatches=%d%s | ns/op (last of 3 rounds): "
                        + "stockPair=%.1f fastPair=%.1f (%.2fx) stockSingle=%.1f fastSingle=%.1f (%.2fx) | chunkDirect=%d levelFallback=%d | sink=%d",
                level.dimension().location(), chunks.size(), n, compared, mismatches,
                firstMismatch == null ? "" : " first=" + firstMismatch,
                sp, fp, sp / fp, so, fo, so / fo, c.chunkDirectL, c.levelFallbackL, sink & 1)
                + String.format(" | prodPath compared=%d mismatches=%d | %s", prodCompared, prodMismatches, status());
        LOGGER.info(r);
        return r;
    }

    private void benchBegin(ServerLevel level, LevelChunk ch) {
        this.level = level;
        this.chunk = ch;
        this.chunkX = ch.getPos().x;
        this.chunkZ = ch.getPos().z;
        this.memoValid = false;
    }
}
