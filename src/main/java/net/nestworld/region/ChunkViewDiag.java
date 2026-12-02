package net.nestworld.region;

import java.util.concurrent.atomic.AtomicLong;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * CORE-LOG-HOTPATH-001: {@link RegionChunkView} getBlockEntity path telemetry. The region threads only increment
 * counters; the summary is emitted TIME-based by {@link DiagReporter} (never from the calling region thread), every
 * {@code -Dnestworld.chunkViewDiagPeriodSec} seconds (default 300; 0 = never).
 *
 * <p>Level: INFO only when the window had cross-region reads or a STALE fallback; an all-same-region window is DEBUG.
 * The WARN (STALE share of cross-region reads &gt; 10 %) keeps its threshold.
 *
 * <p>Counter semantics: each counter is an {@link AtomicLong}; a report drains it with {@code getAndSet(0)}, so every
 * increment is counted in exactly one window (no loss, no double count). The counters are drained one after another,
 * so one window's counters are not an atomic cross-counter snapshot: a read racing the drain may land in window N for
 * one counter and N+1 for another; sums over windows are exact.
 */
public final class ChunkViewDiag {
    static final Logger LOGGER = LogManager.getLogger("NestWorld/ChunkViewDiag");
    static final long PERIOD_SEC = Long.getLong("nestworld.chunkViewDiagPeriodSec", 300L);

    static final AtomicLong sameRegion = new AtomicLong(), ghostZone = new AtomicLong(), deepLockAcquired = new AtomicLong(),
            deepLockTimedOut = new AtomicLong(), deepLockInterrupted = new AtomicLong();

    /** Set by RegionChunkView (NestworldTuning.CROSS_REGION_READ_LOCK_TIMEOUT_NANOS); kept here so this class has no
     *  Minecraft-side dependency and is testable standalone. */
    static volatile long lockTimeoutMs = -1;

    private ChunkViewDiag() {}

    static {
        DiagReporter.every(PERIOD_SEC, ChunkViewDiag::report);
    }

    /** One drained window. */
    record Window(long same, long ghost, long acquired, long timedOut, long interrupted) {
        long cross() { return ghost + acquired + timedOut + interrupted; }
        long total() { return same + cross(); }
        Level level() { return cross() > 0 || timedOut > 0 ? Level.INFO : Level.DEBUG; }
        boolean warn() { return timedOut > 0 && cross() > 0 && (100.0 * timedOut / cross()) > 10.0; }
    }

    /** Drain every counter (sum-then-reset per counter, see class doc). */
    static Window drain() {
        return new Window(sameRegion.getAndSet(0), ghostZone.getAndSet(0), deepLockAcquired.getAndSet(0),
                deepLockTimedOut.getAndSet(0), deepLockInterrupted.getAndSet(0));
    }

    /** Reporter thread. */
    static void report() {
        Window w = drain();
        if (w.total() == 0) return;
        Level lv = w.level();
        if (LOGGER.isEnabled(lv)) {
            LOGGER.log(lv, "cross-region getBlockEntity() over last {}s ({} attempts): same-region={} ({}%) ghost-zone={} "
                            + "deep-lock-acquired={} deep-lock-STALE-fallback={} interrupted={} — cross-region share={}%",
                    PERIOD_SEC, w.total(), w.same, pct(w.same, w.total()), w.ghost, w.acquired, w.timedOut, w.interrupted,
                    pct(w.cross(), w.total()));
        }
        if (w.warn()) {
            LOGGER.warn("{}% of cross-region reads in the last {}s degraded to a STALE best-effort fallback (lock timeout after "
                            + "{}ms) — a network/multiblock mod's live state may be reading briefly-out-of-date data across a region "
                            + "border under this load.",
                    String.format("%.1f", 100.0 * w.timedOut / w.cross()), PERIOD_SEC,
                    lockTimeoutMs);
        }
    }

    private static String pct(long a, long b) {
        return b == 0 ? "0.0" : String.format("%.1f", 100.0 * a / b);
    }
}
