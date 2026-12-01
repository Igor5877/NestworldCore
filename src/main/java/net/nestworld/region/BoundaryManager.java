package net.nestworld.region;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.server.level.ServerLevel;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Provides read-only "ghost" views of chunks owned by other regions.
 *
 * <p>When mod code in Region B reads a block position that belongs to Region A,
 * {@link RegionChunkView} asks for a ghost view instead of touching Region A's
 * live data structures through the normal write path.
 *
 * <p>Views are created on demand and delegate reads to the live chunk:
 * PalettedContainer guards its block-state reads internally, and the ghost
 * contract only promises data no staler than 1 tick — live reads are strictly
 * fresher. This avoids per-tick edge scans entirely, which matters because a
 * region can span the whole world (boundary strips would be millions of
 * chunks long).
 */
public class BoundaryManager {

    private static final Logger LOGGER = LogManager.getLogger("NestWorld/BoundaryManager");

    /** Nominal ghost-zone depth in chunks (documented contract for mod authors). */
    public static final int GHOST_DEPTH = 2;

    private final ServerLevel level;
    private final WorldGrid grid;

    /** CORE-SPLIT-DENSE-BE-GUARD-001 Stage 0 telemetry (measurement only); null = off. */
    SplitGuardTelemetry splitGuardTelemetry;

    public BoundaryManager(ServerLevel level, WorldGrid grid) {
        this.level = level;
        this.grid = grid;
        if (INCREMENTAL_FLAG) {
            LOGGER.info("GHOSTZONES-COST-001 [{}]: empty-band lock skip {} (verify every {} calls{})",
                    level.dimension().location(), incrementalActive ? "ON" : "OFF (disabled earlier this run)",
                    VERIFY_EVERY, TEST_SKIP_NON_EMPTY ? ", TEST ghostZonesTestSkipNonEmpty" : "");
        }
    }

    /**
     * Called from the main thread after barrier-dispatched region ticks finish.
     * Free-running regions do not join that barrier and may still mutate their
     * chunks, so their block entities must be snapshotted under the owner's
     * chunk read lock. A bounded lock attempt retains the previous published
     * snapshot when an owner is busy, rather than reading a live HashMap during
     * its tick or stalling the server thread indefinitely.
     *
     * <p>NestWorld: Folia-style Stage 1 "Region Mailbox" pilot (see project memory
     * folia-actor-model-staged-plan.md) — publishes a fresh ghost-zone block-entity
     * NBT snapshot per region, replacing the old live unsynchronized pass-through
     * read. One pass over every currently-loaded FULL chunk (reusing {@code
     * ServerChunkCache.nestworldLoadedFull}, the same main-published lock-free
     * snapshot region threads already use for chunk reads — no new scan mechanism
     * introduced), grouping ghost-zone chunks' block entities by owning region.
     */
    // NestWorld DIAG 2026-08-12: instrumentation added while investigating whether this method
    // is the same "unconditional per-tick O(n) scan with real per-element cost" bug class found
    // 3x already this session (see project memory syncghostzones-unbounded-scan-investigation).
    // Splits into: outer-loop chunk count (nestworldGhostChunksScanned), border-band chunks that
    // actually needed NBT work (nestworldGhostChunksSerialized), and total NBT-serialization time
    // specifically (nestworldGhostNbtNanos) separate from the outer scan's own overhead.
    private long nestworldGhostTotalNanos = 0;
    private long nestworldGhostNbtNanos = 0;
    private long nestworldGhostMaxNanos = 0;
    private int nestworldGhostChunksScanned = 0;
    private int nestworldGhostChunksSerialized = 0;
    private int nestworldGhostBlockEntitiesSerialized = 0;
    private long nestworldGhostCalls = 0;
    private long nestworldGhostLockMisses = 0;
    private long nestworldGhostConcurrentChanges = 0;
    private long nestworldGhostLockWaitNanos = 0;   // GHOSTZONES-COST-001: time spent in the timed read-lock attempts

