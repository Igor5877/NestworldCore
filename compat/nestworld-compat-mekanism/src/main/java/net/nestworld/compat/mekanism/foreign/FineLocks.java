package net.nestworld.compat.mekanism.foreign;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import net.nestworld.compat.mekanism.glue.MekCompat;

/**
 * MEK-FOREIGN-THREAD-001 v2 ("fine" mode). Lock hierarchy (docs/compat/MEK-FOREIGN-THREAD-001.md §9):
 * <pre>
 *   S  structure lock (read/write)  -- READ: every transmitter / network entry; WRITE: registry housekeeping (MAIN, once per tick)
 *   L1 per network                  -- after S.read; at most ONE L1 acquired blocking; a second one only by tryLock,
 *                                      else the (idempotent) entry is deferred to the release of the outermost L1, same thread
 *   L2 leaf per container owner     -- innermost; never held while acquiring S, L1 or another leaf; no callback runs
 *                                      under a leaf (container onContentsChanged is deferred to the leaf release, same thread)
 *   R, P leaves                     -- registry sets, PathfinderCache statics (collections only, no callbacks)
 * </pre>
 * Network merges of incompatible-network transmitters (two L1) are deferred to the WRITE section.
 */
public final class FineLocks {
    private FineLocks() {
    }

    /** a ReentrantLock that exposes its owner for the watchdog */
    public static final class Leaf extends ReentrantLock {
        final String kind;
        public Leaf(String kind) { this.kind = kind; }
        Thread holder() { return getOwner(); }
    }

    /** field initialisers in mixins must be straight-line code: a leaf only in fine mode */
    public static Leaf newLeaf(String kind) {
        return ForeignGuard.FINE ? new Leaf(kind) : null;
    }

    static final class Rw extends ReentrantReadWriteLock {
        Thread writer() { return getOwner(); }
    }

    public static final Rw S = new Rw();
    public static final Leaf R = new Leaf("registry"), P = new Leaf("pathfinder");

    // ---- statistics: [0]=S.read [1]=S.write [2]=L1 [3]=L2 [4]=R/P
    static final String[] K = {"S.read", "S.write", "L1", "L2", "R/P"};
    static final LongAdder[] ACQ = adders(), CONT = adders(), WAITNS = adders(), WAITNS_MAIN = adders();
    static final AtomicLong[] MAXWAIT = {new AtomicLong(), new AtomicLong(), new AtomicLong(), new AtomicLong(), new AtomicLong()};
    static final LongAdder l1TryNested = new LongAdder(), l1Deferred = new LongAdder(), mergesDeferred = new LongAdder(),
            notifDeferred = new LongAdder(), upgradeAttempts = new LongAdder(), longWaits = new LongAdder();
    public static final LongAdder writeSkipped = new LongAdder(), mergesRun = new LongAdder();
    static final ConcurrentHashMap<String, String> LONG_WAIT_STACKS = new ConcurrentHashMap<>();

    private static LongAdder[] adders() {
        LongAdder[] a = new LongAdder[5];
        for (int i = 0; i < 5; i++) a[i] = new LongAdder();
        return a;
    }

    private static void waited(int k, long t0) {
        long d = System.nanoTime() - t0;
        CONT[k].increment();
        WAITNS[k].add(d);
        if (ForeignGuard.isMain(Thread.currentThread())) WAITNS_MAIN[k].add(d);
        MAXWAIT[k].accumulateAndGet(d, Math::max);
    }

    private static void longWait(int k, Thread holder, long t0) {
        longWaits.increment();
        Thread cur = Thread.currentThread();
        String msg = cur.getName() + " waits " + (System.nanoTime() - t0) / 1_000_000 + " ms for " + K[k] + " held by "
                + (holder == null ? "?" : holder.getName() + ForeignGuard.stack(holder.getStackTrace()));
        LONG_WAIT_STACKS.putIfAbsent(K[k] + "|" + cur.getName(), msg);
        ForeignGuard.appendWaitFile(msg);
    }

    private static void longWaitWrite(long t0) {
        longWaits.increment();
        String msg = Thread.currentThread().getName() + " waits " + (System.nanoTime() - t0) / 1_000_000 + " ms for S.write; readers:" + readers();
        LONG_WAIT_STACKS.putIfAbsent("S.write|" + Thread.currentThread().getName(), msg);
        ForeignGuard.appendWaitFile(msg);
    }

