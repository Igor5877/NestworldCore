package net.nestworld.region;

import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.MinecraftServer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * STOP-SAVE-001 (docs/STOP-SAVE-001.md): the world must be saved even when the shutdown goes wrong.
 *
 * <p>Item 1 — save first: right after the tick loop exits on a normal stop, BEFORE ServerStoppingEvent handlers (mods,
 * spark upload) and before region shutdown, run the same save the 5-minute autosave runs
 * ({@code MinecraftServer.saveEverything(suppressLog=true, flush=false, force)}: players, level data, dirty chunks,
 * entities — with the free-running-region save rendezvous inside {@code ServerLevel.save}). {@code force=true} because a
 * stop saves even after {@code /save-off} (vanilla stopServer does the same). Flag {@code -Dnestworld.stopSaveFirst}
 * (default true).
 *
 * <p>The chunk-write counter ({@link #onChunkWritten}, called from {@code ChunkMap.save} after a successful write) feeds
 * the log line and the progress-aware shutdown watchdog.
 */
public final class StopSave {
    private static final Logger LOGGER = LogManager.getLogger("NestWorld/StopSave");

    public static final boolean STOP_SAVE_FIRST =
            !"false".equalsIgnoreCase(System.getProperty("nestworld.stopSaveFirst", "true"));

    // ---- TEST-ONLY flags (default off; never on a real server)
    /** Sleep this many ms after every chunk written once the stop sequence has begun (slow-save test). */
    static final long TEST_SLOW_STOP_CHUNK_MS = Long.getLong("nestworld.test.slowStopSaveChunkMs", 0L);

    /** A ServerStoppingEvent handler (Core's own) that never returns (hung-handler test). */
    static final boolean TEST_HANG_STOPPING_HANDLER = Boolean.getBoolean("nestworld.test.hangStoppingHandler");

    private static final AtomicLong CHUNKS_WRITTEN = new AtomicLong();
    private static volatile long lastChunkWriteNanos;
    private static volatile boolean stopping;

    private StopSave() {}

    /** ChunkMap.save, after a chunk was serialised and handed to the region-file writer (any thread). */
    public static void onChunkWritten() {
        CHUNKS_WRITTEN.incrementAndGet();
        lastChunkWriteNanos = System.nanoTime();
        if (TEST_SLOW_STOP_CHUNK_MS > 0 && stopping) {
            try {
                Thread.sleep(TEST_SLOW_STOP_CHUNK_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public static long chunksWritten() {
        return CHUNKS_WRITTEN.get();
    }

    public static long lastChunkWriteNanos() {
        return lastChunkWriteNanos;
    }

    public static boolean isStopping() {
        return stopping;
    }

    /**
     * MinecraftServer.runServer, right after {@code while (running)} exits normally (Server thread), before
     * ServerLifecycleHooks.handleServerStopping.
     */
    public static void onTickLoopExit(MinecraftServer server) {
        stopping = true;
        if (!STOP_SAVE_FIRST) {
            LOGGER.info("[NestWorld/StopSave] pre-stop save disabled (-Dnestworld.stopSaveFirst=false)");
            return;
        }
        long t0 = System.nanoTime();
        long c0 = CHUNKS_WRITTEN.get();
        int players = server.getPlayerList() != null ? server.getPlayerList().getPlayerCount() : 0;
        try {
            server.saveEverything(true, false, true);
            LOGGER.info("[NestWorld/StopSave] pre-stop save done in {} ms (players {}, chunks {})",
                    (System.nanoTime() - t0) / 1_000_000L, players, CHUNKS_WRITTEN.get() - c0);
        } catch (Throwable t) {
            // Never let the extra save break the normal stop path: stopServer() still saves afterwards.
            LOGGER.error("[NestWorld/StopSave] pre-stop save failed after {} ms (chunks {}); continuing the normal stop",
                    (System.nanoTime() - t0) / 1_000_000L, CHUNKS_WRITTEN.get() - c0, t);
        }
    }

    /** TEST ONLY: NestworldRegionSystem.onServerStopping calls this first; hangs forever when the test flag is set. */
    public static void testHangStoppingHandler() {
        if (!TEST_HANG_STOPPING_HANDLER) return;
        LOGGER.warn("[NestWorld/StopSave] TEST: ServerStoppingEvent handler hanging forever (-Dnestworld.test.hangStoppingHandler)");
        while (true) {
            try {
                Thread.sleep(60_000L);
            } catch (InterruptedException ignored) {
                // keep hanging: the test simulates a handler that ignores interrupts
            }
        }
    }
}
