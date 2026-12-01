package net.nestworld.compat.ae2.glue;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * AE2-NETDIAG-001 (0.9.10): per-JVM sliding 5-minute counters for netdiag and the last time a block callback of a host
 * position was deferred to another domain. Observation only: lock-free, bounded, never throws.
 */
public final class DiagWindows {
    private DiagWindows() {}

    public static final long WINDOW_MS = 5 * 60_000L;

    /** 300 one-second buckets; a bucket is reset lazily when its second comes round again. */
    public static final class Sliding {
        private static final int N = 300;
        private final AtomicLongArray sec = new AtomicLongArray(N), val = new AtomicLongArray(N);

        public void add(long n) {
            if (n <= 0) return;
            try {
                long s = System.currentTimeMillis() / 1000;
                int i = (int) (s % N);
                long old = sec.get(i);
                if (old != s && sec.compareAndSet(i, old, s)) val.set(i, 0);   // a racing add in the same reset may be lost: diagnostics
                val.addAndGet(i, n);
            } catch (Throwable ignored) {
                // observation only
            }
        }

        public long sum() {
            long now = System.currentTimeMillis() / 1000, t = 0;
            for (int i = 0; i < N; i++) if (now - sec.get(i) < N) t += val.get(i);
            return t;
        }
    }

    public static final Sliding formationPlaced = new Sliding(), formationRejected = new Sliding(),
            annihilationInserted = new Sliding(), blockCallbacksDeferred = new Sliding(), blockCallbacksInline = new Sliding();

    // ------------------------------------------------------------------ deferred block callbacks per host position

    /** key(level, pos) -> {lastDeferredMillis, deferredTotal}. Bounded: expired entries are pruned when it grows. */
    private static final Map<Long, long[]> DEFERRED_HOSTS = new ConcurrentHashMap<>();

    static long key(Object level, long pos) {
        return pos * 31 + (level == null ? 0 : System.identityHashCode(level));
    }

    static void hostDeferred(Object level, long pos) {
        try {
            if (DEFERRED_HOSTS.size() > 4096) {
                long cut = System.currentTimeMillis() - WINDOW_MS;
                DEFERRED_HOSTS.values().removeIf(v -> v[0] < cut);
                if (DEFERRED_HOSTS.size() > 4096) DEFERRED_HOSTS.clear();
            }
            long now = System.currentTimeMillis();
            DEFERRED_HOSTS.compute(key(level, pos), (k, v) -> {
                if (v == null) return new long[] { now, 1 };
                v[0] = now;
                v[1]++;
                return v;
            });
        } catch (Throwable ignored) {
            // observation only
        }
    }

    /** Last deferral (ms) of a block callback for the host at {@code pos} within the window, or 0. */
    static long deferredWithinWindow(Object level, long pos) {
        long[] v = DEFERRED_HOSTS.get(key(level, pos));
        if (v == null) return 0;
        long t = v[0];
        return System.currentTimeMillis() - t <= WINDOW_MS ? t : 0;
    }
}
