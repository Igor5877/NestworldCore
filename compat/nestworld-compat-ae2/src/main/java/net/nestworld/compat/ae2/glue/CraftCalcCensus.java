package net.nestworld.compat.ae2.glue;

import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.AEKey;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Future;
import net.minecraftforge.server.ServerLifecycleHooks;

/** AE2-UNPIN-001 measurement only: crafting calculation starts per grid per tick, caller thread/requester, start cost, outcome. */
public final class CraftCalcCensus {
    private CraftCalcCensus() {}

    private static long calls, mainCalls, workerCalls, otherCalls, startNs, maxStartNs, done, simulated, ok, failedGet;
    private static final Map<String, long[]> BY_REQUESTER = new HashMap<>();       // class -> {calls, startNs, simulated}
    private static final Map<Object, int[]> LAST = new IdentityHashMap<>();         // service -> {tick, countThisTick}
    private static final TreeMap<Integer, Long> PER_TICK_HIST = new TreeMap<>();    // calls of one grid in one tick -> occurrences
    private static final Map<String, Long> SAME_KEY_REPEAT = new HashMap<>();
    private static final Map<Object, Map<AEKey, Integer>> LAST_KEYS_TICK = new IdentityHashMap<>();
    private static long sameKeySameTick;
    private static final ArrayDeque<Object[]> FUTURES = new ArrayDeque<>();         // {future, requesterClass}

    public static synchronized void record(Object service, Object requester, AEKey what, long ns, Future<ICraftingPlan> f) {
        calls++;
        if (Ae2Compat.onMainThread()) mainCalls++; else if (GridWorker.isWorkerThread()) workerCalls++; else otherCalls++;
        startNs += ns;
        if (ns > maxStartNs) maxStartNs = ns;
        String rc = requester == null ? "null" : requester.getClass().getSimpleName();
        long[] r = BY_REQUESTER.computeIfAbsent(rc, k -> new long[3]);
        r[0]++; r[1] += ns;
        var srv = ServerLifecycleHooks.getCurrentServer();
        int tick = srv == null ? 0 : srv.getTickCount();
        int[] last = LAST.computeIfAbsent(service, k -> new int[] { Integer.MIN_VALUE, 0 });
        Map<AEKey, Integer> keys = LAST_KEYS_TICK.computeIfAbsent(service, k -> new HashMap<>());
        if (last[0] != tick) {
            if (last[0] != Integer.MIN_VALUE) PER_TICK_HIST.merge(last[1], 1L, Long::sum);
            last[0] = tick; last[1] = 0; keys.clear();
        }
        last[1]++;
        if (what != null && keys.merge(what, 1, Integer::sum) > 1) sameKeySameTick++;
        if (f != null) FUTURES.add(new Object[] { f, rc });
        poll();
    }

    private static void poll() {
        int n = FUTURES.size();
        for (int i = 0; i < n; i++) {
            Object[] e = FUTURES.poll();
            @SuppressWarnings("unchecked") Future<ICraftingPlan> f = (Future<ICraftingPlan>) e[0];
            if (!f.isDone()) { FUTURES.add(e); continue; }
            done++;
            try {
                ICraftingPlan p = f.get();
                if (p != null && p.simulation()) { simulated++; BY_REQUESTER.get((String) e[1])[2]++; } else ok++;
            } catch (Exception ex) {
                failedGet++;
            }
        }
        while (FUTURES.size() > 100_000) FUTURES.poll();
    }

    public static synchronized String summary() {
        poll();
        StringBuilder sb = new StringBuilder("craftCalcCensus calls=" + calls + " main=" + mainCalls + " worker=" + workerCalls
                + " other=" + otherCalls + " startMs=" + startNs / 1_000_000 + " maxStartMs=" + String.format("%.2f", maxStartNs / 1e6)
                + " done=" + done + " missingItems(simulation)=" + simulated + " craftable=" + ok + " getFailed=" + failedGet
                + " sameKeySameTickRepeats=" + sameKeySameTick + "\n perGridPerTick(calls->occurrences)=" + PER_TICK_HIST + "\n byRequester:");
        BY_REQUESTER.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0])).limit(12).forEach(e ->
                sb.append("\n  ").append(e.getKey()).append(" calls=").append(e.getValue()[0]).append(" startMs=")
                        .append(e.getValue()[1] / 1_000_000).append(" missing=").append(e.getValue()[2]));
        return sb.toString();
    }
}
