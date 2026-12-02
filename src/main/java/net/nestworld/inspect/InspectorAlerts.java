package net.nestworld.inspect;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.LongSupplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;

/**
 * Inspector alerts (owner 2026-11-30: ops in chat + the in-game screen; no Discord). See
 * docs/contracts/InspectorProtocol.md "Alerts".
 *
 * <pre>
 * InspectorAlerts
 * Responsibility:
 *   Evaluate simple threshold rules over the once-per-second inspector sample and keep the set of active alerts.
 * Does:
 *   - rules (defaults, -D overridable): lowTps (TPS &lt; 18 for 60 s, clears after 30 s &gt;= 18); dimSlow:&lt;dim&gt;
 *     (dimension tick &gt; 50 ms for 60 s, clears after 30 s); heapGrowth (min heap-after-GC of 6 consecutive
 *     10-minute blocks strictly rising and the last &gt;= 50 % of max heap); fullGc (&gt; 3 old-generation GCs in
 *     10 min); autoPin (a new auto-pin reason recorded); counter:&lt;id&gt; (a watched mismatch counter increased);
 *     event:&lt;id&gt; ({@link #report} by Core/addon code). Events expire after 10 minutes.
 *   - hands every NEW alert to the delivery hook (chat to ops, rate-limited, and push to subscribed inspector clients).
 * Does NOT:
 *   - change anything in the game; read any game state itself (the collector passes plain numbers).
 * Threading:
 *   {@link #report}/{@link #watchCounter} -&gt; any thread (lock-free queues/maps);
 *   {@link Engine} -&gt; collector thread only.
 * Failure:
 *   a watched counter that throws is skipped for that second.
 * Lifecycle:
 *   one Engine per collector (per server start); the report queue and watched counters are JVM-wide.
 * </pre>
 */
public final class InspectorAlerts {
    private InspectorAlerts() {}

    static final float LOW_TPS = Float.parseFloat(System.getProperty("nestworld.inspector.alert.lowTps", "18"));
    static final float SLOW_DIM_MS = Float.parseFloat(System.getProperty("nestworld.inspector.alert.dimMs", "50"));
    static final int RAISE_SECONDS = Integer.getInteger("nestworld.inspector.alert.raiseSeconds", 60);
    static final int CLEAR_SECONDS = Integer.getInteger("nestworld.inspector.alert.clearSeconds", 30);
    static final int HEAP_BLOCKS = Integer.getInteger("nestworld.inspector.alert.heapBlocks", 6);
    static final double HEAP_MIN_SHARE = 0.5;
    static final int FULL_GC_LIMIT = 3;
    static final long EVENT_TTL_MS = 10 * 60_000L;

    /** One alert as shown to clients: {@code key} is a translation key suffix, {@code args} its arguments. */
    public record Alert(String id, String key, List<String> args, String english, long sinceMs, boolean event) {
        CompoundTag toNbt() {
            CompoundTag c = new CompoundTag();
            c.putString("id", id);
            c.putString("key", key);
            ListTag a = new ListTag();
            for (String s : args) a.add(StringTag.valueOf(s));
            c.put("args", a);
            c.putString("text", english);
            c.putLong("since", sinceMs);
            c.putBoolean("event", event);
            return c;
        }
    }

    // ------------------------------------------------------------------ public API (any thread)

    record Reported(String id, String text, long ms) {}
    private static final ConcurrentLinkedQueue<Reported> REPORTED = new ConcurrentLinkedQueue<>();
    private static final Map<String, Object[]> COUNTERS = new ConcurrentHashMap<>();   // id -> {text, supplier}

    /**
     * Raise a one-shot alert (e.g. a verify mode found a mismatch). Shown to ops in chat (rate-limited) and in the
     * inspector for 10 minutes. Cheap, never blocks, never throws; at most 64 queued between collector seconds.
     */
    public static void report(String id, String text) {
        report(REPORTED, id, text);
    }

