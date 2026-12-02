package net.nestworld.compat.ae2.glue;

import appeng.me.Grid;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * AE2-UNPIN-001 WRITE-DETECTOR (flag {@code writeDetector}, rig only, A and B). Generic check that every inventory / tank
 * object written by the ae2 worker is serialised against every other writer — the class of the IFACE-PART-GUARD bug.
 * Instrumented mutators (cost/mixin/WriteDetector*Mixin): AE2 GenericStackInv (all interface / provider / bus config +
 * storage invs incl. ExtendedAE / AdvancedAE / crazyae2 variants, which extend it), AE2 AppEngInternalInventory (upgrade,
 * pattern, cell invs), Forge ItemStackHandler + FluidTank (most modded machine inventories, Titanium InventoryComponent),
 * Titanium FluidTankComponent, Mekanism BasicInventorySlot / BasicFluidTank / BasicChemicalTank, Sophisticated
 * InventoryHandler (keyed by its storage wrapper, like ChestGuard), vanilla RandomizableContainerBlockEntity.
 * <p>Per write: thread kind (worker / other) and guard state:
 * own = the current thread holds the lock ChestGuard serialises this object with; serviced = MAIN runs a synchronous call
 * for the parked worker; P = a non-worker holds the P(G) of the grid the worker last wrote the object for; nolock = none.
 * A non-worker write counts only while that grid is promoted (model A) — writes in model B or after demotion are the
 * stock single-thread situation.
 * <p>(a) FLAGGED object: written by the worker and by another thread, and (some other-thread write was nolock, or the worker
 * wrote it without its own lock while another thread wrote it WITH that lock). (b) OVERLAP: two threads inside a mutator
 * of the same object at the same time. Both must be 0.
 */
public final class WriteDetector {
    private WriteDetector() {}

    public static final boolean ON = net.nestworld.compat.ae2.glue.RigTools.flag("writeDetector");

    static final class Rec {
        final String cls;
        final AtomicReference<Thread> inside = new AtomicReference<>();
        int depth;                                   // only touched by the inside owner
        volatile Grid grid;                          // grid the worker last wrote this object for
        final LongAdder wOwn = new LongAdder(), wNoOwn = new LongAdder(), oOwn = new LongAdder(), oServ = new LongAdder(),
                oP = new LongAdder(), oNo = new LongAdder(), oOutside = new LongAdder(), overlaps = new LongAdder();
        volatile boolean flaggedReported;
        volatile PhaseState lastPhase;               // phase thread state that last wrote this object
        volatile long lastPhaseWindow = -1;
        volatile long lastUnserialisedNanos = Long.MIN_VALUE;
        volatile Thread lastUnserialisedThread;
        final LongAdder conflicts = new LongAdder();  // job-window concurrency (the must-be-0 criterion)
        Rec(String cls) { this.cls = cls; }
        boolean flagged() {
            long w = wOwn.sum() + wNoOwn.sum(), o = oOwn.sum() + oServ.sum() + oP.sum() + oNo.sum();
            return w > 0 && o > 0 && (oNo.sum() > 0 || (wNoOwn.sum() > 0 && oOwn.sum() > 0));
        }
    }

    // AE2 grid-phase windows (any thread: the worker in model A / G1, MAIN in pinned B). Per thread: depth, window, grid.
    static final class PhaseState {
        final Thread thread = Thread.currentThread();
        int depth;
        volatile long window;
        volatile long startNanos;
        volatile boolean running;
        volatile Grid grid;
    }
    private static final java.util.concurrent.atomic.AtomicLong WINDOWS = new java.util.concurrent.atomic.AtomicLong();
    private static final ThreadLocal<PhaseState> PHASE = ThreadLocal.withInitial(PhaseState::new);
    public static void phaseStart(Grid g) {
        if (!ON) return;
        PhaseState s = PHASE.get();
        if (s.depth++ == 0) { s.grid = g; s.startNanos = System.nanoTime(); s.window = WINDOWS.incrementAndGet(); s.running = true; }
    }
    public static void phaseEnd() {
        if (!ON) return;
        PhaseState s = PHASE.get();
        if (--s.depth == 0) s.running = false;
    }
    static final LongAdder conflictsTotal = new LongAdder(), conflictsWorker = new LongAdder(), conflictsMainPhase = new LongAdder();