    public String nestworldGhostZoneStats() {
        return String.format(
                "calls=%,d avg=%.3fms max=%.3fms nbt_avg=%.3fms last_scanned=%,d last_serialized_chunks=%,d last_serialized_bes=%,d lock_misses=%,d concurrent_changes=%,d lockwait_avg=%.3fms",
                nestworldGhostCalls,
                nestworldGhostCalls == 0 ? 0.0 : (nestworldGhostTotalNanos / 1e6) / nestworldGhostCalls,
                nestworldGhostMaxNanos / 1e6,
                nestworldGhostCalls == 0 ? 0.0 : (nestworldGhostNbtNanos / 1e6) / nestworldGhostCalls,
                nestworldGhostChunksScanned, nestworldGhostChunksSerialized,
                nestworldGhostBlockEntitiesSerialized, nestworldGhostLockMisses,
                nestworldGhostConcurrentChanges,
                nestworldGhostCalls == 0 ? 0.0 : (nestworldGhostLockWaitNanos / 1e6) / nestworldGhostCalls);
    }

    // =====================================================================================================
    // GHOSTZONES-COST-001 (-Dnestworld.ghostZonesIncremental=true): skip the timed read-lock wait for a
    // free-running owner whose border band cannot contribute anything.
    //
    // Contract kept: per owner region, readers see the last published, complete snapshot of its border-band
    // block entities (saveWithFullMetadata under the owner's lock). For a free-running owner the original code
    // waits up to CROSS_REGION_READ_LOCK_TIMEOUT_NANOS for that lock and, on a miss, RETAINS the previous snapshot.
    // When (a) the previous snapshot is empty and (b) every border-band chunk's block-entity map is empty when
    // read here (an int field read, no iteration), the new path retains the (empty) previous snapshot without
    // waiting. The result is exactly the original's lock-miss result, and -- whenever the band is really empty --
    // also exactly its lock-hit result (a fresh empty map). A band that holds any block entity, or an owner whose
    // last snapshot holds any entry, always takes the original locked path, so nothing is ever left unpublished
    // except for the window the original also leaves on a lock miss.
    //
    // -Dnestworld.ghostZonesVerify=N: on every N-th call the skip candidates take the original locked path
    // instead; if that path publishes a non-empty snapshot for a region the skip would have kept empty, ERROR
    // with details and the skip is disabled for the rest of the run (all dimensions).
    // -Dnestworld.ghostZonesTestSkipNonEmpty=true (TEST ONLY, negative control): conditions (a) and (b) are ignored,
    // i.e. the new path deliberately skips every free-running owner, including bands that hold block entities.
    // =====================================================================================================

    static final boolean INCREMENTAL_FLAG = Boolean.getBoolean("nestworld.ghostZonesIncremental");
    static final int VERIFY_EVERY = Math.max(0, Integer.getInteger("nestworld.ghostZonesVerify", 0));
    static final boolean TEST_SKIP_NON_EMPTY = Boolean.getBoolean("nestworld.ghostZonesTestSkipNonEmpty");
    /** Cleared for the whole run (all dimensions) by the first verified mismatch. */
    static volatile boolean incrementalActive = INCREMENTAL_FLAG;
    static volatile String incrementalDisabledReason = null;

    private long ghostSkippedEmpty, verifyCalls, verifyChecked, verifyUnverifiable, verifyMismatches;

    private static boolean skipEmptyBand(WorldRegion owner, java.util.List<LevelChunk> chunks) {
        if (TEST_SKIP_NON_EMPTY) return true;   // TEST ONLY: skip every free-running owner, whatever it holds
        if (!owner.nestworldGetGhostSnapshot().isEmpty()) return false;
        for (LevelChunk chunk : chunks) {
            if (!chunk.getBlockEntities().isEmpty()) return false;
        }
        return true;
    }

    private void verifySkipResult(WorldRegion owner, java.util.List<LevelChunk> chunks,
                                  java.util.Map<Long, net.minecraft.nbt.CompoundTag> published) {
        verifyChecked++;
        if (published.isEmpty()) return;   // the skip would have kept / published nothing as well
        verifyMismatches++;
        java.util.Map.Entry<Long, net.minecraft.nbt.CompoundTag> first = published.entrySet().iterator().next();
        String id = first.getValue().getString("id");
        incrementalDisabledReason = "verify mismatch at call " + (nestworldGhostCalls + 1);
        incrementalActive = false;
        LOGGER.error("GHOSTZONES-COST-001 VERIFY MISMATCH [{}]: region #{} (free-running) was a skip candidate"
                        + " (empty previous snapshot, band chunks read as empty) but the original locked path published"
                        + " {} block entit{} from {} band chunk(s), e.g. {} at {}{} -- skip DISABLED for this run",
                level.dimension().location(), owner.getId(), published.size(), published.size() == 1 ? "y" : "ies",
                chunks.size(), id, BlockPos.of(first.getKey()),
                TEST_SKIP_NON_EMPTY ? " [TEST ghostZonesTestSkipNonEmpty active]" : "");
    }