    static void report(ConcurrentLinkedQueue<Reported> q, String id, String text) {
        if (id == null || text == null || q.size() >= 64) return;
        q.add(new Reported(clip(id, 48), clip(text, 200), System.currentTimeMillis()));
    }

    /**
     * Watch a monotonically growing counter (e.g. a verify-mode mismatch count). Polled once per second on the
     * collector thread; an increase raises {@code counter:<id>}. A decrease is taken as a reset (new baseline).
     */
    public static void watchCounter(String id, String text, LongSupplier counter) {
        watchCounter(COUNTERS, id, text, counter);
    }

    static void watchCounter(Map<String, Object[]> m, String id, String text, LongSupplier counter) {
        if (id == null || counter == null) return;
        m.put(clip(id, 40), new Object[] {clip(text == null ? id : text, 200), counter});
    }

    private static String clip(String s, int n) { return s.length() <= n ? s : s.substring(0, n); }

    // ------------------------------------------------------------------ engine (collector thread)

    /** Plain per-second inputs; the collector fills it. */
    static final class Inputs {
        long nowMs;
        float tps = Float.NaN;
        final Map<String, Float> dimMs = new HashMap<>();
        /** min heap-after-GC (MB) of the last blocks, oldest first; null = not enough history yet. */
        float[] heapBlockMins;
        long heapMaxMb;
        int oldGcInWindow;
        /** newest auto-pin reason (epoch ms) and its key, or 0. */
        long newestAutoPinMs;
        String newestAutoPinKey = "";
    }

    static final class Engine {
        private final long startMs;
        private final Map<String, Alert> active = new LinkedHashMap<>();
        private int lowRun, okRun;
        private final Map<String, int[]> dimRuns = new HashMap<>();   // dim -> {slowRun, okRun}
        private long lastAutoPinSeen;
        private final Map<String, Long> counterBase = new HashMap<>();
        private final Map<String, Object[]> counters;
        private final ConcurrentLinkedQueue<Reported> reported;

        Engine(long startMs) {
            this(startMs, COUNTERS, REPORTED);
        }

        /** Test constructor: private counter map and report queue (never the JVM-wide ones). */
        Engine(long startMs, Map<String, Object[]> counters, ConcurrentLinkedQueue<Reported> reported) {
            this.startMs = startMs;
            this.lastAutoPinSeen = startMs;
            this.counters = counters;
            this.reported = reported;
        }