    private static void lock(Leaf l, int k) {
        ACQ[k].increment();
        if (l.tryLock()) return;
        long t0 = System.nanoTime();
        try {
            while (!l.tryLock(ForeignGuard.WATCH_MS, TimeUnit.MILLISECONDS)) longWait(k, l.holder(), t0);
        } catch (InterruptedException ie) {
            l.lock();
            Thread.currentThread().interrupt();
        }
        waited(k, t0);
    }

    // ================================================================= S (structure)
    public static void readLock() {
        ACQ[0].increment();
        ReentrantReadWriteLock.ReadLock r = S.readLock();
        TState ts = TState.get();
        if (r.tryLock()) { ts.readDepth++; return; }
        long t0 = System.nanoTime();
        try {
            while (!r.tryLock(ForeignGuard.WATCH_MS, TimeUnit.MILLISECONDS)) longWait(0, S.writer(), t0);
        } catch (InterruptedException ie) {
            r.lock();
            Thread.currentThread().interrupt();
        }
        ts.readDepth++;
        waited(0, t0);
    }

    public static void readUnlock() {
        TState.get().readDepth--;
        S.readLock().unlock();
    }

    /** diagnostics: the threads currently inside S.read, with their stacks */
    static String readers() {
        StringBuilder sb = new StringBuilder();
        synchronized (TState.ALL) {
            for (java.util.Map.Entry<Thread, TState> e : TState.ALL.entrySet())
                if (e.getValue().readDepth > 0) sb.append("\n  reader ").append(e.getKey().getName()).append(ForeignGuard.stack(e.getKey().getStackTrace()));
        }
        return sb.length() == 0 ? " (no reader visible)" : sb.toString();
    }

    public static void writeLock() {
        ACQ[1].increment();
        if (S.getReadHoldCount() > 0) {
            upgradeAttempts.increment(); // never expected: the only writer is the registry tick at top level
            MekCompat.LOG.error("[NW-MEK] MEK-FOREIGN fine: write requested while holding read on {}{}", Thread.currentThread().getName(),
                    ForeignGuard.stack(new Throwable().getStackTrace()));
        }
        ReentrantReadWriteLock.WriteLock w = S.writeLock();
        if (w.tryLock()) return;
        long t0 = System.nanoTime();
        try {
            while (!w.tryLock(ForeignGuard.WATCH_MS, TimeUnit.MILLISECONDS)) longWaitWrite(t0);
        } catch (InterruptedException ie) {
            w.lock();
            Thread.currentThread().interrupt();
        }
        waited(1, t0);
    }

    public static void writeUnlock() { S.writeLock().unlock(); }

    public static boolean writeHeld() { return S.isWriteLockedByCurrentThread(); }

    // ================================================================= L1 (per network)

    public static boolean l1HeldAny() { return !TState.get().l1Held.isEmpty() || writeHeld(); }

    public static boolean l1Held(Leaf l) { return l == null ? l1HeldAny() : l.isHeldByCurrentThread() || writeHeld(); }

    /**
     * Acquire the L1 of a network. Returns: 1 = acquired (caller must {@link #releaseL1}), 0 = nothing to acquire
     * (null / already held by this thread reentrantly is still 1), -1 = another L1 is held and this one is busy:
     * the caller must hand its (idempotent) work to {@link #deferAfterL1} instead of running it now.
     */
    public static int acquireL1(Leaf l) {
        if (l == null) return 0;
        ArrayDeque<Leaf> held = TState.get().l1Held;
        if (l.isHeldByCurrentThread() || held.isEmpty() || writeHeld()) {
            lock(l, 2);
            held.push(l);
            return 1;
        }
        ACQ[2].increment();
        l1TryNested.increment();
        if (l.tryLock()) { held.push(l); return 1; }
        return -1;
    }

    /** non-deferrable nested entry (counted as a violation of the "one blocking L1" rule; expected 0) */
    static void acquireL1Blocking(Leaf l) {
        lock(l, 2);
        TState.get().l1Held.push(l);
    }

