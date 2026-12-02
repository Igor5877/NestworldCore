package net.nestworld.compat.mekanism.foreign;

import java.lang.reflect.Field;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import net.nestworld.compat.mekanism.glue.MekCompat;

/**
 * MEK-FOREIGN-THREAD-001 (docs/compat/MEK-FOREIGN-THREAD-001.md).
 *
 * <p>Responsibility: make every mutation of Mekanism shared state (transmitter networks and their buffers, transmitter
 * connection state, tile containers reachable through capabilities) mutually exclusive between the main thread (which
 * ticks the pinned {@code mekanism:} block entities and every transmitter network) and region threads (which tick the
 * unpinned Mekanism add-ons and foreign mods calling into Mekanism).
 *
 * <p>Mechanism: ONE global reentrant lock {@link #G}. It is taken by every thread at the entry points listed in the
 * mixins of {@code nestworld_compat_mekanism_foreign.mixins.json}: the network tick, transmitter ticks and lifecycle /
 * neighbour callbacks, Mekanism tile ticks that own containers, every capability proxy mutator and the logistical
 * transporter insert. Nothing is skipped, deferred or re-ordered: a thread that finds the lock held waits.
 *
 * <p>Deadlock rule (static, see the doc §4): G is the only lock this feature introduces; it is never requested while
 * holding the M-A registry/acceptor locks (those critical sections contain no callbacks); no code path that holds G
 * waits for another thread except through Core's bounded cross-region read protection. MAIN waits longer than
 * {@link #WATCH_MS} are logged with the holder's stack (diagnostic only).
 *
 * <p>Detector (independent of the guard, at the container layer): every container mutation resolves the container's
 * owner thread (the thread that last ticked the owning tile / multiblock; MAIN for network buffers) and counts a
 * FOREIGN access when the current thread differs, split into guarded (G held) / unguarded, per entry path. A per
 * container in-flight marker counts OVERLAPS (two threads inside a mutation of the same container at once).
 */
public final class ForeignGuard {
    /** -Dnestworld.compatMek.foreignGuard=off|global|fine ("true" = global, the 0.3.0 behaviour). */
    public static final String MODE;
    static {
        String m = System.getProperty("nestworld.compatMek.foreignGuard", "off").trim().toLowerCase(java.util.Locale.ROOT);
        MODE = m.equals("true") || m.equals("global") ? "global" : m.equals("fine") ? "fine" : "off";
    }
    public static final boolean GLOBAL = MODE.equals("global");
    public static final boolean FINE = MODE.equals("fine");
    public static final boolean GUARD = GLOBAL || FINE;
    public static final boolean DETECT = Boolean.getBoolean("nestworld.compatMek.foreignDetect");
    public static final boolean LEDGER = Boolean.getBoolean("nestworld.compatMek.foreignLedger");
    /** TEST-ONLY: drop one unit once per resource kind after a successful insert, bypassing the ledger. */
    public static final boolean TEST_LOSE_ONE = Boolean.getBoolean("nestworld.compatMek.testLoseOne");
    static final long WATCH_MS = Long.getLong("nestworld.compatMek.foreignWatchMs", 100);

    static final class Lock extends ReentrantLock {
        Thread holder() { return getOwner(); }
    }
    public static final Lock G = new Lock();

    public static volatile Thread mainThread;

    // ---- entry paths
    public static final int P_NONE = 0, P_NET = 1, P_TX_TICK = 2, P_TILE_TICK = 3, P_PROXY = 4, P_NEIGHBOR = 5,
            P_TX_LIFECYCLE = 6, P_TRANSPORTER = 7, P_REFRESH = 8;
    static final String[] PATH = {"UNWRAPPED", "networkTick", "transmitterTick", "tileTick", "capabilityProxy",
            "neighborChange", "transmitterLifecycle", "transporterInsert", "refreshConnections"};
    private static final ThreadLocal<int[]> OUTER = ThreadLocal.withInitial(() -> new int[2]); // [path, depth]

