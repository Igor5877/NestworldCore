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
    static volatile long TEST_SLOW_STOP_CHUNK_MS = Long.getLong("nestworld.test.slowStopSaveChunkMs", 0L);
    /** Slow-save test: at stop, mark the loaded spawn-area chunks dirty and spread this many ms of sleep over their writes. */
    static final long TEST_SLOW_STOP_TOTAL_MS = Long.getLong("nestworld.test.slowStopSaveTotalMs", 0L);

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

    private static final AtomicLong DEAD_CHUNK_SAVES_REFUSED = new AtomicLong();

    /**
     * CHUNK-BE-SAVE-001: ChunkMap.save refused to serialise a LevelChunk that ServerLevel.unload had already cleared
     * (main thread). Logged for the first 20 and then every 1000th, with the stack of the first one.
     */
    public static void onDeadChunkSaveRefused(net.minecraft.world.level.ChunkPos pos) {
        long n = DEAD_CHUNK_SAVES_REFUSED.incrementAndGet();
        if (n <= 20 || n % 1000 == 0) {
            LOGGER.warn("[NestWorld/ChunkSave] CHUNK-BE-SAVE-001: refused to save already-unloaded chunk {} on {} "
                    + "(a stale reference marked it unsaved after its unload; its unload save stays on disk) -- refused so far: {}",
                    pos, Thread.currentThread().getName(), n, n == 1 ? new Throwable("stack of the first refusal") : null);
        }
    }

    public static long deadChunkSavesRefused() {
        return DEAD_CHUNK_SAVES_REFUSED.get();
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
        if (TEST_SLOW_STOP_TOTAL_MS > 0) testMarkSpawnChunksDirty(server);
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

    /** TEST ONLY (Server thread, at stop): make the save slow AND progressing — every loaded chunk within 16 chunks of
     *  spawn is marked unsaved and the configured total is spread as a per-chunk sleep over their writes. */
    private static void testMarkSpawnChunksDirty(MinecraftServer server) {
        net.minecraft.server.level.ServerLevel ow = server.overworld();
        net.minecraft.core.BlockPos spawn = ow.getSharedSpawnPos();
        int n = 0;
        for (int dx = -16; dx <= 16; dx++) {
            for (int dz = -16; dz <= 16; dz++) {
                net.minecraft.world.level.chunk.LevelChunk c =
                        ow.getChunkSource().getChunkNow((spawn.getX() >> 4) + dx, (spawn.getZ() >> 4) + dz);
                if (c != null) { c.setUnsaved(true); n++; }
            }
        }
        if (n > 0) TEST_SLOW_STOP_CHUNK_MS = Math.max(1, TEST_SLOW_STOP_TOTAL_MS / n);
        LOGGER.warn("[NestWorld/StopSave] TEST: slow save -- {} spawn-area chunks marked dirty, {} ms sleep per chunk write",
                n, TEST_SLOW_STOP_CHUNK_MS);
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

    // ------------------------------------------------------------------ item 4: tick-watchdog exit guard + emergency copy

    /**
     * Exit guard (default ON): from the moment the vanilla ServerWatchdog decides to kill the server, the JVM is halted
     * after {@link #EXIT_GUARD_MS} if the watchdog has not exited it by then. On 2026-11-30 the watchdog thread stalled
     * inside the crash-report path (a mod wraps CrashReport.saveToFile and walks every level's tickets/chunks while the
     * server thread is hung), never reached exit(), and the JVM had to be killed. {@code -Dnestworld.watchdogExitGuard=false}
     * restores that behaviour (negative control only).
     */
    public static final boolean WATCHDOG_EXIT_GUARD =
            !"false".equalsIgnoreCase(System.getProperty("nestworld.watchdogExitGuard", "true"));
    static final long EXIT_GUARD_MS = Long.getLong("nestworld.watchdogExitGuardMs", 30_000L);
    /** Emergency copy on watchdog fire. Default FALSE in this commit: the owner decides. */
    public static final boolean WATCHDOG_EMERGENCY_SAVE = Boolean.getBoolean("nestworld.watchdogEmergencySave");
    static final long EMERGENCY_TIMEOUT_MS = Long.getLong("nestworld.watchdogEmergencySaveTimeoutMs", 60_000L);

    // TEST ONLY
    /** "x,y,z": the first server tick that sees a non-air block there (overworld) hangs forever (tick-watchdog test). */
    static final String TEST_HANG_TICK_ON_BLOCK = System.getProperty("nestworld.test.hangTickOnBlock");
    /** Block the watchdog thread right before CrashReport.saveToFile (stands in for a mod wrapping saveToFile). */
    static final boolean TEST_BLOCK_CRASH_REPORT_SAVE = Boolean.getBoolean("nestworld.test.blockCrashReportSave");

    private static volatile Thread emergencyThread;
    private static volatile long emergencyDeadlineNanos;

    /**
     * ServerWatchdog (watchdog thread), right after it decided the server is hung. Arms the exit guard FIRST (so no later
     * step — crash report, mod wrappers, emergency copy — can keep the JVM alive past the bound), then optionally starts
     * the emergency copy on its own thread.
     *
     * <p>Emergency copy safety argument: the server thread is hung, possibly in the middle of mutating world state, so
     * nothing here writes to the live world. A dedicated thread READS player state and the loaded chunks that have unsaved
     * changes (from ChunkMap's copy-on-write visible-chunk map snapshot) and WRITES them only into a new directory
     * {@code nestworld-emergency/<timestamp>/} next to the world (player .dat files, region files per dimension). It calls
     * no mutating save API (no setUnsaved, no POI flush, no save cooldowns, no IOWorker). A read racing a half-finished
     * mutation can produce a torn chunk or player file in that directory, or an exception (caught per item); the live
     * world stays exactly as the last regular save left it, and the operator decides whether to apply the copy.
     * Entities (stored apart from chunks since 1.17) and level data are NOT copied.
     */
    public static void onWatchdogFired(net.minecraft.server.MinecraftServer server) {
        long guardMs = EXIT_GUARD_MS + (WATCHDOG_EMERGENCY_SAVE ? EMERGENCY_TIMEOUT_MS : 0L);
        if (WATCHDOG_EXIT_GUARD) {
            Thread guard = new Thread(() -> {
                try {
                    Thread.sleep(guardMs);
                } catch (InterruptedException ignored) {
                    return;
                }
                LOGGER.error("[NestWorld/StopSave] tick watchdog: JVM still alive {} ms after the watchdog decided to kill it"
                        + " (crash-report/exit path stalled) -- Runtime.halt(1)", guardMs);
                Runtime.getRuntime().halt(1);
            }, "NestWorld-Watchdog-Exit-Guard");
            guard.setDaemon(true);
            guard.start();
        }
        LOGGER.error("[NestWorld/StopSave] tick watchdog fired: exit guard {} ({} ms), emergency copy {}",
                WATCHDOG_EXIT_GUARD ? "armed" : "DISABLED", guardMs, WATCHDOG_EMERGENCY_SAVE ? "started" : "disabled");
        if (!WATCHDOG_EMERGENCY_SAVE) return;
        emergencyDeadlineNanos = System.nanoTime() + EMERGENCY_TIMEOUT_MS * 1_000_000L;
        Thread t = new Thread(() -> emergencyCopy(server), "NestWorld-Watchdog-Emergency-Copy");
        t.setDaemon(true);
        emergencyThread = t;
        t.start();
    }

    private static void emergencyCopy(net.minecraft.server.MinecraftServer server) {
        long t0 = System.nanoTime();
        int players = 0, chunks = 0, failed = 0;
        java.nio.file.Path root = null;
        try {
            java.nio.file.Path world = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).normalize();
            root = world.toAbsolutePath().getParent().resolve("nestworld-emergency").resolve(java.time.LocalDateTime.now()
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
            java.nio.file.Path pdir = root.resolve("playerdata");
            java.nio.file.Files.createDirectories(pdir);
            for (net.minecraft.server.level.ServerPlayer p : java.util.List.copyOf(server.getPlayerList().getPlayers())) {
                try {
                    net.minecraft.nbt.CompoundTag tag = p.saveWithoutId(new net.minecraft.nbt.CompoundTag());
                    net.minecraft.nbt.NbtIo.writeCompressed(tag, pdir.resolve(p.getStringUUID() + ".dat").toFile());
                    players++;
                } catch (Throwable e) {
                    failed++;
                }
            }
            for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
                net.minecraft.resources.ResourceLocation dim = level.dimension().location();
                java.nio.file.Path rdir = root.resolve(dim.getNamespace()).resolve(dim.getPath()).resolve("region");
                java.util.Map<Long, net.minecraft.world.level.chunk.storage.RegionFile> open = new java.util.HashMap<>();
                try {
                    for (net.minecraft.world.level.chunk.ChunkAccess c : level.getChunkSource().chunkMap.nestworldUnsavedChunksSnapshot()) {
                        if (System.nanoTime() > emergencyDeadlineNanos) break;
                        try {
                            net.minecraft.world.level.ChunkPos pos = c.getPos();
                            net.minecraft.nbt.CompoundTag tag = net.minecraft.world.level.chunk.storage.ChunkSerializer.write(level, c);
                            long key = net.minecraft.world.level.ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ());
                            net.minecraft.world.level.chunk.storage.RegionFile rf = open.get(key);
                            if (rf == null) {
                                java.nio.file.Files.createDirectories(rdir);
                                rf = new net.minecraft.world.level.chunk.storage.RegionFile(
                                        rdir.resolve("r." + pos.getRegionX() + "." + pos.getRegionZ() + ".mca"), rdir, true);
                                open.put(key, rf);
                            }
                            try (java.io.DataOutputStream out = rf.getChunkDataOutputStream(pos)) {
                                net.minecraft.nbt.NbtIo.write(tag, out);
                            }
                            chunks++;
                        } catch (Throwable e) {
                            failed++;
                        }
                    }
                } finally {
                    for (net.minecraft.world.level.chunk.storage.RegionFile rf : open.values()) {
                        try { rf.close(); } catch (Throwable ignored) { }
                    }
                }
            }
            LOGGER.error("[NestWorld/StopSave] emergency copy done in {} ms -> {} (players {}, chunks {}, failed {}); the live world"
                    + " was NOT modified -- see docs/STOP-SAVE-001.md before applying", (System.nanoTime() - t0) / 1_000_000L,
                    root, players, chunks, failed);
        } catch (Throwable e) {
            LOGGER.error("[NestWorld/StopSave] emergency copy failed after {} ms -> {} (players {}, chunks {}, failed {})",
                    (System.nanoTime() - t0) / 1_000_000L, root, players, chunks, failed, e);
        }
    }

    /** ServerWatchdog (watchdog thread), right before exit(): give the emergency copy the rest of its time budget. */
    public static void beforeWatchdogExit() {
        Thread t = emergencyThread;
        if (t == null) return;
        long left = (emergencyDeadlineNanos - System.nanoTime()) / 1_000_000L;
        try {
            if (left > 0) t.join(left);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) {
            LOGGER.error("[NestWorld/StopSave] emergency copy did not finish within {} ms -- exiting anyway", EMERGENCY_TIMEOUT_MS);
        }
    }

    /** TEST ONLY: ServerWatchdog, right before CrashReport.saveToFile. */
    public static void testBlockCrashReportSave() {
        if (!TEST_BLOCK_CRASH_REPORT_SAVE) return;
        LOGGER.warn("[NestWorld/StopSave] TEST: blocking the watchdog thread before CrashReport.saveToFile forever");
        while (true) {
            try {
                Thread.sleep(60_000L);
            } catch (InterruptedException ignored) {
            }
        }
    }

    private static int[] hangBlock;

    /** TEST ONLY (Server thread, ServerTickEvent START): hang the tick forever once the trigger block is placed. */
    public static void testHangTickIfRequested(net.minecraft.server.MinecraftServer server) {
        if (TEST_HANG_TICK_ON_BLOCK == null) return;
        if (hangBlock == null) {
            String[] p = TEST_HANG_TICK_ON_BLOCK.split(",");
            hangBlock = new int[] {Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim())};
        }
        net.minecraft.server.level.ServerLevel ow = server.overworld();
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(hangBlock[0], hangBlock[1], hangBlock[2]);
        if (ow == null || !ow.isLoaded(pos) || ow.getBlockState(pos).isAir()) return;
        LOGGER.warn("[NestWorld/StopSave] TEST: trigger block at {} present -- hanging the server tick forever", pos);
        while (true) {
            try {
                Thread.sleep(60_000L);
            } catch (InterruptedException ignored) {
            }
        }
    }
}