    /** weak identity keys (Guava MapMaker uses identity for weak keys) */
    private static final Map<Object, Rec> RECS = new com.google.common.collect.MapMaker().weakKeys().concurrencyLevel(16).makeMap();
    static final LongAdder writes = new LongAdder(), workerWrites = new LongAdder(), overlapsTotal = new LongAdder();
    private static final List<String> SAMPLES = new ArrayList<>();
    private static final Map<String, LongAdder> FIRST_NOLOCK_BY_CLASS = new ConcurrentHashMap<>();

    private static Rec rec(Object key) {
        Rec r = RECS.get(key);
        if (r != null) return r;
        return RECS.computeIfAbsent(key, k -> new Rec(k.getClass().getName()));
    }

    /** Mutator entry; returns the token for {@link #end} (null when off / no key). */
    /** Outermost instrumented mutator per thread only: a nested write into an inner object (Sophisticated InventoryHandler →
     *  its inner ItemStackHandler, Mekanism growStack → setStackSize) is part of the outer object's operation, which carries
     *  the correct guard key. */
    private static final ThreadLocal<int[]> NEST = ThreadLocal.withInitial(() -> new int[1]);
    private static final Object NESTED = new Object();

    public static Object begin(Object key) {
        if (!ON || key == null) return null;
        int[] nest = NEST.get();
        if (nest[0]++ > 0) return NESTED;
        try { return begin0(key); } catch (RuntimeException e) { nest[0]--; throw e; }
    }

    private static Object begin0(Object key) {
        Rec r = rec(key);
        Thread cur = Thread.currentThread();
        writes.increment();
        boolean worker = GridWorker.isWorkerThread();
        if (worker) {
            workerWrites.increment();
            if (WORKER_STACK.size() < 200 && !WORKER_STACK.containsKey(r.cls)) WORKER_STACK.putIfAbsent(r.cls, stack("worker " + cur.getName() + " registered=" + ChestGuard.registeredForDetector(key) + " ctx=" + BusTransit.INLINE_CTX.get()));
            Grid g = MainService.CURRENT.get();
            if (g != null) r.grid = g;
            if (ChestGuard.ownHeldForDetector(key)) r.wOwn.increment(); else r.wNoOwn.increment();
        } else {
            Grid g = r.grid;
            boolean serialO;
            if (ChestGuard.ownHeldForDetector(key)) { serialO = true; if (g != null && GridWorker.isOwned(g)) r.oOwn.increment(); else r.oOutside.increment(); }
            else if (MainService.inService()) { serialO = true; r.oServ.increment(); }
            else if (g != null && ((NwGrid) g).nw$p().isHeldByCurrentThread()) { serialO = true; r.oP.increment(); }
            else {
                serialO = false;
                if (g == null || !GridWorker.isOwned(g)) r.oOutside.increment();
                else { r.oNo.increment(); sample(r, "nolock " + cur.getName(), key); }
            }

        }
        if (worker && r.wNoOwn.sum() > 0 && r.oOwn.sum() > 0) sample(r, "worker-without-own-lock " + cur.getName(), key);
        // window conflicts (symmetric, any thread kinds): see class doc
        PhaseState me = PHASE.get();
        PhaseState lp = r.lastPhase;
        Grid pg = lp != null ? lp.grid : (me.running ? me.grid : null);
        boolean serial = ChestGuard.ownHeldForDetector(key) || MainService.inService()
                || (pg != null && ((NwGrid) pg).nw$p().isHeldByCurrentThread());
        if (lp != null && lp.thread != cur && lp.running && lp.window == r.lastPhaseWindow && !serial)
            conflict(r, key, "unserialised " + cur.getName() + " write while the " + lp.thread.getName() + " grid phase that wrote this object runs", newInA(cur, lp.thread));
        if (!serial) { r.lastUnserialisedNanos = System.nanoTime(); r.lastUnserialisedThread = cur; }
        if (me.running) {
            Thread ut = r.lastUnserialisedThread;
            if (ut != null && ut != cur && r.lastUnserialisedNanos >= me.startNanos)
                conflict(r, key, cur.getName() + " grid-phase write after an unserialised " + ut.getName() + " write inside this phase", newInA(cur, ut));
            r.lastPhase = me; r.lastPhaseWindow = me.window;
        }
        // overlap
        Thread in = r.inside.get();
        if (in == cur) { r.depth++; return r; }
        if (in == null && r.inside.compareAndSet(null, cur)) { r.depth = 1; return r; }
        r.overlaps.increment(); overlapsTotal.increment();
        Thread other = r.inside.get();
        OVERLAP_BY_CLASS.computeIfAbsent(r.cls, k -> new LongAdder()).increment();
        OVERLAP_SAMPLE_BY_CLASS.computeIfAbsent(r.cls, k -> stack("OVERLAP " + cur.getName() + " vs " + (other == null ? "-" : other.getName())
                + (other != null ? " otherAt=" + top(other.getStackTrace()) : "")));
        synchronized (OVERLAP_SAMPLES) {
            if (OVERLAP_SAMPLES.size() < 6) OVERLAP_SAMPLES.add(stack("OVERLAP " + cur.getName() + " vs " + (other == null ? "-" : other.getName())
                    + " on " + r.cls + " registered=" + ChestGuard.registeredForDetector(key)
                    + (other != null ? " otherAt=" + top(other.getStackTrace()) : "")));
        }
        return OVERLAPPED;
    }

