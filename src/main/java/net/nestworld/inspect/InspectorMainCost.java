package net.nestworld.inspect;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * MAIN-thread share of the Core's existing exact tick attribution ({@code net.nestworld.region.TickAttribution}):
 * the same measured nanoseconds, additionally summed per mod and per block-entity type when they were spent on the
 * server thread. Not a second profiler — the timing is TickAttribution's; this only adds a second bucket.
 *
 * <pre>
 * InspectorMainCost
 * Responsibility:
 *   Count MAIN-thread entity/block-entity tick nanoseconds per mod and per BE type while an inspector client looks.
 * Does:
 *   - nothing unless {@link #ACTIVE} (volatile) is true; ACTIVE is true only while at least one inspector session is
 *     subscribed to the Mods view (set/cleared by InspectorServer), so with no inspector client the hot-path cost is
 *     one volatile read per TickAttribution call (measured, see docs/contracts/InspectorProtocol.md "Cost").
 * Does NOT:
 *   - time anything; see BE ticks of dimensions that the Core does not manage (vanilla BE loop is not instrumented
 *     by TickAttribution — open point A2).
 * Threading:
 *   add* -&gt; any thread (counts only when the caller is the captured server thread); snapshot -&gt; collector thread.
 * </pre>
 */
public final class InspectorMainCost {
    private InspectorMainCost() {}

    /** Hot-path guard: read once per TickAttribution call / per BE batch flush. */
    public static volatile boolean ACTIVE;
    static volatile Thread main;

    static final Map<String, LongAdder> MOD = new ConcurrentHashMap<>(), TYPE = new ConcurrentHashMap<>(),
            ENTITY_MOD = new ConcurrentHashMap<>();
    static final LongAdder TOTAL = new LongAdder();

    /** True when the current thread is the server thread and counting is on. */
    public static boolean counting() {
        return ACTIVE && Thread.currentThread() == main;
    }

    /** One block-entity type's nanoseconds on MAIN (caller checked {@link #counting}). */
    public static void blockEntity(String typeId, long nanos) {
        TYPE.computeIfAbsent(typeId, k -> new LongAdder()).add(nanos);
        int cut = typeId.indexOf(':');
        MOD.computeIfAbsent(cut < 0 ? typeId : typeId.substring(0, cut), k -> new LongAdder()).add(nanos);
        TOTAL.add(nanos);
    }

    /** One entity tick on MAIN (caller checked {@link #counting}). */
    public static void entity(String modId, long nanos) {
        ENTITY_MOD.computeIfAbsent(modId, k -> new LongAdder()).add(nanos);
        MOD.computeIfAbsent(modId, k -> new LongAdder()).add(nanos);
        TOTAL.add(nanos);
    }

    record Cost(String key, long nanos) {}

    /** Cumulative values (since counting started) of one map, unsorted. */
    static List<Cost> snapshot(Map<String, LongAdder> m) {
        List<Cost> out = new ArrayList<>(m.size());
        for (Map.Entry<String, LongAdder> e : m.entrySet()) out.add(new Cost(e.getKey(), e.getValue().sum()));
        return out;
    }

    static void reset() {
        MOD.clear();
        TYPE.clear();
        ENTITY_MOD.clear();
        TOTAL.reset();
    }
}
