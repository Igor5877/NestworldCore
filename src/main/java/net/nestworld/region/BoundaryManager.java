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
        if (INTEREST_FLAG) {
            LOGGER.info("GHOSTZONES-INTEREST-001 [{}]: interest-set ghost sync {} (slab {} block(s), retain {} s, seed {} s, max {}, verify every {}{})",
                    level.dimension().location(), interestActive ? "ON" : "OFF (disabled earlier this run)", INTEREST_SLAB_BLOCKS,
                    INTEREST_RETAIN_NANOS / 1_000_000_000L, INTEREST_SEED_NANOS / 1_000_000_000L, INTEREST_MAX, VERIFY_EVERY,
                    TEST_DROP_INTEREST ? ", TEST ghostZonesTestDropInterest" : "");
        }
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
        // GHOSTZONES-INTEREST-001
        final long syncSeqNow = ++interestSyncSeq;
        final boolean interestOn = interestActive;
        final boolean interestFull = interestOn && interestFullBandNow();
        final boolean interestVerify = interestOn && !interestFull && VERIFY_EVERY > 0 && syncSeqNow % VERIFY_EVERY == 0;
        if (interestOn) interestCallStart(syncSeqNow);
        interestOwners = null;
        if (interestOn && !interestFull) {
            interestOwners = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Long k : interest.keySet()) {
                WorldRegion r = grid.getRegionFor(BlockPos.of(k));
                if (r != null) interestOwners.add(r);
            }
        }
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
            java.util.Map<Long, net.minecraft.nbt.CompoundTag> snapshot = interestOn
                    ? new GhostSnapshot(syncSeqNow, interestFull) : new java.util.HashMap<>();
            final GhostSnapshot gsnap = snapshot instanceof GhostSnapshot g ? g : null;
            final boolean ownerSeeding = gsnap != null && !interestFull && interestOwnerSeeding(owner);
            final boolean filter = gsnap != null && !interestFull && !ownerSeeding;
            boolean droppedForTest = false;
            // GHOSTZONES-INTEREST-001: a free-running owner that published no tag last time and has no interest position
            // in its bounds keeps its snapshot without the timed lock wait -- exactly the original lock-miss result. A
            // read in its band registers a position, and the next sync takes the lock and publishes it.
            if (filter && !interestVerify && owner.isFreeRunning() && interestOwners != null && !interestOwners.contains(owner)
                    && owner.nestworldGetGhostSnapshot() instanceof GhostSnapshot prevG && prevG.isEmpty() && !prevG.full) {
                interestLockSkips++;
                continue;
            }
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
                        if (filter) {
                            final long k = e.getKey().asLong();
                            Interest in = interest.get(k);
                            if (in != null && in.missPending) noteMissResolved(in, k, e.getValue(), owner);
                            if (in == null && !inSlab(owner, e.getKey())) {
                                gsnap.skipped.add(k);      // not serialized: a read of k is a first read (served next sync)
                                interestSkippedThisCall++;
                                continue;
                            }
                            if (in != null && TEST_DROP_INTEREST && !droppedForTest) {
                                droppedForTest = true;     // TEST ONLY: an interest position silently not published
                                interestTestDropped++;
                                continue;
                            }
                            interestSavedThisCall++;
                        }
                        long nestworldNbtStart = System.nanoTime();
                        try {
                            net.minecraft.nbt.CompoundTag nestworldTag = e.getValue().saveWithFullMetadata();
                            snapshot.put(e.getKey().asLong(), nestworldTag);
                            nestworldSerializedBes++;
                            if (tel != null) {
                                tel.ghostSaved(owner, e.getValue(), System.nanoTime() - nestworldNbtStart);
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
                if (interestVerify && filter) {   // (seeding owners publish the full band: nothing to compare)
                    snapshot = verifyInterestAgainstFull(owner, chunks, gsnap);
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

    // =====================================================================================================
    // GHOSTZONES-INTEREST-001 (-Dnestworld.ghostZonesInterest=true, default off). Owner decision 2026-12-01: the FIRST
    // cross-region read of a border-band position that is not yet in the interest set may be served one sync (one
    // tick) late; everything else stays as before.
    //
    // Same sync point, thread and exclusion as the full path (MAIN, step 5, barrier-parked owners / tryReadLock).
    // Only the SET of serialized block entities changes: per owner region, a band block entity is saved when
    //   - the full band is in force (first SEED seconds after server start or after any layout change, or the
    //     interest set is over its bound), or
    //   - its position is in the interest set (a region thread's ghost read asked for it; kept while read and for
    //     RETAIN seconds after the last read), or
    //   - it lies within SLAB blocks of the owner's edge (default 0 = off: measured readers are served by the set).
    // Every band block entity NOT saved is listed in the published snapshot's {@code skipped} set, so a reader can tell
    // an exact "no block entity here" (null, not skipped) from a first read (null, skipped): the latter registers the
    // position, which is saved and published at the very next sync. Nothing else differs: saved tags are produced by
    // the same saveWithFullMetadata() under the same lock at the same point.
    // Verify (-Dnestworld.ghostZonesVerify=N): every N-th sync each filtered owner is also saved in full under the same
    // lock hold; every published (interest / slab) entry must equal its full save, ERROR + disable otherwise; and a
    // first read of a position that had been in the set since before the snapshot's sync is an ERROR as well.
    // -Dnestworld.ghostZonesTestDropInterest=true (TEST ONLY): one interest position per owner and sync is silently
    // not published (negative control for the verifier).
    // =====================================================================================================

    static final boolean INTEREST_FLAG = Boolean.getBoolean("nestworld.ghostZonesInterest");
    static final int INTEREST_SLAB_BLOCKS = Math.max(0, Integer.getInteger("nestworld.ghostZonesInterestSlabBlocks", 0));
    static final long INTEREST_RETAIN_NANOS = Long.getLong("nestworld.ghostZonesInterestRetainSeconds", 600L) * 1_000_000_000L;
    static final long INTEREST_SEED_NANOS = Long.getLong("nestworld.ghostZonesInterestSeedSeconds", 60L) * 1_000_000_000L;
    static final int INTEREST_MAX = Integer.getInteger("nestworld.ghostZonesInterestMax", 100_000);
    static final boolean TEST_DROP_INTEREST = Boolean.getBoolean("nestworld.ghostZonesTestDropInterest");
    /** Cleared for the whole run (all dimensions) by the first verified mismatch: back to the full band. */
    static volatile boolean interestActive = INTEREST_FLAG;
    static volatile String interestDisabledReason;

    /** Published snapshot in interest mode: the saved tags plus the band block entities that were NOT saved. */
    static final class GhostSnapshot extends java.util.HashMap<Long, net.minecraft.nbt.CompoundTag> {
        final long seq;
        final boolean full;
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet skipped = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

        GhostSnapshot(long seq, boolean full) {
            this.seq = seq;
            this.full = full;
        }
    }

    static final class Interest {
        final long addedSeq;
        volatile long lastReadNanos;
        volatile boolean missPending;
        volatile String missReader;
        volatile String missStack;
        volatile long missAtNanos;

        Interest(long addedSeq, long now) {
            this.addedSeq = addedSeq;
            this.lastReadNanos = now;
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<Long, Interest> interest = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile long interestSyncSeq;
    private long interestSeedUntilNanos = System.nanoTime() + INTEREST_SEED_NANOS;
    private int interestLayoutVersion = Integer.MIN_VALUE;
    private long interestLastEvictNanos, interestEvicted, interestSavedThisCall, interestSkippedThisCall, interestSavedTotal,
            interestSkippedTotal, interestCallsFiltered, interestCallsFull, interestTestDropped, interestOverBoundCalls;
    private final java.util.concurrent.atomic.LongAdder interestReads = new java.util.concurrent.atomic.LongAdder(),
            interestFirstReads = new java.util.concurrent.atomic.LongAdder();
    private long interestMissesResolved, interestMissesAfterSeed, interestVerifyRuns, interestVerifyEntries, interestVerifyMismatches,
            interestVerifyExposure;
    private final java.util.concurrent.atomic.AtomicLong interestStaleErrors = new java.util.concurrent.atomic.AtomicLong();
    private int interestMissLogs;
    private final java.util.concurrent.atomic.AtomicInteger interestStacksCaptured = new java.util.concurrent.atomic.AtomicInteger(),
            interestMissStacks = new java.util.concurrent.atomic.AtomicInteger();

    /** Diagnostic for the first first-reads: which consumer code reads across the border (top non-Core frames). */
    private static String readerStack() {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (StackTraceElement f : new Throwable().getStackTrace()) {
            String c = f.getClassName();
            if (c.startsWith("net.nestworld.region.BoundaryManager") || c.startsWith("net.nestworld.region.RegionChunkView")
                    || c.startsWith("java.")) continue;
            sb.append(n == 0 ? "" : " <- ").append(c.substring(c.lastIndexOf('.') + 1)).append('.').append(f.getMethodName());
            if (++n >= 8) break;
        }
        return sb.toString();
    }

    /** MAIN, start of a sync: layout-change seeding, retention eviction, per-call counters. */
    private void interestCallStart(long seq) {
        long now = System.nanoTime();
        int lv = grid.getLayoutVersion();
        if (lv != interestLayoutVersion) {
            // a split / merge / restore creates NEW region objects: only those are seeded (full band for SEED s);
            // regions that kept their bounds keep their interest filtering (their own edges did not change)
            java.util.Set<WorldRegion> live = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            live.addAll(grid.getAllRegions());
            interestOwnerFirstSeen.keySet().retainAll(live);
            int fresh = 0;
            for (WorldRegion r : live) if (interestOwnerFirstSeen.putIfAbsent(r, now) == null) fresh++;
            if (interestLayoutVersion != Integer.MIN_VALUE && fresh > 0) {
                LOGGER.info("GHOSTZONES-INTEREST-001 [{}]: layout changed -> {} new region(s) publish the full band for {} s while readers register",
                        level.dimension().location(), fresh, INTEREST_SEED_NANOS / 1_000_000_000L);
            }
            interestLayoutVersion = lv;
        }
        if (now - interestLastEvictNanos > 20_000_000_000L) {
            interestLastEvictNanos = now;
            interest.entrySet().removeIf(e -> {
                Interest in = e.getValue();
                boolean evict = now - in.lastReadNanos > INTEREST_RETAIN_NANOS;
                if (evict) interestEvicted++;
                return evict;
            });
        }
        interestSavedTotal += interestSavedThisCall;
        interestSkippedTotal += interestSkippedThisCall;
        interestSavedThisCall = 0;
        interestSkippedThisCall = 0;
    }

    private final java.util.Map<WorldRegion, Long> interestOwnerFirstSeen = new java.util.IdentityHashMap<>();
    private long interestOwnerSeedSyncs, interestLockSkips;
    private java.util.Set<WorldRegion> interestOwners;

    /** A region created less than SEED seconds ago (split / merge child, restored layout) publishes its full band. */
    private boolean interestOwnerSeeding(WorldRegion owner) {
        Long first = interestOwnerFirstSeen.get(owner);
        boolean seeding = first == null || System.nanoTime() - first < INTEREST_SEED_NANOS;
        if (seeding) interestOwnerSeedSyncs++;
        return seeding;
    }

    private boolean interestFullBandNow() {
        boolean full = System.nanoTime() < interestSeedUntilNanos;
        if (!full && interest.size() > INTEREST_MAX) {
            if (interestOverBoundCalls++ == 0) {
                LOGGER.warn("GHOSTZONES-INTEREST-001 [{}]: interest set {} > bound {} -> full band (nothing is dropped)",
                        level.dimension().location(), interest.size(), INTEREST_MAX);
            }
            full = true;
        }
        if (full) interestCallsFull++; else interestCallsFiltered++;
        return full;
    }

    /** Within INTEREST_SLAB_BLOCKS blocks of any edge of the owner (the immediate across-the-border neighbours). */
    private static boolean inSlab(WorldRegion owner, BlockPos pos) {
        if (INTEREST_SLAB_BLOCKS <= 0) return false;
        int bx = pos.getX(), bz = pos.getZ();
        int d = Math.min(Math.min(bx - (owner.getMinChunkX() << 4), ((owner.getMaxChunkX() + 1) << 4) - 1 - bx),
                Math.min(bz - (owner.getMinChunkZ() << 4), ((owner.getMaxChunkZ() + 1) << 4) - 1 - bz));
        return d < INTEREST_SLAB_BLOCKS;
    }

    /** Any thread (region readers): every ghost read keeps / registers its position. */
    void noteInterestRead(WorldRegion owner, BlockPos pos, net.minecraft.nbt.CompoundTag tag, GhostSnapshot snap) {
        if (!interestActive) return;
        long now = System.nanoTime();
        long key = pos.asLong();
        interestReads.increment();
        Interest in = interest.get(key);
        if (in == null) {
            boolean[] created = {false};
            in = interest.computeIfAbsent(key, k -> { created[0] = true; return new Interest(interestSyncSeq, now); });
            if (created[0] && interestStacksCaptured.getAndIncrement() < 20) {
                LOGGER.info("GHOSTZONES-INTEREST-001 interest registered: pos {} owner #{} reader {} hasTag={} stack: {}",
                        pos, owner.getId(), Thread.currentThread().getName(), tag != null, readerStack());
            }
        } else if (now - in.lastReadNanos > 1_000_000_000L) {
            in.lastReadNanos = now;
        }
        if (tag == null && snap.skipped.contains(key)) {
            // first read: a block entity exists in the band but was not saved; it is saved at the next sync
            interestFirstReads.increment();
            if (in.addedSeq < snap.seq - 1) {
                // in the set since before this snapshot's sync started, yet not published: a bug in the filter
                long n = interestStaleErrors.incrementAndGet();
                interestDisabledReason = "interest position not published (" + pos + ")";
                interestActive = false;
                if (n == 1) {
                    LOGGER.error("GHOSTZONES-INTEREST-001 VERIFY MISMATCH [{}]: position {} in the interest set since sync {} was not "
                                    + "published by sync {} (owner region #{}) -- interest filter DISABLED for this run (full band)",
                            level.dimension().location(), pos, in.addedSeq, snap.seq, owner.getId());
                }
            }
            if (!in.missPending) {
                in.missReader = Thread.currentThread().getName();
                if (interestMissStacks.getAndIncrement() < 20) in.missStack = readerStack();
                in.missAtNanos = now;
                in.missPending = true;
            }
        }
    }

    /** MAIN, during the sync that saves a position whose first read was served late. */
    private void noteMissResolved(Interest in, long key, BlockEntity be, WorldRegion owner) {
        in.missPending = false;
        interestMissesResolved++;
        Long ownerFirst = interestOwnerFirstSeen.get(owner);
        boolean afterSeed = in.missAtNanos > interestSeedUntilNanos
                && (ownerFirst == null || in.missAtNanos - ownerFirst > INTEREST_SEED_NANOS);
        if (afterSeed) interestMissesAfterSeed++;
        if (interestMissLogs < 50) {
            interestMissLogs++;
            LOGGER.info("GHOSTZONES-INTEREST-001 first read served one sync late: {} pos {} owner #{} reader {}{} ({} so far){}",
                    typeId(be), BlockPos.of(key), owner.getId(), in.missReader, afterSeed ? "" : " (seed phase)",
                    interestMissesResolved, in.missStack == null ? "" : " stack: " + in.missStack);
        }
    }

    /** Verify: full-band saves of {@code owner} under the caller's lock, compared with the filtered snapshot. */
    private java.util.Map<Long, net.minecraft.nbt.CompoundTag> verifyInterestAgainstFull(WorldRegion owner,
            java.util.List<LevelChunk> chunks, GhostSnapshot filtered) {
        interestVerifyRuns++;
        java.util.Map<Long, net.minecraft.nbt.CompoundTag> full = new java.util.HashMap<>();
        java.util.Map<Long, BlockEntity> bes = new java.util.HashMap<>();
        java.util.Set<Long> failed = new java.util.HashSet<>();
        for (LevelChunk chunk : chunks) {
            java.util.List<java.util.Map.Entry<BlockPos, BlockEntity>> entries = new java.util.ArrayList<>();
            for (java.util.Map.Entry<BlockPos, BlockEntity> e : chunk.getBlockEntities().entrySet()) {
                entries.add(new java.util.AbstractMap.SimpleImmutableEntry<>(e));
            }
            for (java.util.Map.Entry<BlockPos, BlockEntity> e : entries) {
                long k = e.getKey().asLong();
                bes.put(k, e.getValue());
                try {
                    full.put(k, e.getValue().saveWithFullMetadata());
                } catch (Throwable t) {
                    failed.add(k);
                }
            }
        }
        String mismatch = null;
        for (Long k : full.keySet()) {
            if (failed.contains(k)) continue;
            if (filtered.skipped.contains(k)) { interestVerifyExposure++; continue; }   // declared not saved: a read is a first read
            interestVerifyEntries++;
            net.minecraft.nbt.CompoundTag a = filtered.get(k), b = full.get(k);
            if (a == null) {
                mismatch = String.format("pos %s (%s): a full save exists but the filtered snapshot neither published nor skipped it",
                        BlockPos.of(k), typeId(bes.get(k)));
                break;
            }
            if (!a.equals(b)) {
                mismatch = String.format("pos %s (%s): published tag differs from the full save under the same lock%n  published=%s%n  full=%s",
                        BlockPos.of(k), typeId(bes.get(k)), clip(a.toString()), clip(b.toString()));
                break;
            }
        }
        if (mismatch == null) {
            for (Long k : filtered.keySet()) {
                if (!full.containsKey(k) && !failed.contains(k)) {
                    mismatch = String.format("pos %s published but has no block entity in the full save", BlockPos.of(k));
                    break;
                }
            }
        }
        if (mismatch == null) return filtered;
        interestVerifyMismatches++;
        interestDisabledReason = "verify mismatch at sync " + filtered.seq;
        interestActive = false;
        LOGGER.error("GHOSTZONES-INTEREST-001 VERIFY MISMATCH [{}] region #{}: {}{} -- interest filter DISABLED for this run,"
                        + " publishing the full band", level.dimension().location(), owner.getId(), mismatch,
                TEST_DROP_INTEREST ? " [TEST ghostZonesTestDropInterest active]" : "");
        return full;
    }

    public String nestworldGhostInterestStats() {
        if (!INTEREST_FLAG) return "interest=off (-Dnestworld.ghostZonesInterest=false)";
        long calls = interestCallsFiltered + interestCallsFull;
        return String.format(java.util.Locale.ROOT,
                "interest=%s%s set=%,d (max %,d, retain %ds, slab %d block(s), seed %ds%s) syncs filtered/full=%,d/%,d ownerSeedSyncs=%,d lockSkips=%,d"
                        + " saved/skipped per sync=%.1f/%.1f last=%,d/%,d evicted=%,d | reads=%,d firstReads=%,d resolvedLate=%,d"
                        + " (after seed %,d) staleErrors=%d | verify every=%d runs=%,d entries=%,d exposure=%,d mismatches=%,d%s",
                interestActive ? "ACTIVE" : "DISABLED", interestDisabledReason == null ? "" : " (" + interestDisabledReason + ")",
                interest.size(), INTEREST_MAX, INTEREST_RETAIN_NANOS / 1_000_000_000L, INTEREST_SLAB_BLOCKS,
                INTEREST_SEED_NANOS / 1_000_000_000L, System.nanoTime() < interestSeedUntilNanos ? " ACTIVE" : "",
                interestCallsFiltered, interestCallsFull, interestOwnerSeedSyncs, interestLockSkips,
                calls == 0 ? 0.0 : (double) interestSavedTotal / Math.max(1, interestCallsFiltered),
                calls == 0 ? 0.0 : (double) interestSkippedTotal / Math.max(1, interestCallsFiltered),
                interestSavedThisCall, interestSkippedThisCall, interestEvicted, interestReads.sum(), interestFirstReads.sum(),
                interestMissesResolved, interestMissesAfterSeed, interestStaleErrors.get(), VERIFY_EVERY, interestVerifyRuns,
                interestVerifyEntries, interestVerifyExposure, interestVerifyMismatches,
                TEST_DROP_INTEREST ? " | TEST dropInterest=ON dropped=" + interestTestDropped : "");
    }

    private static String typeId(BlockEntity be) {
        if (be == null) return "?";
        net.minecraft.resources.ResourceLocation id =
                net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
        return id == null ? be.getType().toString() : id.toString();
    }

    private static String clip(String s) {
        return s.length() <= 600 ? s : s.substring(0, 600) + "...(" + s.length() + " chars)";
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
        return chunk == null ? null : new ChunkSnapshot(chunk, ownerRegion, this);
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
        private final BoundaryManager manager;

        ChunkSnapshot(LevelChunk chunk, WorldRegion ownerRegion, BoundaryManager manager) {
            this.chunk = chunk;
            this.ownerRegion = ownerRegion;
            this.manager = manager;
        }

        public BlockState getBlockState(BlockPos pos) {
            return chunk.getBlockState(pos);
        }

        @javax.annotation.Nullable
        public BlockEntity getBlockEntity(BlockPos pos) {
            java.util.Map<Long, net.minecraft.nbt.CompoundTag> snap = ownerRegion.nestworldGetGhostSnapshot();
            net.minecraft.nbt.CompoundTag tag = snap.get(pos.asLong());
            if (READ_DIAG) noteGhostRead(ownerRegion, pos, tag != null);
            if (snap instanceof GhostSnapshot gs && manager != null) manager.noteInterestRead(ownerRegion, pos, tag, gs);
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