    public String nestworldGhostIncrementalStats() {
        if (!INCREMENTAL_FLAG) return "incremental=off (-Dnestworld.ghostZonesIncremental=false)";
        return String.format("incremental=%s%s skippedEmptyBand=%,d | verify every=%d calls=%,d checked=%,d"
                        + " unverifiable(lock miss)=%,d mismatches=%,d%s",
                incrementalActive ? "ACTIVE" : "DISABLED",
                incrementalDisabledReason == null ? "" : " (" + incrementalDisabledReason + ")",
                ghostSkippedEmpty, VERIFY_EVERY, verifyCalls, verifyChecked, verifyUnverifiable, verifyMismatches,
                TEST_SKIP_NON_EMPTY ? " | TEST skipNonEmpty=ON" : "");
    }

    public void syncGhostZones() {
        final boolean verifyThisCall = incrementalActive && VERIFY_EVERY > 0 && (nestworldGhostCalls + 1) % VERIFY_EVERY == 0;
        if (verifyThisCall) verifyCalls++;
        long nestworldStart = System.nanoTime();
        long nestworldNbtNanos = 0;
        int nestworldScanned = 0, nestworldSerializedChunks = 0, nestworldSerializedBes = 0;
        java.util.Map<WorldRegion, java.util.List<LevelChunk>> chunksByRegion =
                new java.util.IdentityHashMap<>();
        final SplitGuardTelemetry tel = splitGuardTelemetry;
        if (tel != null) tel.ghostBeginCall();
        for (LevelChunk chunk : level.getChunkSource().nestworldLoadedFull.values()) {
            nestworldScanned++;
            net.minecraft.world.level.ChunkPos pos = chunk.getPos();
            WorldRegion owner = grid.getRegionForChunk(pos.x, pos.z);
            if (owner == null || !withinGhostDepth(owner, pos.x, pos.z)) continue;
            chunksByRegion.computeIfAbsent(owner, r -> new java.util.ArrayList<>()).add(chunk);
        }
        for (WorldRegion owner : grid.getAllRegions()) {
            java.util.List<LevelChunk> chunks = chunksByRegion.get(owner);
            if (chunks == null) {
                owner.nestworldPublishGhostSnapshot(java.util.Map.of());
                continue;
            }
            java.util.Map<Long, net.minecraft.nbt.CompoundTag> snapshot = new java.util.HashMap<>();
            // GHOSTZONES-COST-001: a free-running owner whose published snapshot is empty and whose border-band
            // chunks hold no block entity keeps its empty snapshot without the timed lock wait (see skipEmptyBand).
            boolean verifySkip = false;
            if (incrementalActive && owner.isFreeRunning() && skipEmptyBand(owner, chunks)) {
                if (!verifyThisCall) {
                    ghostSkippedEmpty++;
                    continue;
                }
                verifySkip = true;   // verify: run the original locked path and check it publishes nothing
            }
            long stamp = 0L;
            if (owner.isFreeRunning()) {
                long nestworldLockWaitStart = System.nanoTime();
                try {
                    stamp = owner.getChunkLock().tryReadLock(
                            NestworldTuning.CROSS_REGION_READ_LOCK_TIMEOUT_NANOS,
                            java.util.concurrent.TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                nestworldGhostLockWaitNanos += System.nanoTime() - nestworldLockWaitStart;
                if (stamp == 0L) {
                    nestworldGhostLockMisses++;
                    if (tel != null) tel.ghostLockMiss(owner.getId());
                    if (verifySkip) verifyUnverifiable++;
                    continue;
                }
            }
            boolean complete = false;
            try {
                for (LevelChunk chunk : chunks) {
                    // Copy entries before invoking mod serialization: saveWithFullMetadata()
                    // may itself change the chunk's BE map on this same thread.
                    java.util.List<java.util.Map.Entry<BlockPos, BlockEntity>> entries = new java.util.ArrayList<>();
                    for (java.util.Map.Entry<BlockPos, BlockEntity> e : chunk.getBlockEntities().entrySet()) {
                        entries.add(new java.util.AbstractMap.SimpleImmutableEntry<>(e));
                    }
                    if (entries.isEmpty()) continue;
                    nestworldSerializedChunks++;
                    for (java.util.Map.Entry<BlockPos, BlockEntity> e : entries) {
                        long nestworldNbtStart = System.nanoTime();
                        try {
                            net.minecraft.nbt.CompoundTag nestworldTag = e.getValue().saveWithFullMetadata();
                            snapshot.put(e.getKey().asLong(), nestworldTag);
                            nestworldSerializedBes++;
                            if (tel != null) {
                                tel.ghostSaved(owner.getId(), e.getValue(), System.nanoTime() - nestworldNbtStart);
                                if (tel.ghostSampleNext()) {
                                    tel.ghostSample(nestworldTag, owner.nestworldGetGhostSnapshot().get(e.getKey().asLong()));
                                }
                            }
                        } catch (Throwable t) {
                            // Preserve the last valid value if a mod's serialization fails.
                            net.minecraft.nbt.CompoundTag prev = owner.nestworldGetGhostSnapshot().get(e.getKey().asLong());
                            if (prev != null) snapshot.put(e.getKey().asLong(), prev);
                            LOGGER.warn("Ghost-zone snapshot: failed to save block entity at {}: {}",
                                    e.getKey(), t.toString());
                        } finally {
                            nestworldNbtNanos += System.nanoTime() - nestworldNbtStart;
                        }
                    }
                }
                complete = true;
            } catch (java.util.ConcurrentModificationException e) {
                // An async writer outside the region lock can still change the live
                // HashMap. Never publish an incomplete region snapshot or crash the
                // whole world tick because that writer ignored the ownership lock.
                if (++nestworldGhostConcurrentChanges == 1 || nestworldGhostConcurrentChanges % 100 == 0) {
                    LOGGER.warn("Ghost-zone block-entity map changed outside region {} lock; "
                            + "retaining previous snapshot ({} occurrences)",
                            owner.getId(), nestworldGhostConcurrentChanges);
                }
            } finally {
                if (stamp != 0L) owner.getChunkLock().unlockRead(stamp);
            }
            if (complete) owner.nestworldPublishGhostSnapshot(snapshot);
            if (verifySkip && complete) verifySkipResult(owner, chunks, snapshot);
        }
        long nestworldElapsed = System.nanoTime() - nestworldStart;
        nestworldGhostCalls++;
        nestworldGhostTotalNanos += nestworldElapsed;
        nestworldGhostNbtNanos += nestworldNbtNanos;
        if (nestworldElapsed > nestworldGhostMaxNanos) nestworldGhostMaxNanos = nestworldElapsed;
        nestworldGhostChunksScanned = nestworldScanned;
        nestworldGhostChunksSerialized = nestworldSerializedChunks;
        nestworldGhostBlockEntitiesSerialized = nestworldSerializedBes;
        if (tel != null) tel.ghostEndCall(nestworldElapsed, nestworldNbtNanos);
    }

    // GHOSTZONES-COST-001 DIAG (-Dnestworld.ghostReadDiag=true, measurement only): which published ghost entries
    // readers actually ask for. Distinct positions (with / without a block entity in the snapshot) and their depth
    // inside the owner region (blocks from the nearest owner edge, 0..47 for GHOST_DEPTH=2).
    static final boolean READ_DIAG = Boolean.getBoolean("nestworld.ghostReadDiag");
    private static final java.util.concurrent.atomic.LongAdder DIAG_READS = new java.util.concurrent.atomic.LongAdder();
    private static final java.util.concurrent.atomic.LongAdder DIAG_READS_HIT = new java.util.concurrent.atomic.LongAdder();
    private static final java.util.Set<Long> DIAG_POS_HIT = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<Long> DIAG_POS_MISS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.atomic.AtomicLongArray DIAG_DEPTH_HIT = new java.util.concurrent.atomic.AtomicLongArray(49);

    static void noteGhostRead(WorldRegion owner, BlockPos pos, boolean hit) {
        DIAG_READS.increment();
        if (!hit) {
            DIAG_POS_MISS.add(pos.asLong());
            return;
        }
        DIAG_READS_HIT.increment();
        if (DIAG_POS_HIT.add(pos.asLong())) {
            int bx = pos.getX(), bz = pos.getZ();
            int d = Math.min(Math.min(bx - (owner.getMinChunkX() << 4), ((owner.getMaxChunkX() + 1) << 4) - 1 - bx),
                    Math.min(bz - (owner.getMinChunkZ() << 4), ((owner.getMaxChunkZ() + 1) << 4) - 1 - bz));
            DIAG_DEPTH_HIT.incrementAndGet(Math.max(0, Math.min(48, d)));
        }
    }

    public static String nestworldGhostReadDiag() {
        if (!READ_DIAG) return "readDiag=off (-Dnestworld.ghostReadDiag=true)";
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("readDiag reads=%,d withBe=%,d distinctPosWithBe=%,d distinctPosNoBe=%,d depthBlocks(distinct withBe):",
                DIAG_READS.sum(), DIAG_READS_HIT.sum(), DIAG_POS_HIT.size(), DIAG_POS_MISS.size()));
        for (int i = 0; i < 49; i++) {
            long n = DIAG_DEPTH_HIT.get(i);
            if (n > 0) sb.append(' ').append(i).append('=').append(n);
        }
        return sb.toString();
    }

    /**
     * Returns a read-only view of a chunk owned by {@code ownerRegion}, or null when
     * the chunk is not loaded OR the chunk is deeper than {@link #GHOST_DEPTH} inside
     * the owner's territory. The depth check matters: without it this always returns
     * non-null for any loaded foreign chunk, which meant {@link RegionChunkView}'s real
     * lock tier (for reads that reach further into a foreign region than the documented
     * ghost contract) was practically unreachable — this "ghost" was a live,
     * unsynchronized pass-through with no actual staleness bound, not the snapshot the
     * class javadoc promises.
     * Safe to call from any region thread.
     */
    public ChunkSnapshot getGhostChunk(WorldRegion ownerRegion, int cx, int cz) {
        if (!withinGhostDepth(ownerRegion, cx, cz)) return null;
        LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
        return chunk == null ? null : new ChunkSnapshot(chunk, ownerRegion);
    }

    /** True when (cx,cz) — assumed inside {@code owner}'s bounds — is within
     *  {@link #GHOST_DEPTH} chunks of the nearest edge of the owner region. */
    private static boolean withinGhostDepth(WorldRegion owner, int cx, int cz) {
        int distToNearestEdge = Math.min(
                Math.min(cx - owner.getMinChunkX(), owner.getMaxChunkX() - cx),
                Math.min(cz - owner.getMinChunkZ(), owner.getMaxChunkZ() - cz));
        return distToNearestEdge <= GHOST_DEPTH;
    }

    /**
     * Read-only view of a boundary chunk for cross-region access.
     *
     * <p>{@link #getBlockState} delegates to the live chunk — vanilla's {@code
     * PalettedContainer} already guarantees lock-free-safe concurrent reads via its
     * own volatile-snapshot design (verified by reading it directly: mutation swaps
     * a whole new {@code Data} object onto a {@code volatile} field rather than
     * mutating one a reader might be mid-read on), so this needs no Stage-1 mailbox
     * treatment.
     *
     * <p>{@link #getBlockEntity}, in contrast, reads {@code ownerRegion}'s published
     * ghost-zone NBT snapshot (see {@link WorldRegion#nestworldGetGhostSnapshot()},
     * {@link #syncGhostZones()}) and reconstructs a DETACHED copy via {@code
     * BlockEntity.loadStatic} — never the live, owner-mutated instance. Block
     * entities have no equivalent lock-free-safe-read guarantee (arbitrary mutable
     * fields, no vanilla or Forge contract protecting concurrent access), so the old
     * {@code chunk.getBlockEntity(pos)} live pass-through here was a genuine,
     * unprotected data race despite this class's javadoc claiming "1-tick-stale" —
     * it was actually a live read with no staleness bound and no protection at all.
     */
    public static final class ChunkSnapshot {
        private final LevelChunk chunk;
        private final WorldRegion ownerRegion;

        ChunkSnapshot(LevelChunk chunk, WorldRegion ownerRegion) {
            this.chunk = chunk;
            this.ownerRegion = ownerRegion;
        }

        public BlockState getBlockState(BlockPos pos) {
            return chunk.getBlockState(pos);
        }

        @javax.annotation.Nullable
        public BlockEntity getBlockEntity(BlockPos pos) {
            net.minecraft.nbt.CompoundTag tag = ownerRegion.nestworldGetGhostSnapshot().get(pos.asLong());
            if (READ_DIAG) noteGhostRead(ownerRegion, pos, tag != null);
            if (tag == null) return null; // no BE at this position as of the last publish
            return BlockEntity.loadStatic(pos, chunk.getBlockState(pos), tag);
        }
    }

    // -----------------------------------------------------------------------
    // Differential self-test (NESTWORLD_MAILBOX_TEST=1): verifies the
    // save/loadStatic round trip the Region Mailbox depends on WITHOUT a live
    // world — a live ServerLevel/RegionThread is not needed to prove a detached
    // copy reconstructed from NBT reads back the same container contents as the
    // live source it was snapshotted from. Runs headless at startup, same
    // pattern as RegionSplitManager.selfTest()/NestworldPins.selfTest()/
    // RegionTree.selfTest(). Complements (does not replace) the live 1728/1728
    // hopper-conservation test already run on gen-spike-repro for the end-to-end
    // ghost-zone read path — see docs/LOCAL_TICK_STAGE4.md.
    // -----------------------------------------------------------------------

    public static boolean selfTest() {
        boolean ok = true;
        BlockPos pos = new BlockPos(0, 64, 0);
        BlockState state = net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState();

        // Round trip: a live chest with known item contents, saved and reconstructed
        // via the exact mechanism ChunkSnapshot.getBlockEntity() uses, must read back
        // the same contents from the DETACHED copy — this is the property mod code
        // relies on for a read-only ghost-zone container check.
        net.minecraft.world.level.block.entity.ChestBlockEntity original =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, state);
        net.minecraft.world.item.ItemStack stack =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 42);
        original.setItem(0, stack);
        net.minecraft.nbt.CompoundTag tag = original.saveWithFullMetadata();

