package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGridNode;
import appeng.me.Grid;
import appeng.parts.storagebus.StorageBusPart;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * AE2-GRID-DOMAIN-MVP-001 storage-bus option (1) — owner-approved EXPLICIT EXCEPTION (2026-11-12): the AE2 worker may
 * SIMULATE/MODULATE a Sophisticated Storage handler mounted by a storage bus of the hot grid directly, because EVERY
 * other accessor of that same handler enters through the same serialisation contract P(G) — P(G) is the ownership lock
 * of this shared inventory interaction:
 * <ul>
 * <li>worker in its phase: already holds P(G) (reentrant, no cost);</li>
 * <li>MAIN acting for the parked worker of G (MainService delegation): passes (the worker holds P(G) and is parked);</li>
 * <li>MAIN otherwise: {@link MainService#lockOnMain} (services parked-worker calls while waiting — no MAIN⇄worker cycle);</li>
 * <li>REGION / any other thread: P(G) {@code lock()} — holds no AE2 lock at that point (lock order P → T0 → domains);</li>
 * <li>inside a kernel section (T0 held): tryLock only, a miss is counted (gate: 0) — never T0 → P(G) waiting.</li>
 * </ul>
 * Scope: only targets of storage buses of grids with ≥ {@link #MIN_NODES} nodes (the hot grid #1). Waits measured by
 * thread kind (p50/p95/p99/max).
 */
public final class ChestGuard {
    private ChestGuard() {}

    static final int MIN_NODES = Integer.getInteger("nestworld.compatAe2.chestGuardMinNodes", 1000);
    /** guarded object (Sophisticated wrapper / fluid tank / interface inventory) → node source (StorageBusPart or
     *  InterfaceLogic): resolved at access time, so a grid change re-keys automatically. */
    private static final Map<Object, Object> GUARDED = new ConcurrentHashMap<>();

    private static IGridNode nodeOf(Object source) {
        if (source instanceof StorageBusPart sb) return sb.getGridNode();
        if (source instanceof appeng.helpers.InterfaceLogic l) return l.getActionableNode();
        return null;
    }
    static final LongAdder delegated = new LongAdder(), kernelMiss = new LongAdder(), locked = new LongAdder(), registered = new LongAdder();
    static final Map<String, Waits> WAITS = new ConcurrentHashMap<>();

    static final class Waits {
        private final long[] ring = new long[20_000];
        private long count, total, max;
        synchronized void add(long n) { ring[(int) (count++ % ring.length)] = n; total += n; if (n > max) max = n; }
        synchronized String describe() {
            int n = (int) Math.min(count, ring.length);
            if (n == 0) return "n=0";
            long[] s = java.util.Arrays.copyOf(ring, n);
            java.util.Arrays.sort(s);
            return String.format("n=%d total=%.1fms p50=%.3f p95=%.3f p99=%.3f max=%.3f ms", count, total / 1e6, s[n / 2] / 1e6,
                    s[Math.min(n - 1, (int) (n * 0.95))] / 1e6, s[Math.min(n - 1, (int) (n * 0.99))] / 1e6, max / 1e6);
        }
    }

    /** MAIN (ownership computation): guard this handler for this storage bus. */
    static void register(Object wrapper, Object nodeSource) {
        if (GUARDED.put(wrapper, nodeSource) != nodeSource) registered.increment();
        anyGuarded = true;
        // GUARD-NEG-CACHE: a "not guarded" answer cached on the object before this registration must be re-resolved
        if (wrapper instanceof LocalLockHolder h && h.nw$localLock() == NOT_GUARDED) h.nw$localLock(null);
    }

    /** GUARDED is never emptied: a volatile flag instead of ConcurrentHashMap.isEmpty() (sumCount) on every guarded call. */
    private static volatile boolean anyGuarded;
    /** GUARD-NEG-CACHE (flag guardNegCache, default OFF, needs guardLockField): sentinel cached on an inventory object that is
     *  not registered — its guarded calls return at once; {@link #register} clears it. */
    public static final boolean NEG_CACHE = Boolean.getBoolean("nestworld.compatAe2.guardNegCache");
    static final ReentrantLock NOT_GUARDED = new ReentrantLock();

    static boolean isGuarded(Object wrapper) { return wrapper != null && GUARDED.containsKey(wrapper); }

    /** Any thread, before a handler access: returns the lock to release afterwards, or null (nothing taken). */
    // ---------------------------------------------------------------- AE2-UNPIN-001 local locks (flag guardLocalLocks)

    /** Storage-bus targets (Sophisticated handlers, guarded tanks) get their OWN lock instead of the grid's P(G): a foreign
     *  accessor (MAIN pipe, region hopper) waits at most one storage-bus facade operation, not a whole grid phase. A change
     *  of such an inventory never calls into the grid, so P(G) is not needed for it. Facade operations (insert / extract /
     *  getAvailableStacks) hold the lock for their whole duration ({@link #beginScope}), keeping AE2's view atomic. */
    public static final boolean LOCAL = Boolean.getBoolean("nestworld.compatAe2.guardLocalLocks");
    public static final boolean LOCAL_IFACE = Boolean.getBoolean("nestworld.compatAe2.interfaceLocalLocks");

    /** Interface device tick (worker under P(G), or MAIN in model B): hold the interface's own lock for the whole tick. */
    public static void beginInterfaceTick(Object logic) {
        beginScope();
        enterLocal(logic);          // inside the scope: held until endScope
    }
    /** LEAF-LOCKS: counted per thread, flushes buffered block-update notifications at the outermost release. */
    static final class LocalLock extends LeafLocks.Lock {
        LocalLock() {}
    }
    static final LongAdder localDelegated = new LongAdder(), localServiced = new LongAdder();
    /** Guarded objects are long-lived and few (~hundreds): a lock-free map (identity semantics: these classes do not
     *  override equals/hashCode). */
    private static final java.util.concurrent.ConcurrentHashMap<Object, LocalLock> LOCAL_LOCKS = new java.util.concurrent.ConcurrentHashMap<>();
    /** One per-thread context: scope depth + locks held by the open facade scope. */
    private static final class Ctx { int depth; java.util.ArrayList<LocalLock> held; }
    private static final ThreadLocal<Ctx> CTX = ThreadLocal.withInitial(Ctx::new);
    static final LongAdder localLocked = new LongAdder(), localScoped = new LongAdder();

    /** Facade operation start (any thread): local locks taken inside are held until {@link #endScope}. */
    public static void beginScope() {
        Ctx c = CTX.get();
        if (c.depth++ == 0 && c.held == null) c.held = new java.util.ArrayList<>(2);
    }

    public static void endScope() {
        Ctx c = CTX.get();
        if (--c.depth != 0) return;
        var held = c.held;
        for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();
        held.clear();
    }

    /** AE2-UNPIN-001 GUARD-LOCK-FIELD (flag guardLockField, default OFF): a locally guarded inventory object caches its
     *  local lock in a field, so a guarded call costs no map probe (same lock, same acquisition rules). */
    public interface LocalLockHolder {
        ReentrantLock nw$localLock();
        void nw$localLock(ReentrantLock l);
    }
    public static final boolean LOCK_FIELD = Boolean.getBoolean("nestworld.compatAe2.guardLockField");

    private static LocalLock localLockOf(Object key) {
        LocalLock l = LOCAL_LOCKS.get(key);
        return l != null ? l : LOCAL_LOCKS.computeIfAbsent(key, k -> new LocalLock());
    }

    private static ReentrantLock enterLocal(Object key) {
        return enterLocalLock(localLockOf(key));
    }

    private static ReentrantLock enterLocalLock(LocalLock l) {
        if (l.isHeldByCurrentThread()) return null;                 // already inside this inventory's operation
        Ctx c = CTX.get();
        if (l.tryLock()) {                                            // fast path: uncontended, no timing
            if (c.depth > 0) { c.held.add(l); localScoped.increment(); return null; }
            localLocked.increment();
            return l;
        }
        var scope = c.depth > 0 ? c.held : null;
        long t0 = System.nanoTime();
        if (Ae2Compat.onMainThread()) {
            // MAIN must never block on a local lock without servicing the worker's synchronous MAIN calls: the holder may
            // be the AE2 worker parked in MainService.call (rig 2026-11-30 deadlock: interface tick -> network insert ->
            // chemical facade MAIN call while MAIN waited for the interface lock). A serviced call that needs the lock its
            // parked requester holds passes through (the requester is parked: no concurrent access).
            try {
                boolean logged = false;
                if (LockWaits.ON) LockWaits.contend();
                while (!l.tryLock(100, java.util.concurrent.TimeUnit.MICROSECONDS)) {
                    Thread o = l.ownerThread();
                    if (LockWaits.ON && !logged && System.nanoTime() - t0 > 100_000_000L) { logged = true; LockWaits.longWait("local MAIN", o); }
                    if (MainService.inService() && o != null && GridWorker.isWorkerThread(o)) { localDelegated.increment(); return null; }
                    localServiced.increment();
                    MainService.serviceOnMain();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                l.lock();
            }
        } else {
            LockWaits.lock(l, l::ownerThread, "local " + Thread.currentThread().getName());
        }
        long dt = System.nanoTime() - t0;
        if (dt > 20_000) {
            String kind = (Ae2Compat.onMainThread() ? "MAIN" : GridWorker.isWorkerThread() ? "AE2-worker" : "other") + " local";
            BY_CLASS.computeIfAbsent(kind, k -> new long[2]);
            long[] bc = BY_CLASS.get(kind);
            synchronized (bc) { bc[0]++; bc[1] += dt; }
        }
        if (scope != null) { scope.add(l); localScoped.increment(); return null; }
        localLocked.increment();
        return l;
    }

    /** WRITE-DETECTOR (rig only): is {@code key} registered with ChestGuard at all? */
    static boolean registeredForDetector(Object key) { return key != null && GUARDED.containsKey(key); }

    /** WRITE-DETECTOR (rig only): does the current thread hold the lock that serialises {@code key} (its local lock or the
     *  P(G) of its node grid)? false for an unregistered object. No acquisition, no side effects. */
    static boolean ownHeldForDetector(Object key) {
        if (key == null) return false;
        if (LOCK_FIELD && key instanceof LocalLockHolder h) {
            ReentrantLock l = h.nw$localLock();
            if (l != null && l != NOT_GUARDED) return l.isHeldByCurrentThread();
        }
        Object k = LOCAL_KEY.get(key);
        if (k != null) { LocalLock l = LOCAL_LOCKS.get(k); return l != null && l.isHeldByCurrentThread(); }
        Object src = GUARDED.get(key);
        if (src == null) return false;
        if (LOCAL && src instanceof appeng.parts.storagebus.StorageBusPart) { LocalLock l = LOCAL_LOCKS.get(key); return l != null && l.isHeldByCurrentThread(); }
        if (LOCAL_IFACE && src instanceof appeng.helpers.InterfaceLogic) { LocalLock l = LOCAL_LOCKS.get(src); return l != null && l.isHeldByCurrentThread(); }
        IGridNode node = nodeOf(src);
        return node != null && node.getGrid() instanceof Grid g && ((NwGrid) g).nw$p().isHeldByCurrentThread();
    }

    /** Slow path only (not per guarded call): does the current thread hold any local inventory lock? */
    static boolean holdsAnyLocal() {
        for (LocalLock l : LOCAL_LOCKS.values()) if (l.isHeldByCurrentThread()) return true;
        return false;
    }

    /** wrapper → its local lock key, resolved once (registrations are never removed): one map probe per guarded call. */
    private static final java.util.concurrent.ConcurrentHashMap<Object, Object> LOCAL_KEY = new java.util.concurrent.ConcurrentHashMap<>();

    public static ReentrantLock enter(Object wrapper) {
        if (LOCK_FIELD && wrapper instanceof LocalLockHolder h) {
            ReentrantLock l = h.nw$localLock();
            if (l != null) return l == NOT_GUARDED ? null : enterLocalLock((LocalLock) l);
        }
        if (wrapper == null || !(NEG_CACHE ? anyGuarded : !GUARDED.isEmpty())) return null;
        if (LOCAL || LOCAL_IFACE) {
            Object k = LOCAL_KEY.get(wrapper);
            if (k != null) return enterLocal(cacheLock(wrapper, k));
        }
        Object src = GUARDED.get(wrapper);
        if (src == null) {
            if (NEG_CACHE && LOCK_FIELD && wrapper instanceof LocalLockHolder h && h.nw$localLock() == null) {
                h.nw$localLock(NOT_GUARDED);
                if (GUARDED.containsKey(wrapper)) h.nw$localLock(null);   // registered concurrently: undo
            }
            return null;
        }
        if (LOCAL && src instanceof appeng.parts.storagebus.StorageBusPart) { LOCAL_KEY.put(wrapper, wrapper); return enterLocal(cacheLock(wrapper, wrapper)); }
        if (LOCAL_IFACE && src instanceof appeng.helpers.InterfaceLogic logic) { LOCAL_KEY.put(wrapper, logic); return enterLocal(cacheLock(wrapper, logic)); }
        IGridNode node = nodeOf(src);
        if (node == null || !(node.getGrid() instanceof Grid g)) return null;
        return enterGrid(g, src);
    }

    static final LongAdder batches = new LongAdder();

    /** AE2-UNPIN-001 IFACE-BATCH-LOCK: the local lock of a locally guarded inventory for a whole multi-call helper (Forge
     *  insertItemStacked); null when the inventory is not guarded by a LOCAL lock (grid-P(G) guarded / unguarded: per-call
     *  guard unchanged). Release with {@link #exit}. */
    public static ReentrantLock enterBatch(Object wrapper) {
        if (wrapper == null || GUARDED.isEmpty() || !(LOCAL || LOCAL_IFACE)) return null;
        Object k = LOCAL_KEY.get(wrapper);
        if (k == null) {
            Object src = GUARDED.get(wrapper);
            if (!(LOCAL && src instanceof appeng.parts.storagebus.StorageBusPart)
                    && !(LOCAL_IFACE && src instanceof appeng.helpers.InterfaceLogic)) return null;
            ReentrantLock p = enter(wrapper);           // resolves + records LOCAL_KEY (local path only)
            batches.increment();
            return p;
        }
        batches.increment();
        return enterLocal(k);
    }

    /** GUARD-LOCK-FIELD: remember the resolved local lock on the guarded object itself (registrations are never removed). */
    private static Object cacheLock(Object wrapper, Object key) {
        if (LOCK_FIELD && wrapper instanceof LocalLockHolder h && h.nw$localLock() == null) h.nw$localLock(localLockOf(key));
        return key;
    }

    /** Same contract for grid-internal ingress handlers (Mekanism chemical P2P input) of hot grids only. */
    public static ReentrantLock enterNode(IGridNode node) {
        if (node == null || !(node.getGrid() instanceof Grid g) || g.size() < MIN_NODES) return null;
        p2p.increment();
        return enterGrid(g, node.getOwner());
    }

    static final LongAdder p2p = new LongAdder();

    private static ReentrantLock enterGrid(Grid g, Object what) {
        ReentrantLock p = ((NwGrid) g).nw$p();
        if (p.isHeldByCurrentThread()) return null;
        if (MainService.delegatedFor(g)) { delegated.increment(); return null; }
        long t0 = System.nanoTime();
        String kind;
        if (PLocks.holdsAny()) {
            // MVP-001 cross-grid rule: holding another grid's P ⇒ tryLock only; miss ⇒ neutral answer this tick
            if (!p.tryLock()) {
                PLocks.miss(g, what);
                return MISS;
            }
            PLocks.crossGridTryLockHit.increment();
            kind = "cross-grid-tryLock";
        } else if (Ae2Compat.KERNEL.inSection()) {
            if (!p.tryLock()) { kernelMiss.increment(); return null; }
            kind = "kernel-tryLock";
        } else if (Ae2Compat.onMainThread()) {
            MainService.lockOnMain(g, p);
            kind = "MAIN";
        } else {
            final Grid gg = g;
            LockWaits.lock(p, () -> GridPhaseGate.phaseOwner(gg), "P(G) enterGrid " + Thread.currentThread().getName());
            kind = GridWorker.isWorkerThread() ? "AE2-worker(outside phase)" : Thread.currentThread().getName().contains("Region") ? "REGION" : "other";
        }
        locked.increment();
        PLocks.acquired();
        long t1 = System.nanoTime();
        WAITS.computeIfAbsent(kind, k -> new Waits()).add(t1 - t0);
        if (t1 - t0 > 20_000) {   // AE2-UNPIN-001 attribution: which guarded object kind MAIN/REGION waited for (>20 us only)
            String cls = what == null ? "null" : what.getClass().getSimpleName();
            BY_CLASS.computeIfAbsent(kind + " " + cls, k -> new long[2]);
            long[] bc = BY_CLASS.get(kind + " " + cls);
            synchronized (bc) { bc[0]++; bc[1] += t1 - t0; }
        }
        if (t1 - t0 > 20_000_000L && LONG_WAITS.size() < 50) {     // attribution of long tails (owner: explain the max once)
            String at = what instanceof appeng.parts.AEBasePart part && part.getHost() != null
                    ? part.getHost().getBlockEntity().getBlockPos().toShortString() + " " + part.getClass().getSimpleName() : String.valueOf(what);
            var srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            LONG_WAITS.add(String.format("%.1fms %s thread=%s at=%s tick=%d gridNodes=%d mainService=%s", (t1 - t0) / 1e6, kind,
                    Thread.currentThread().getName(), at, srv == null ? -1 : srv.getTickCount(), g.size(), MainService.status()));
        }
        HELD.set(new Object[] { kind, t1 });
        return p;
    }

    private static final ThreadLocal<Object[]> HELD = new ThreadLocal<>();

    /** Returned by {@link #enter} on a cross-grid tryLock miss: the caller answers neutrally (no partial mutation). */
    public static final ReentrantLock MISS = new ReentrantLock();

    /** For mutators that cannot answer neutrally (set / NBT / resize): a cross-grid miss retries with a 2 ms bounded
     *  tryLock (never an unbounded wait while holding another P — no cycle); still missing ⇒ the mutation runs unguarded
     *  and is counted (`crossGridUnguardedMutation`, gate: 0). */
    public static ReentrantLock enterMutation(Object key) {
        ReentrantLock p = enter(key);
        if (p != MISS) return p;
        Object src = GUARDED.get(key);
        var node = src == null ? null : nodeOf(src);
        if (node != null && node.getGrid() instanceof Grid g) {
            ReentrantLock q = ((NwGrid) g).nw$p();
            try {
                if (q.tryLock(2, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    PLocks.acquired();
                    HELD.set(new Object[] { "cross-grid-bounded-mutation", System.nanoTime() });
                    return q;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        PLocks.crossGridBlockingMutation.increment();   // reported as crossGridUnguardedMutation
        return null;
    }

    public static void exit(ReentrantLock p) {
        if (p == null || p == MISS) return;
        if (p instanceof LocalLock) { p.unlock(); return; }
        PLocks.released();
        Object[] h = HELD.get();
        if (h != null && p.getHoldCount() == 1) {   // outermost section of this thread: hold time under P(G)
            HOLDS.computeIfAbsent((String) h[0], k -> new Waits()).add(System.nanoTime() - (long) h[1]);
            HELD.remove();
        }
        p.unlock();
    }

    static final Map<String, Waits> HOLDS = new ConcurrentHashMap<>();
    static final Map<String, long[]> BY_CLASS = new ConcurrentHashMap<>();

    static String waitsByClass() {
        StringBuilder sb = new StringBuilder("chestGuard waits >20us by guarded kind:");
        BY_CLASS.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1])).limit(10)
                .forEach(e -> sb.append("\n  ").append(e.getValue()[0]).append("x ").append(e.getValue()[1] / 1_000_000).append(" ms ").append(e.getKey()));
        return sb.toString();
    }
    static final java.util.List<String> LONG_WAITS = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    static String status() {
        StringBuilder sb = new StringBuilder("chestGuard{guarded=" + GUARDED.size() + " registered=" + registered.sum() + " locked="
                + locked.sum() + " delegated=" + delegated.sum() + " p2pEntries=" + p2p.sum() + " kernelMiss(must be 0)=" + kernelMiss.sum() + "} P(G) wait by thread:");
        WAITS.forEach((k, v) -> sb.append("\n    wait ").append(k).append(" ").append(v.describe()));
        HOLDS.forEach((k, v) -> sb.append("\n    hold ").append(k).append(" ").append(v.describe()));
        synchronized (LONG_WAITS) { for (String l : LONG_WAITS) sb.append("\n    long wait ").append(l); }
        return sb.toString();
    }
}
