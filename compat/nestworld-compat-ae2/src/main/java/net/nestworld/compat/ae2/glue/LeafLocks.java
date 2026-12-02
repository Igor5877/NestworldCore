package net.nestworld.compat.ae2.glue;

import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * AE2-UNPIN-001 LEAF-LOCKS (flag {@code leafLocks}, default ON with gridWorker, OFF = negative control): every AE2 lock
 * (P(G), ChestGuard local locks) is a LEAF with respect to foreign mods' own locks. Rule: no foreign block / block-entity
 * neighbour callback runs while the current thread holds an AE2 lock. The block-update notifications that enter foreign
 * code (Level.updateNeighbourForOutputSignal → Forge onNeighborChange, neighborChanged, updateNeighborsAt[ExceptFromFacing],
 * neighborShapeChanged) issued under an AE2 lock are buffered on that thread and delivered, in the original order, when
 * the OUTERMOST AE2 lock of the thread is released (same thread, same tick, before the locked device tick / phase / facade
 * operation returns to its caller). A delivered notification may take AE2 locks again; whatever it buffers is delivered at
 * ITS outermost release (nested level), i.e. in the same nesting order as stock. A throwing notification does not lose
 * the remaining ones: all are delivered, then the first throwable is rethrown; the buffer is never left armed.
 * Still allowed under an AE2 lock: capability calls into foreign machines (insert / extract / simulate) — in Mekanism's
 * `fine` guard these take L2 leaves only.
 */
public final class LeafLocks {
    private LeafLocks() {}

    public static final boolean ON = GridWorker.ENABLED && !"false".equalsIgnoreCase(System.getProperty("nestworld.compatAe2.leafLocks", "true"));
    static final int MAX_NESTED_FLUSH = 64;

    private static final class St { int held; int flushDepth; ArrayList<Runnable> buf; }
    private static final ThreadLocal<St> ST = ThreadLocal.withInitial(St::new);

    public static final LongAdder buffered = new LongAdder(), delivered = new LongAdder(), flushes = new LongAdder(),
            flushExceptions = new LongAdder(), flushDepthExceeded = new LongAdder(), inlineUnderLock = new LongAdder();

    /** An AE2 lock that keeps the per-thread hold count and flushes at the outermost release. */
    public static class Lock extends ReentrantLock {
        public Lock() { super(); }
        public Lock(boolean fair) { super(fair); }
        @Override public void lock() { super.lock(); acquired(this); }
        @Override public void lockInterruptibly() throws InterruptedException { super.lockInterruptibly(); acquired(this); }
        @Override public boolean tryLock() { boolean ok = super.tryLock(); if (ok) acquired(this); return ok; }
        @Override public boolean tryLock(long t, TimeUnit u) throws InterruptedException { boolean ok = super.tryLock(t, u); if (ok) acquired(this); return ok; }
        @Override public void unlock() {
            boolean last = getHoldCount() == 1;
            super.unlock();
            if (last) released();
        }
        public Thread ownerThread() { return getOwner(); }
    }

    private static void acquired(ReentrantLock l) {
        if (l.getHoldCount() == 1) ST.get().held++;
    }

    private static void released() {
        St s = ST.get();
        if (--s.held == 0) {
            if (s.buf != null && !s.buf.isEmpty()) flush(s);
            if (!MAIN_PENDING.isEmpty() && Ae2Compat.onMainThread()) drainMainPending();
        }
    }

    // ---- MAIN servicing a parked worker call: the worker holds its AE2 locks while parked, so the serviced call counts as
    // holding them. Its notifications are NOT delivered at the call's end (the worker is still parked then) but queued
    // and delivered by MAIN at its next point with no AE2 lock held and no call in service (same tick: the end of MAIN's
    // own outermost AE2 lock release, the next grid phase entry, or the server tick end).
    private static final ArrayList<Runnable> MAIN_PENDING = new ArrayList<>();   // MAIN only
    public static final LongAdder servicedQueued = new LongAdder(), servicedDelivered = new LongAdder();

    public static void beginServiced() { if (ON) ST.get().held++; }

    public static void endServiced() {
        if (!ON) return;
        St s = ST.get();
        if (--s.held == 0 && s.buf != null && !s.buf.isEmpty()) {
            MAIN_PENDING.addAll(s.buf);
            servicedQueued.add(s.buf.size());
            s.buf = null;
        }
    }

    /** MAIN: deliver serviced-call notifications when nothing is held and no call is in service. */
    public static void drainMainPending() {
        if (!ON || MAIN_PENDING.isEmpty() || !Ae2Compat.onMainThread() || MainService.inService()) return;
        St s = ST.get();
        if (s.held != 0) return;
        ArrayList<Runnable> items = new ArrayList<>(MAIN_PENDING);
        MAIN_PENDING.clear();
        servicedDelivered.add(items.size());
        if (s.buf == null) s.buf = items; else s.buf.addAll(0, items);
        flush(s);
    }

    /** Does the current thread hold any AE2 lock? (exact, from the lock subclass) */
    public static boolean held() { return ST.get().held > 0; }

    /** Notification entry: buffer when ON and an AE2 lock is held; false ⇒ caller runs it inline. */
    public static boolean defer(Runnable notification) {
        St s = ST.get();
        if (s.held == 0) return false;
        if (!ON) { inlineUnderLock.increment(); return false; }
        if (s.buf == null) s.buf = new ArrayList<>(4);
        s.buf.add(notification);
        buffered.increment();
        return true;
    }

    private static void flush(St s) {
        if (s.flushDepth >= MAX_NESTED_FLUSH) { flushDepthExceeded.increment(); return; }   // stays buffered: next release
        s.flushDepth++;
        flushes.increment();
        Throwable first = null;
        try {
            while (s.buf != null && !s.buf.isEmpty() && s.held == 0) {
                ArrayList<Runnable> items = s.buf;
                s.buf = null;                       // notifications buffered during delivery form the nested level
                for (int i = 0; i < items.size(); i++) {
                    try {
                        items.get(i).run();
                    } catch (Throwable t) {
                        flushExceptions.increment();
                        if (first == null) first = t;
                    } finally {
                        delivered.increment();
                    }
                }
            }
        } finally {
            s.flushDepth--;
        }
        if (first instanceof RuntimeException re) throw re;
        if (first instanceof Error e) throw e;
        if (first != null) throw new IllegalStateException(first);
    }

    public static String status() {
        long b = buffered.sum(), d = delivered.sum();
        return "leafLocks{on=" + ON + " buffered=" + b + " delivered=" + d + " pending(b-d)=" + (b - d) + " flushes=" + flushes.sum()
                + " flushExceptions=" + flushExceptions.sum() + " flushSkipped(depth>" + MAX_NESTED_FLUSH + ", must be 0)=" + flushDepthExceeded.sum()
                + " inlineUnderLock(" + (ON ? "must be 0" : "negative control") + ")=" + inlineUnderLock.sum()
                + " servicedQueued=" + servicedQueued.sum() + " servicedDelivered=" + servicedDelivered.sum()
                + " foreignWaitWhileWorkerParked=" + LockWaits.foreignWaitWhileParked.sum() + "}";
    }
}