    private static final Object OVERLAPPED = new Object();
    private static final List<String> CONFLICT_SAMPLES = new ArrayList<>();
    private static final Map<String, LongAdder> CONFLICT_BY_CLASS = new ConcurrentHashMap<>();
    /** A worker⇄MAIN pair cannot exist when AE2 is pinned to MAIN (one thread): new in model A. Any pair with a region
     *  thread exists in pinned mode too (MAIN's AE2 phase vs the region thread) — reported, compared A vs B. */
    private static boolean newInA(Thread a, Thread b) {
        boolean aw = GridWorker.isWorkerThread(a), bw = GridWorker.isWorkerThread(b);
        boolean am = a.getName().equals("Server thread"), bm = b.getName().equals("Server thread");
        return (aw && bm) || (bw && am);
    }

    private static void conflict(Rec r, Object key, String what, boolean newInA) {
        r.conflicts.increment(); conflictsTotal.increment();
        if (newInA) conflictsWorker.increment(); else conflictsMainPhase.increment();
        CONFLICT_BY_CLASS.computeIfAbsent(r.cls, k -> new LongAdder()).increment();
        synchronized (CONFLICT_SAMPLES) {
            if (CONFLICT_SAMPLES.size() < 8) CONFLICT_SAMPLES.add(stack(what + " on " + r.cls + " registered=" + ChestGuard.registeredForDetector(key)
                    + " ctx=" + BusTransit.INLINE_CTX.get()));
        }
    }
    private static final Map<String, String> WORKER_STACK = new ConcurrentHashMap<>();
    private static final Map<String, LongAdder> OVERLAP_BY_CLASS = new ConcurrentHashMap<>();
    private static final List<String> OVERLAP_SAMPLES = new ArrayList<>();
    private static final Map<String, String> OVERLAP_SAMPLE_BY_CLASS = new ConcurrentHashMap<>();