    // ---- counters
    static final LongAdder[] ENTRIES = newAdders(PATH.length), ENTRIES_OFFMAIN = newAdders(PATH.length);
    static final LongAdder waitsMain = new LongAdder(), waitsOther = new LongAdder(), waitNanosMain = new LongAdder(),
            waitNanosOther = new LongAdder();
    static final AtomicLong maxWaitNanosMain = new AtomicLong(), maxWaitNanosOther = new AtomicLong();
    static final ConcurrentHashMap<String, LongAdder> DETECT_COUNTS = new ConcurrentHashMap<>();
    static final LongAdder overlaps = new LongAdder(), unresolvedOwner = new LongAdder();
    static final ConcurrentHashMap<String, LongAdder> UNRESOLVED_BY = new ConcurrentHashMap<>();
    static final ConcurrentHashMap<String, LongAdder> OVERLAP_BY = new ConcurrentHashMap<>();
    static final ConcurrentHashMap<String, String> FIRST_STACK = new ConcurrentHashMap<>();

    private ForeignGuard() {
    }

    private static LongAdder[] newAdders(int n) {
        LongAdder[] a = new LongAdder[n];
        for (int i = 0; i < n; i++) a[i] = new LongAdder();
        return a;
    }

    public static boolean isMain(Thread t) {
        Thread m = mainThread;
        return m != null ? t == m : "Server thread".equals(t.getName());
    }

    // ================================================================================== guard
    /** Enter an entry point. Returns a token for {@link #exit}. Takes G when the guard is on. */
    public static int enter(int path) {
        return enter(path, true);
    }

    /** {@code lock=false}: path tagging / entry counting only (tile ticks of tiles that own no reachable container). */
    public static int enter(int path, boolean lock) {
        int[] o = OUTER.get();
        if (o[1]++ == 0) o[0] = path;
        if (DETECT) {
            ENTRIES[path].increment();
            if (!isMain(Thread.currentThread())) ENTRIES_OFFMAIN[path].increment();
        }
        if (GLOBAL && lock) { lock(); return path | LOCKED; }
        return path;
    }

    static final int LOCKED = 1 << 16;

    public static void exit(int token) {
        if ((token & LOCKED) != 0) unlock();
        int[] o = OUTER.get();
        if (--o[1] == 0) o[0] = P_NONE;
    }

    /** hold-time accounting of the outermost acquisition per thread (MAIN / other), long holds logged with path */
    private static final ThreadLocal<long[]> HOLD = ThreadLocal.withInitial(() -> new long[2]); // [acquiredNanos, path]
    static final LongAdder holdNanosMain = new LongAdder(), holdNanosOther = new LongAdder(), longHolds = new LongAdder();
    static final AtomicLong maxHoldNanosMain = new AtomicLong(), maxHoldNanosOther = new AtomicLong();
    static final long LONG_HOLD_NS = Long.getLong("nestworld.compatMek.foreignLongHoldMs", 50) * 1_000_000L;
    static final ConcurrentHashMap<String, LongAdder> LONG_HOLD_BY = new ConcurrentHashMap<>();

    private static void lock() {
        lock0();
        if (G.getHoldCount() == 1) { long[] h = HOLD.get(); h[0] = System.nanoTime(); h[1] = OUTER.get()[0]; }
    }

    private static void unlock() {
        if (G.getHoldCount() == 1) {
            long[] h = HOLD.get(); long d = System.nanoTime() - h[0];
            Thread cur = Thread.currentThread();
            if (isMain(cur)) { holdNanosMain.add(d); maxHoldNanosMain.accumulateAndGet(d, Math::max); }
            else { holdNanosOther.add(d); maxHoldNanosOther.accumulateAndGet(d, Math::max); }
            if (d > LONG_HOLD_NS) {
                longHolds.increment();
                LONG_HOLD_BY.computeIfAbsent(PATH[(int) h[1]] + "|" + (isMain(cur) ? "MAIN" : "OFF_MAIN"), k -> new LongAdder()).increment();
            }
        }
        G.unlock();
    }