        BlockEntity restored = BlockEntity.loadStatic(pos, state, tag);
        ok &= check("round trip: reconstructed", restored instanceof net.minecraft.world.level.block.entity.ChestBlockEntity);
        if (restored instanceof net.minecraft.world.Container c) {
            net.minecraft.world.item.ItemStack got = c.getItem(0);
            ok &= check("round trip: item id matches", got.is(net.minecraft.world.item.Items.DIAMOND));
            ok &= check("round trip: item count matches", got.getCount() == 42);
        } else {
            ok = false;
        }
        // The restored copy must be a genuinely separate object — mutating it must
        // never reach back into the live source (the whole point of "detached").
        ok &= check("round trip: detached (not same instance)", restored != original);

        // Malformed id must degrade to null, never throw — syncGhostZones()'s per-entry
        // try/catch exists for the SAVE side; the LOAD side (mod code reading a foreign
        // snapshot) must be equally defensive since a snapshot can outlive a mod being
        // removed between saves (e.g. a config change mid-session).
        net.minecraft.nbt.CompoundTag badTag = new net.minecraft.nbt.CompoundTag();
        badTag.putString("id", "nonexistent_mod:not_a_real_block_entity");
        BlockEntity fromBad = BlockEntity.loadStatic(pos, state, badTag);
        ok &= check("unknown type: degrades to null, no throw", fromBad == null);

        LOGGER.info("Region Mailbox self-test: {}", ok ? "PASS" : "FAIL");
        return ok;
    }

    private static boolean check(String name, boolean cond) {
        if (!cond) LOGGER.error("Region Mailbox self-test FAILED: {}", name);
        return cond;
    }
}
