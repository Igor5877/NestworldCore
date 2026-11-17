package net.nestworld.compat.ae2.glue;

import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.me.Grid;
import appeng.me.storage.NetworkStorage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Read-only diagnostic (`/nwcompatae2 cost mounts`): per grid with &gt; 50 nodes, the NetworkStorage mounts by
 * (outer class → delegate class), how many keys each contributes and how long one getAvailableStacks of that mount takes
 * (one pass, MAIN, inside the command). Input for a per-mount memo design of the full-network aggregation.
 */
public final class MountCensus {
    private MountCensus() { }

    public static String render() {
        StringBuilder b = new StringBuilder("mountCensus");
        try {
            Field pf = NetworkStorage.class.getDeclaredField("priorityInventory"); pf.setAccessible(true);
            Method del = null;
            try { del = Class.forName("appeng.me.storage.DelegatingMEInventory").getDeclaredMethod("getDelegate"); del.setAccessible(true); }
            catch (Throwable ignored) { }
            for (Grid g : appeng.hooks.ticking.TickHandler.instance().getGridList()) {
                if (g.size() < 50) continue;
                IStorageService ss = g.getStorageService();
                NetworkStorage ns = (NetworkStorage) ss.getInventory();
                @SuppressWarnings("unchecked") NavigableMap<Integer, List<MEStorage>> pi = (NavigableMap<Integer, List<MEStorage>>) pf.get(ns);
                Map<String, long[]> rows = new TreeMap<>();   // {mounts, keys, nanos}
                int mounts = 0;
                for (List<MEStorage> list : pi.values())
                    for (MEStorage m : list) {
                        mounts++;
                        String k = m.getClass().getName();
                        Object inner = m;
                        for (int d = 0; d < 4 && del != null && del.getDeclaringClass().isInstance(inner); d++) {
                            inner = del.invoke(inner);
                            if (inner != null) k += " > " + inner.getClass().getName();
                        }
                        KeyCounter kc = new KeyCounter();
                        long t0 = System.nanoTime();
                        m.getAvailableStacks(kc);
                        long dt = System.nanoTime() - t0;
                        long[] r = rows.computeIfAbsent(k, x -> new long[3]);
                        r[0]++; r[1] += kc.size(); r[2] += dt;
                    }
                KeyCounter all = new KeyCounter();
                long t0 = System.nanoTime(); ns.getAvailableStacks(all); long dt = System.nanoTime() - t0;
                b.append(String.format("%n grid nodes=%d mounts=%d totalKeys=%d fullAggregation=%.3f ms", g.size(), mounts, all.size(), dt / 1e6));
                rows.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue()[2], x.getValue()[2])).limit(25).forEach(e ->
                        b.append(String.format("%n   %4d mounts %7d keys %8.3f ms  %s", e.getValue()[0], e.getValue()[1], e.getValue()[2] / 1e6, e.getKey())));
            }
        } catch (Throwable t) {
            b.append(" error ").append(t);
        }
        return b.toString();
    }
}