    private static String top(StackTraceElement[] st) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0, n = 0; i < st.length && n < 24; i++, n++) {
            String c = st[i].getClassName();
            sb.append(c.substring(c.lastIndexOf('.') + 1)).append('.').append(st[i].getMethodName()).append(':').append(st[i].getLineNumber()).append(" < ");
        }
        return sb.toString();
    }

    private static String stack(String head) {
        StringBuilder sb = new StringBuilder(head).append(" at ");
        StackTraceElement[] st = new Throwable().getStackTrace();
        for (int i = 2, n = 0; i < st.length && n < 22; i++) {
            String c = st[i].getClassName();
            if (c.startsWith("net.nestworld.compat.ae2.glue.WriteDetector") || st[i].getMethodName().contains("mixinextras$bridge")) continue;
            sb.append(c.substring(c.lastIndexOf('.') + 1)).append('.').append(st[i].getMethodName()).append(':').append(st[i].getLineNumber()).append(" < ");
            n++;
        }
        return sb.toString();
    }

    public static void end(Object token) {
        if (token == null) return;
        NEST.get()[0]--;
        if (!(token instanceof Rec r)) return;
        if (r.inside.get() == Thread.currentThread() && --r.depth == 0) r.inside.set(null);
    }

    private static void sample(Rec r, String what, Object key) {
        if (!r.flagged() && !what.startsWith("OVERLAP")) return;
        if (r.flaggedReported && !what.startsWith("OVERLAP")) return;
        r.flaggedReported = true;
        FIRST_NOLOCK_BY_CLASS.computeIfAbsent(r.cls, k -> new LongAdder()).increment();
        synchronized (SAMPLES) {
            if (SAMPLES.size() >= 12) return;
            StringBuilder sb = new StringBuilder(what).append(" on ").append(r.cls).append(" registered=")
                    .append(ChestGuard.registeredForDetector(key)).append(" grid=").append(r.grid == null ? "-" : "promoted=" + GridWorker.isOwned(r.grid)).append(" at ");
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 2, n = 0; i < st.length && n < 14; i++) {
                String c = st[i].getClassName();
                if (c.startsWith("net.nestworld.compat.ae2.glue.WriteDetector")) continue;
                sb.append(c.substring(c.lastIndexOf('.') + 1)).append('.').append(st[i].getMethodName()).append(':').append(st[i].getLineNumber()).append(" < ");
                n++;
            }
            SAMPLES.add(sb.toString());
        }
    }

    public static String status() {
        long objs = 0, workerObjs = 0, flagged = 0, overlapObjs = 0, workerOverlaps = 0;
        Map<String, long[]> byCls = new java.util.TreeMap<>();   // cls -> {workerWrittenObjs, bothWrittenObjs, flagged, overlaps, registeredWorkerObjs}
        for (var e : RECS.entrySet()) {
            Rec r = e.getValue();
            objs++;
            long w = r.wOwn.sum() + r.wNoOwn.sum(), o = r.oOwn.sum() + r.oServ.sum() + r.oP.sum() + r.oNo.sum();
            if (w == 0) continue;
            workerObjs++;
            long[] c = byCls.computeIfAbsent(r.cls, k -> new long[5]);
            c[0]++;
            if (o > 0) c[1]++;
            if (r.flagged()) { c[2]++; flagged++; }
            if (r.overlaps.sum() > 0) { c[3]++; overlapObjs++; workerOverlaps += r.overlaps.sum(); }
            if (ChestGuard.registeredForDetector(e.getKey())) c[4]++;
        }
        StringBuilder sb = new StringBuilder("writeDetector{on=").append(ON).append(" writes=").append(writes.sum())
                .append(" workerWrites=").append(workerWrites.sum()).append(" objects=").append(objs).append(" workerWrittenObjects=")
                .append(workerObjs).append(" CONFLICTS(must be 0)=").append(conflictsWorker.sum()).append(" conflictsWithRegionThreads(pinned-equivalent, compare B)=").append(conflictsMainPhase.sum()).append(" conflictByClass=").append(CONFLICT_BY_CLASS)
                .append(" mixedWritersAcrossTime(info)=").append(flagged).append(" OVERLAPS(must be 0)=").append(workerOverlaps)
                .append(" overlapsOnNonWorkerObjects(info, not AE2)=").append(overlapsTotal.sum() - workerOverlaps)
                .append(" overlapObjects=").append(overlapObjs).append(" byClass[workerObjs/bothObjs/flagged/overlapObjs/registered]={");
        for (var e : byCls.entrySet()) {
            long[] c = e.getValue();
            sb.append(e.getKey().substring(e.getKey().lastIndexOf('.') + 1)).append('=').append(c[0]).append('/').append(c[1]).append('/')
                    .append(c[2]).append('/').append(c[3]).append('/').append(c[4]).append(' ');
        }
        sb.append("} conflictSamples=").append(conflictSamplesCopy());
        sb.append(" overlapByClass=");
        OVERLAP_BY_CLASS.forEach((k, v) -> sb.append(k.substring(k.lastIndexOf('.') + 1)).append('=').append(v.sum()).append(' '));
        sb.append(" overlapSamples=");
        synchronized (OVERLAP_SAMPLES) { sb.append(OVERLAP_SAMPLES); }
        sb.append(" overlapSampleByClass=").append(OVERLAP_SAMPLE_BY_CLASS);
        sb.append(" workerStacksOfFlaggedClasses=[");
        for (var e : byCls.entrySet()) if (e.getValue()[2] > 0) {
            for (var w : WORKER_STACK.entrySet()) if (w.getKey().endsWith(e.getKey().substring(e.getKey().lastIndexOf('.') + 1)) && w.getKey().equals(e.getKey())) sb.append(e.getKey()).append(": ").append(w.getValue()).append(" | ");
        }
        sb.append("] samples=");
        synchronized (SAMPLES) { sb.append(SAMPLES); }
        return sb.append('}').toString();
    }

    /** "flagged/overlaps" for the validity line. */
    private static String conflictSamplesCopy() { synchronized (CONFLICT_SAMPLES) { return CONFLICT_SAMPLES.toString(); } }

    public static String validity() {
        long flagged = 0, ov = 0;
        for (Rec r : RECS.values()) {
            if (r.flagged()) flagged++;
            if (r.wOwn.sum() + r.wNoOwn.sum() > 0) ov += r.overlaps.sum();
        }
        return conflictsWorker.sum() + "/" + ov;
    }
}
