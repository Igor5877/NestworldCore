package net.nestworld.region;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * STRUCTSEARCH-001: priority boost for the chunk the MAIN thread is synchronously blocked on.
 *
 * <p><b>Problem (CONFIRMED live 2026-11-17 + pi-smoke repro).</b> A structure search
 * ({@code /locate}, Explorer's Compass confirm step, explorer maps, dolphins, eyes of ender) calls
 * {@code ServerChunkCache.getChunk(x, z, STRUCTURE_STARTS, true)} on MAIN for a far, never-generated
 * chunk. MAIN then sits in {@code managedBlock(future::isDone)}. The chunk's tasks are ordered in
 * {@code ChunkTaskPriorityQueueSorter} by {@link ChunkHolder#getQueueLevel()} = its ticket level,
 * which for STRUCTURE_STARTS is ~44, the lowest priority there is. When a player has just
 * teleported into fresh terrain, hundreds of chunks at levels 31..44 are queued ahead of it, so
 * MAIN (which keeps running the OTHER chunks' main-thread tasks while it waits) only returns when
 * the whole backlog is generated: 46 s on pi-smoke, ~128 s live. No tick runs meanwhile.
 *
 * <p><b>Fix.</b> While MAIN waits on a holder, that holder reports queue level 0 and its already
 * queued tasks are re-sorted to level 0 (same {@code onLevelChange} resort vanilla uses when a
 * ticket level changes). The waited chunk's tasks are therefore dispatched next. When the wait
 * ends, any of its tasks still queued go back to the holder's real queue level.
 *
 * <p><b>Gameplay equivalence.</b> Only the ORDER in which already-requested chunk tasks are handed
 * to the worldgen/main/light mailboxes changes. No task is added, dropped, skipped or deferred; the
 * ticket levels, the requested status and the chunk contents are untouched (STRUCTURE_STARTS of a
 * chunk depends only on seed + position + registries, not on generation order). The search
 * returns the same answer, earlier. Kill switch: {@code -Dnestworld.mainWaitChunkPriority=false}.
 *
 * <p>Threading: {@link #begin}/{@link #end} run on MAIN only; the boost counter in ChunkHolder is
 * volatile because the sorter reads it on its own mailbox thread. Nested waits (a task executed
 * inside managedBlock blocks on another chunk) stack via the counter.
 */
public final class MainWaitChunkPriority {
    private static final Logger LOGGER = LogManager.getLogger("NestWorld/MainWaitChunkPriority");
    /** Waits longer than this are logged once each (evidence for live; rare by nature). */
    private static final long SLOW_WAIT_LOG_NANOS = 1_000_000_000L;

    public static final AtomicLong BOOSTED_WAITS = new AtomicLong();
    public static final AtomicLong BOOSTED_WAIT_NANOS = new AtomicLong();

    private MainWaitChunkPriority() {}

    /** Token returned by {@link #begin}; null = nothing boosted. */
    public static final class Boost {
        final ChunkMap chunkMap;
        final ChunkHolder holder;
        final ChunkStatus status;
        final long startNanos;

        Boost(ChunkMap chunkMap, ChunkHolder holder, ChunkStatus status) {
            this.chunkMap = chunkMap;
            this.holder = holder;
            this.status = status;
            this.startNanos = System.nanoTime();
        }
    }

    /**
     * Called by MAIN right before it blocks on {@code future}. Returns null (no-op) when the flag is
     * off, the future is already done or there is no holder.
     */
    public static Boost begin(ChunkMap chunkMap, ChunkHolder holder, ChunkStatus status, CompletableFuture<?> future) {
        if (!NestworldTuning.MAIN_WAIT_CHUNK_PRIORITY || holder == null || chunkMap == null || future.isDone()) {
            return null;
        }
        if (holder.nestworldBeginMainWaitBoost()) {
            // First waiter: move tasks already queued at the holder's real level to level 0.
            resort(chunkMap, holder, holder.nestworldRawQueueLevelSupplier(), 0);
        }
        return new Boost(chunkMap, holder, status);
    }

    /** Called by MAIN in a finally block after the wait. */
    public static void end(Boost boost) {
        if (boost == null) return;
        long waited = System.nanoTime() - boost.startNanos;
        BOOSTED_WAITS.incrementAndGet();
        BOOSTED_WAIT_NANOS.addAndGet(waited);
        if (boost.holder.nestworldEndMainWaitBoost()) {
            // Last waiter gone: whatever of this chunk is still queued at 0 goes back to its real level.
            resort(boost.chunkMap, boost.holder, ZERO, boost.holder.getQueueLevel());
        }
        if (waited >= SLOW_WAIT_LOG_NANOS) {
            LOGGER.info("main-thread getChunk({}, {}) waited {} ms with priority boost (queue level {})",
                    boost.holder.getPos(), boost.status, waited / 1_000_000L, boost.holder.getQueueLevel());
        }
    }

    private static final IntSupplier ZERO = () -> 0;
    private static final IntConsumer NO_SET = level -> {};

    private static void resort(ChunkMap chunkMap, ChunkHolder holder, IntSupplier from, int to) {
        // Same primitive vanilla uses on a ticket-level change; NO_SET: the holder's real queue level
        // is owned by DistanceManager/ChunkHolder and must not be overwritten by the boost.
        chunkMap.nestworldQueueSorter().onLevelChange(holder.getPos(), from, to, NO_SET);
    }
}