    private static void lock0() {
        if (G.tryLock()) return;
        Thread cur = Thread.currentThread();
        boolean main = isMain(cur);
        long t0 = System.nanoTime();
        try {
            while (!G.tryLock(WATCH_MS, TimeUnit.MILLISECONDS)) {
                Thread h = G.holder();
                MekCompat.LOG.warn("[NW-MEK] MEK-FOREIGN-THREAD-001: {} waits {} ms for the Mekanism guard held by {}{}", cur.getName(),
                        (System.nanoTime() - t0) / 1_000_000, h == null ? "?" : h.getName(), h == null ? "" : stack(h.getStackTrace()));
            }
        } catch (InterruptedException ie) {
            G.lock(); // never give up the operation: an interrupted waiter still performs it under the guard
            Thread.currentThread().interrupt();
        }
        long d = System.nanoTime() - t0;
        if (main) { waitsMain.increment(); waitNanosMain.add(d); maxWaitNanosMain.accumulateAndGet(d, Math::max); }
        else { waitsOther.increment(); waitNanosOther.add(d); maxWaitNanosOther.accumulateAndGet(d, Math::max); }
    }

    static String stack(StackTraceElement[] st) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(st.length, 24); i++) sb.append("\n    at ").append(st[i]);
        return sb.toString();
    }

    // ================================================================================== fine-mode transmitter entries
    static final LongAdder l1NestedBlocking = new LongAdder();

    private static FineLocks.Leaf netLock(mekanism.common.content.network.transmitter.Transmitter<?, ?, ?> t) {
        if (t == null || !t.hasTransmitterNetwork()) return null;
        Object n = t.getTransmitterNetwork();
        return n instanceof ForeignNetworkLock l ? l.nestworld$l1() : null;
    }

    /**
     * Fine mode entry for transmitter work (tick, neighbour change, refresh, lifecycle): S.read + the L1 of the
     * transmitter's network. {@code deferrable}: when another network's L1 is already held by this thread and this one
     * is busy, the (idempotent, void) work is re-run at the release of the outermost L1 on this thread, same tick.
     */
    public static void runTx(int path, mekanism.common.content.network.transmitter.Transmitter<?, ?, ?> t, boolean deferrable, Runnable body) {
        int tag = enter(path, false);
        try {
            FineLocks.readLock();
            try {
                FineLocks.Leaf l = netLock(t);
                int a = FineLocks.acquireL1(l);
                if (a == -1) {
                    if (deferrable) {
                        FineLocks.deferAfterL1(() -> runTx(path, t, true, body));
                        return;
                    }
                    l1NestedBlocking.increment();
                    FineLocks.acquireL1Blocking(l);
                    a = 1;
                }
                try {
                    body.run();
                } finally {
                    if (a == 1) FineLocks.releaseL1(l);
                }
            } finally {
                FineLocks.readUnlock();
            }
        } finally {
            exit(tag);
        }
    }

    public static <T> T callTx(int path, mekanism.common.content.network.transmitter.Transmitter<?, ?, ?> t, Supplier<T> body) {
        Object[] out = new Object[1];
        runTx(path, t, false, () -> out[0] = body.get());
        @SuppressWarnings("unchecked") T r = (T) out[0];
        return r;
    }

    public static <T> T call(int path, Supplier<T> body) {
        int t = enter(path);
        try { return body.get(); } finally { exit(t); }
    }

    public static void run(int path, Runnable body) {
        int t = enter(path);
        try { body.run(); } finally { exit(t); }
    }

    // ================================================================================== detector
    /** owner resolution for container listeners: duck {@link ForeignOwner}, networks = MAIN, lambdas via captured args */
    private static final Map<Class<?>, Field[]> CAPTURED = new ConcurrentHashMap<>();
    private static Class<?> dynamicNetwork, transmitter;

    static Thread ownerOf(Object listener, int depth) {
        if (listener == null || depth > 3) return null;
        if (listener instanceof ForeignOwner fo) return fo.nestworld$ticker();
        try {
            if (dynamicNetwork == null) dynamicNetwork = Class.forName("mekanism.common.lib.transmitter.DynamicNetwork");
            if (transmitter == null) transmitter = Class.forName("mekanism.common.content.network.transmitter.Transmitter");
        } catch (ClassNotFoundException e) { return null; }
        if (dynamicNetwork.isInstance(listener)) return mainThread;
        if (transmitter.isInstance(listener)) {
            Object tile = ((mekanism.common.content.network.transmitter.Transmitter<?, ?, ?>) listener).getTransmitterTile();
            return tile instanceof ForeignOwner fo ? fo.nestworld$ticker() : null;
        }
        Field[] fs = CAPTURED.computeIfAbsent(listener.getClass(), c -> {
            if (!c.isSynthetic() && !c.getName().contains("$$Lambda")) return new Field[0];
            List<Field> l = new ArrayList<>();
            for (Field f : c.getDeclaredFields()) {
                if (f.getType().isPrimitive()) continue;
                try { f.setAccessible(true); l.add(f); } catch (RuntimeException ignored) { }
            }
            return l.toArray(new Field[0]);
        });
        for (Field f : fs) {
            try {
                Thread t = ownerOf(f.get(listener), depth + 1);
                if (t != null) return t;
            } catch (IllegalAccessException ignored) { }
        }
        return null;
    }

    /** Container mutation entry (outermost only). kind: energy/fluid/chemical/item. Returns true if it set the busy flag. */
    /** detector for refreshConnections on a transmitter that belongs to a (MAIN-ticked) network */
    /** GLOBAL: G held; FINE: the L1 of the network being refreshed is held (checked by FineLocks.refreshHeld). */
    static boolean guardedNow() {
        return FINE ? FineLocks.l1HeldAny() : G.isHeldByCurrentThread();
    }

    public static void refreshSeen(boolean hasNetwork) {
        if (!DETECT || !hasNetwork) return;
        Thread cur = Thread.currentThread();
        if (isMain(cur)) return;
        String key = PATH[OUTER.get()[0]] + "|OFF_MAIN->MAIN(network)|connectionState|" + (guardedNow() ? "guarded" : "UNGUARDED");
        DETECT_COUNTS.computeIfAbsent(key, k -> new LongAdder()).increment();
    }

    private static final ThreadLocal<Object> CUR_OP = new ThreadLocal<>();

    /**
     * One container mutation: detector + ledger around {@code op}. Nested mutations of the SAME container (e.g. insert
     * calling setStack) are neither detected nor recorded twice.
     */
    public static <T> T mutate(ForeignContainer c, String kind, Object listener, java.util.function.Supplier<T> op,
                               java.util.function.BiFunction<T, BigInteger, BigInteger> reported) {
        if (FINE) {
            FineLocks.Leaf leaf = FineLocks.leafOf(c, listener);
            FineLocks.lockLeaf(leaf);
            try {
                return mutate0(c, kind, listener, op, reported);
            } finally {
                FineLocks.unlockLeaf(leaf);
            }
        }
        return mutate0(c, kind, listener, op, reported);
    }

    private static <T> T mutate0(ForeignContainer c, String kind, Object listener, java.util.function.Supplier<T> op,
                               java.util.function.BiFunction<T, BigInteger, BigInteger> reported) {
        Object prev = CUR_OP.get();
        if (prev == c) return op.get();
        boolean busy = beforeMutation(c, kind, listener);
        BigInteger before = LEDGER && !ledgerSuppressed() ? c.nestworld$amount() : null;
        CUR_OP.set(c);
        try {
            T r = op.get();
            if (before != null && reported != null) {
                BigInteger d = reported.apply(r, before);
                if (d != null) record(c, kind, before, d);
            }
            return r;
        } finally {
            CUR_OP.set(prev);
            afterMutation(c, busy);
        }
    }

    public static boolean beforeMutation(ForeignContainer c, String kind, Object listener) {
        if (!DETECT) return false;
        Thread cur = Thread.currentThread();
        Thread owner = ownerOf(listener, 0);
        int path = OUTER.get()[0];
        if (owner == null) {
            unresolvedOwner.increment();
            UNRESOLVED_BY.computeIfAbsent(listener == null ? "null" : listener.getClass().getName(), k -> new LongAdder()).increment();
        } else if (owner != cur) {
            boolean held = FINE ? FineLocks.leafHeld(c, listener) : G.isHeldByCurrentThread();
            String key = PATH[path] + "|" + (isMain(cur) ? "MAIN" : "OFF_MAIN") + "->" + (isMain(owner) ? "MAIN" : "OFF_MAIN")
                    + "|" + kind + "|" + (held ? "guarded" : "UNGUARDED");
            DETECT_COUNTS.computeIfAbsent(key, k -> new LongAdder()).increment();
            if (!held) FIRST_STACK.computeIfAbsent(key, k -> cur.getName() + " owner=" + owner.getName() + stack(new Throwable().getStackTrace()));
        }
        Thread prev = c.nestworld$busy();
        if (prev != null && prev != cur) {
            overlaps.increment();
            OVERLAP_BY.computeIfAbsent(PATH[path] + "|" + kind, k -> new LongAdder()).increment();
            FIRST_STACK.computeIfAbsent("OVERLAP|" + kind, k -> cur.getName() + " vs " + prev.getName() + stack(new Throwable().getStackTrace()));
            return false;
        }
        if (prev == null) { c.nestworld$busy(cur); return true; }
        return false;
    }

    public static void afterMutation(ForeignContainer c, boolean setBusy) {
        if (setBusy) c.nestworld$busy(null);
    }

    // ================================================================================== ledger
    /** live tracked containers (weak) for the stop-time / on-demand check */
    static final Map<ForeignContainer, Boolean> TRACKED = Collections.synchronizedMap(new WeakHashMap<>());
    static final Object[] STRIPES = new Object[64];
    static { for (int i = 0; i < STRIPES.length; i++) STRIPES[i] = new Object(); }
    static final ConcurrentHashMap<String, LongAdder> LEDGER_OPS = new ConcurrentHashMap<>();
    public static final Map<String, AtomicBoolean> LOSE_DONE = new ConcurrentHashMap<>();
    private static final ThreadLocal<Integer> SUPPRESS = ThreadLocal.withInitial(() -> 0);

    public static boolean ledgerSuppressed() { return SUPPRESS.get() > 0; }

    public static void suppress(Runnable r) {
        SUPPRESS.set(SUPPRESS.get() + 1);
        try { r.run(); } finally { SUPPRESS.set(SUPPRESS.get() - 1); }
    }

    /** record a reported delta for container c whose amount BEFORE the op was {@code before} (first sighting = baseline) */
    public static void record(ForeignContainer c, String kind, BigInteger before, BigInteger reported) {
        Object s = STRIPES[System.identityHashCode(c) & (STRIPES.length - 1)];
        synchronized (s) {
            if (c.nestworld$expected() == null) {
                c.nestworld$expected(before);
                TRACKED.put(c, Boolean.TRUE);
            }
            c.nestworld$expected(c.nestworld$expected().add(reported));
        }
        LEDGER_OPS.computeIfAbsent(kind, k -> new LongAdder()).increment();
    }

    /** re-baseline after a deserialize (NBT load sets the content wholesale) */
    public static void rebase(ForeignContainer c, BigInteger now) {
        Object s = STRIPES[System.identityHashCode(c) & (STRIPES.length - 1)];
        synchronized (s) { if (c.nestworld$expected() != null) c.nestworld$expected(now); }
    }

    public static String ledgerReport() {
        Map<String, long[]> by = new TreeMap<>();
        Map<String, BigInteger> diff = new TreeMap<>();
        List<String> worst = new ArrayList<>();
        List<ForeignContainer> cs;
        synchronized (TRACKED) { cs = new ArrayList<>(TRACKED.keySet()); }
        for (ForeignContainer c : cs) {
            BigInteger exp;
            Object s = STRIPES[System.identityHashCode(c) & (STRIPES.length - 1)];
            synchronized (s) { exp = c.nestworld$expected(); }
            if (exp == null) continue;
            String kind = c.nestworld$kind();
            BigInteger act = c.nestworld$amount();
            BigInteger d = act.subtract(exp);
            long[] v = by.computeIfAbsent(kind, k -> new long[2]);
            v[0]++;
            if (d.signum() != 0) {
                v[1]++;
                diff.merge(kind, d.abs(), BigInteger::add);
                if (worst.size() < 8) worst.add(kind + " " + c + " expected=" + exp + " actual=" + act);
            }
        }
        StringBuilder sb = new StringBuilder("ledger{");
        for (Map.Entry<String, long[]> e : by.entrySet())
            sb.append(e.getKey()).append(": containers=").append(e.getValue()[0]).append(" mismatched=").append(e.getValue()[1])
                    .append(" |diff|=").append(diff.getOrDefault(e.getKey(), BigInteger.ZERO))
                    .append(" ops=").append(LEDGER_OPS.getOrDefault(e.getKey(), new LongAdder()).sum()).append("; ");
        sb.append("lostOneTestOnly=").append(LOSE_DONE.keySet()).append("}");
        if (!worst.isEmpty()) sb.append(" first: ").append(worst);
        return sb.toString();
    }

    // ================================================================================== report
    public static String report() {
        StringBuilder sb = new StringBuilder("MEK-FOREIGN-THREAD-001 mode=" + MODE + " detect=" + DETECT + " ledger=" + LEDGER
                + " testLoseOne=" + TEST_LOSE_ONE + "\nentries(all/offMain):");
        for (int i = 1; i < PATH.length; i++) sb.append(' ').append(PATH[i]).append('=').append(ENTRIES[i].sum()).append('/').append(ENTRIES_OFFMAIN[i].sum());
        sb.append("\nwaits main=").append(waitsMain.sum()).append(" (").append(waitNanosMain.sum() / 1_000_000).append(" ms, max ")
                .append(maxWaitNanosMain.get() / 1000).append(" us) other=").append(waitsOther.sum()).append(" (").append(waitNanosOther.sum() / 1_000_000)
                .append(" ms, max ").append(maxWaitNanosOther.get() / 1000).append(" us)");
        sb.append("\nholds main=").append(holdNanosMain.sum() / 1_000_000).append(" ms (max ").append(maxHoldNanosMain.get() / 1000)
                .append(" us) other=").append(holdNanosOther.sum() / 1_000_000).append(" ms (max ").append(maxHoldNanosOther.get() / 1000)
                .append(" us) longHolds(>").append(LONG_HOLD_NS / 1_000_000).append("ms)=").append(longHolds.sum()).append(' ').append(new TreeMap<>(LONG_HOLD_BY));
        sb.append("\nforeign container mutations (path|thread->owner|kind|guard):");
        new TreeMap<>(DETECT_COUNTS).forEach((k, v) -> sb.append("\n  ").append(k).append(" = ").append(v.sum()));
        sb.append("\noverlaps=").append(overlaps.sum()).append(' ');
        new TreeMap<>(OVERLAP_BY).forEach((k, v) -> sb.append(k).append('=').append(v.sum()).append(' '));
        sb.append(" unresolvedOwner=").append(unresolvedOwner.sum());
        UNRESOLVED_BY.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum())).limit(6)
                .forEach(e -> sb.append("\n  unresolved listener ").append(e.getKey()).append(" = ").append(e.getValue().sum()));
        if (FINE) sb.append('\n').append(FineLocks.report()).append(" l1NestedBlocking(must be 0)=").append(l1NestedBlocking.sum());
        sb.append('\n').append(RefreshFast.report());
        if (LEDGER) sb.append('\n').append(ledgerReport());
        return sb.toString();
    }

    public static String firstStacks() {
        StringBuilder sb = new StringBuilder();
        new TreeMap<>(FIRST_STACK).forEach((k, v) -> sb.append("== ").append(k).append(": ").append(v).append('\n'));
        return sb.toString();
    }
}