        /** Evaluates one second; returns the alerts raised in this call (already added to the active set). */
        List<Alert> evaluate(Inputs in) {
            List<Alert> raised = new ArrayList<>(2);
            long now = in.nowMs;
            // lowTps
            if (!Float.isNaN(in.tps)) {
                if (in.tps < LOW_TPS) { lowRun++; okRun = 0; } else { okRun++; lowRun = 0; }
                if (lowRun >= RAISE_SECONDS) raise(raised, "lowTps", "lowTps", List.of(fmt(in.tps)),
                        "TPS below " + fmt(LOW_TPS) + " for " + RAISE_SECONDS + " s (now " + fmt(in.tps) + ")", now, false);
                if (okRun >= CLEAR_SECONDS) active.remove("lowTps");
            }
            // dimSlow
            for (Map.Entry<String, Float> e : in.dimMs.entrySet()) {
                int[] r = dimRuns.computeIfAbsent(e.getKey(), k -> new int[2]);
                if (e.getValue() > SLOW_DIM_MS) { r[0]++; r[1] = 0; } else { r[1]++; r[0] = 0; }
                String id = "dimSlow:" + e.getKey();
                if (r[0] >= RAISE_SECONDS) raise(raised, id, "dimSlow", List.of(e.getKey(), fmt(e.getValue())),
                        "Dimension " + e.getKey() + " above " + fmt(SLOW_DIM_MS) + " ms/tick for " + RAISE_SECONDS + " s", now, false);
                if (r[1] >= CLEAR_SECONDS) active.remove(id);
            }
            for (Iterator<String> it = dimRuns.keySet().iterator(); it.hasNext(); ) {
                String d = it.next();
                if (!in.dimMs.containsKey(d)) { it.remove(); active.remove("dimSlow:" + d); }
            }
            // heapGrowth
            boolean growing = heapGrowing(in.heapBlockMins, in.heapMaxMb);
            if (growing) {
                float last = in.heapBlockMins[in.heapBlockMins.length - 1];
                raise(raised, "heapGrowth", "heapGrowth", List.of(Integer.toString((int) last), Long.toString(in.heapMaxMb)),
                        "Heap after GC rising for " + HEAP_BLOCKS * 10 + " min, now " + (int) last + " of " + in.heapMaxMb
                                + " MB - possible leak, plan a restart", now, false);
            } else {
                active.remove("heapGrowth");
            }
            // fullGc
            if (in.oldGcInWindow > FULL_GC_LIMIT) {
                raise(raised, "fullGc", "fullGc", List.of(Integer.toString(in.oldGcInWindow)),
                        in.oldGcInWindow + " full GCs in 10 min - heap nearly full", now, false);
            } else if (in.oldGcInWindow <= 1) {
                active.remove("fullGc");
            }
            // autoPin (event)
            if (in.newestAutoPinMs > lastAutoPinSeen) {
                lastAutoPinSeen = in.newestAutoPinMs;
                raise(raised, "autoPin:" + in.newestAutoPinKey, "autoPin", List.of(in.newestAutoPinKey),
                        "Auto-pin fired: " + in.newestAutoPinKey + " now ticks on MAIN (see /nestworld pinreasons)", now, true);
            }
            // watched counters (events)
            for (Map.Entry<String, Object[]> e : counters.entrySet()) {
                long v;
                try {
                    v = ((LongSupplier) e.getValue()[1]).getAsLong();
                } catch (Throwable t) {
                    continue;
                }
                Long base = counterBase.put(e.getKey(), v);
                if (base != null && v > base) {
                    raise(raised, "counter:" + e.getKey(), "counter", List.of(e.getKey(), Long.toString(v - base)),
                            e.getValue()[0] + " (+" + (v - base) + ")", now, true);
                }
            }
            // reported events
            for (Reported r; (r = reported.poll()) != null; ) {
                raise(raised, "event:" + r.id(), "event", List.of(r.id(), r.text()), r.text(), now, true);
            }
            // expire events
            active.values().removeIf(a -> a.event() && now - a.sinceMs() > EVENT_TTL_MS);
            return raised;
        }

        private void raise(List<Alert> raised, String id, String key, List<String> args, String english, long now, boolean event) {
            Alert old = active.get(id);
            if (old != null && !event) return;   // still active: raised once
            Alert a = new Alert(id, key, args, english, now, event);
            active.put(id, a);
            raised.add(a);
        }

        List<Alert> active() { return new ArrayList<>(active.values()); }

        long startMs() { return startMs; }
    }

    static boolean heapGrowing(float[] blockMins, long maxMb) {
        if (blockMins == null || blockMins.length < HEAP_BLOCKS || maxMb <= 0) return false;
        int from = blockMins.length - HEAP_BLOCKS;
        for (int k = from; k < blockMins.length; k++) {
            if (Float.isNaN(blockMins[k]) || blockMins[k] <= 0) return false;
            if (k > from && blockMins[k] <= blockMins[k - 1]) return false;
        }
        return blockMins[blockMins.length - 1] >= maxMb * HEAP_MIN_SHARE;
    }

    static String fmt(float v) { return String.format(java.util.Locale.ROOT, "%.1f", v); }

    static CompoundTag toNbt(List<Alert> alerts) {
        CompoundTag t = new CompoundTag();
        ListTag l = new ListTag();
        for (Alert a : alerts) l.add(a.toNbt());
        t.put("alerts", l);
        return t;
    }
}