    public static void releaseL1(Leaf l) {
        TState ts = TState.get();
        ArrayDeque<Leaf> held = ts.l1Held;
        held.remove(l);
        l.unlock();
        if (held.isEmpty()) {
            ArrayDeque<Runnable> q = ts.afterL1;
            if (!q.isEmpty()) {
                ts.afterL1 = new ArrayDeque<>();
                for (Runnable r : q) r.run();
            }
        }
    }

    public static void deferAfterL1(Runnable r) {
        l1Deferred.increment();
        TState.get().afterL1.add(r);
    }

    // ================================================================= L2 (leaf per container owner)

    public static Leaf leafOf(ForeignContainer c, Object listener) {
        if (listener instanceof ForeignLeafHolder h) return h.nestworld$leaf();
        return c.nestworld$leaf();
    }

    public static boolean leafHeld(ForeignContainer c, Object listener) {
        return leafOf(c, listener).isHeldByCurrentThread();
    }

    public static void lockLeaf(Leaf l) {
        lock(l, 3);
        TState.get().leafDepth++;
    }

    public static void unlockLeaf(Leaf l) {
        TState ts = TState.get();
        ts.leafDepth--;
        l.unlock();
        if (ts.leafDepth == 0) {
            ArrayList<Runnable> q = ts.afterLeaf;
            if (!q.isEmpty()) {
                // run in original order; a notification that itself mutates a container opens a new leaf section whose own
                // notifications are flushed at ITS release (fresh list), i.e. nested exactly where stock runs them
                ts.afterLeaf = new ArrayList<>();
                for (Runnable r : q) r.run();
            }
        }
    }

    /** container onContentsChanged: true = deferred to the leaf release (caller must not run it now) */
    public static boolean deferNotification(Runnable r) {
        TState ts = TState.get();
        if (ts.leafDepth == 0) return false;
        notifDeferred.increment();
        ts.afterLeaf.add(r);
        return true;
    }

    public static void lockR() { lock(R, 4); }
    public static void unlockR() { R.unlock(); }
    public static void lockP() { lock(P, 4); }
    public static void unlockP() { P.unlock(); }

    // ================================================================= deferred incompatible-network merges
    private static final List<Runnable> MERGES = new ArrayList<>();

    /** caller holds R */
    public static boolean mergesPending() { return !MERGES.isEmpty(); }

    public static void deferMerge(Runnable r) {
        mergesDeferred.increment();
        lockR();
        try { MERGES.add(r); } finally { unlockR(); }
    }

    /** MAIN, inside the WRITE section of the registry tick */
    public static void runDeferredMerges() {
        List<Runnable> todo;
        lockR();
        try {
            if (MERGES.isEmpty()) return;
            todo = new ArrayList<>(MERGES);
            MERGES.clear();
        } finally { unlockR(); }
        for (Runnable r : todo) { mergesRun.increment(); r.run(); }
    }

    public static String report() {
        StringBuilder sb = new StringBuilder("fine locks (acquisitions / contended / wait ms (main) / max wait us):");
        for (int i = 0; i < 5; i++)
            sb.append("\n  ").append(K[i]).append(": ").append(ACQ[i].sum()).append(" / ").append(CONT[i].sum()).append(" / ")
                    .append(WAITNS[i].sum() / 1_000_000).append(" (").append(WAITNS_MAIN[i].sum() / 1_000_000).append(") / ")
                    .append(MAXWAIT[i].get() / 1000);
        sb.append("\n  l1TryNested=").append(l1TryNested.sum()).append(" l1Deferred(same thread, same tick)=").append(l1Deferred.sum())
                .append(" mergesDeferred(to registry write)=").append(mergesDeferred.sum()).append(" mergesRun=").append(mergesRun.sum())
                .append(" writeSkipped(no housekeeping)=").append(writeSkipped.sum()).append(" notificationsDeferred(leaf release)=")
                .append(notifDeferred.sum()).append(" upgradeAttempts(must be 0)=").append(upgradeAttempts.sum())
                .append(" longWaits(>").append(ForeignGuard.WATCH_MS).append("ms)=").append(longWaits.sum());
        return sb.toString();
    }

    public static String longWaitStacks() {
        StringBuilder sb = new StringBuilder();
        LONG_WAIT_STACKS.forEach((k, v) -> sb.append("== ").append(v).append('\n'));
        return sb.toString();
    }
}
