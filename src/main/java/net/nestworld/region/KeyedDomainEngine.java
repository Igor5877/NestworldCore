package net.nestworld.region;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/**
 * CORE-KEYED-DOMAINS-001 K1 — the scheduling and ownership engine behind keyed execution domains
 * (docs/contracts/ExecutionDomainPrimitive.md v2 "Keyed domains", rationale docs/contracts/ExecutionDomainKeyed.md).
 * Plain Java (no Minecraft types: a level is an opaque {@code Object}), so every invariant is tested without a server
 * ({@link KeyedDomainTests}); {@link ExecutionDomains} adapts it to the vanilla hook points.
 *
 * <pre>
 * KeyedDomainEngine
 *
 * Responsibility:
 *   Run jobs of many keys on ONE bounded pool, one group at a time per group, and keep the keyed ownership snapshot.
 * Does:
 *   - per-group FIFO queues; a ready queue ordered by the sequence number of each group's head job (pool size 1 ==
 *     global submission order == today's serial handle);
 *   - union-find of coupled keys -> groups, recomputed only at the barrier (all keyed work idle);
 *   - claims/releases/couplings applied only at the barrier, published as one immutable epoch for all keys;
 *   - failure => key demotion (claims and couplings dropped at the next barrier, submit refused from then on).
 * Does NOT:
 *   - decide what a job may touch (Core's hooks enforce I3 with {@link #currentGroup()} / {@link #ownerOf});
 *   - run anything on MAIN (the host's await services MAIN calls);
 *   - retry a failed job or drop an accepted one.
 * Threading:
 *   submit/claim/release/couple/uncouple/barrier -> MAIN (the host's isMain); job bodies -> pool threads
 *   "NestWorld-Keyed-n", started lazily on the first submit; owns/ownerOf/currentKey/stats -> any thread.
 *   Scheduler state is guarded by one ReentrantLock never held while a job body or a host callback runs.
 * Invariant:
 *   I1 a group is in at most one of {ready queue, running} and only one worker takes it at a time; group membership
 *   changes only at the barrier while every queue is empty and nothing runs.
 * Failure:
 *   job throws -> counted per key, key demoted, worker continues; host callback throws -> same (job failure);
 *   pool thread dies (Error) -> thread replaced on the next submit (counted).
 * Lifecycle:
 *   one engine per server (ExecutionDomains.install); {@link #shutdown()} at uninstall stops the pool after MAIN
 *   awaited everything.
 * Evidence/tests:
 *   KeyedDomainTests (stress I1 with many keys and a small pool, I2, I4, coupling at barriers, demotion,
 *   pool-1 == serial order); the server self-test (two keys, one level, real BEs).
 * </pre>
 */
public final class KeyedDomainEngine {

    /** What the engine needs from its environment (Core adapter, or a test harness). */
    public interface Host {
        /** True on the thread that owns submit/claim/barriers (MAIN). */
        boolean isMain();

        /** MAIN: block until {@code done} (Core: services synchronous MAIN calls while waiting). */
        void await(BooleanSupplier done);

        /** After every job: wake MAIN waiters. */
        void signal();

        /** Pool thread, before a job body: install thread context (lease for {@code levels}). */
        void enter(Key key, Set<Object> levels);

        /** Pool thread, after a job body (always). */
        void exit(Key key);

        /** I2 across engines: is {@code pos} in {@code level} owned outside this engine (e.g. a serial domain)? */
        boolean externallyOwned(Object level, long pos);

        void log(String message, Throwable failure);

        /** Claims present after the next publish? Called with true BEFORE a non-empty snapshot is published and with false
         *  AFTER an empty one is, so a reader that sees "false" can never miss a published claim. */
        default void claimsPresent(boolean any) {}

        /** First submit, before the pool starts and before any job can run. */
        default void started() {}
    }

    // ------------------------------------------------------------------ public state types

    /** Per-key state. Identity held weakly; the key object itself is kept by the caller and by claims/edges. */
    public static final class Key {
        final String handle;
        final int id;
        final WeakReference<Object> identity;
        final AtomicInteger pending = new AtomicInteger();
        volatile boolean demoted;
        volatile Runnable onStart;
        volatile Group group;
        final LongAdder jobs = new LongAdder(), failures = new LongAdder(), refused = new LongAdder(), nanos = new LongAdder();
        Object adapter;      // Core's DomainKey wrapper (set once)

        Key(String handle, int id, Object identity) {
            this.handle = handle;
            this.id = id;
            this.identity = new WeakReference<>(identity);
        }

        public String handle() { return handle; }
        public Object identity() { return identity.get(); }
        public boolean demoted() { return demoted; }
        public int pending() { return pending.get(); }
        public Group group() { return group; }
        public Object adapter() { return adapter; }
        public void adapter(Object a) { adapter = a; }

        @Override public String toString() { return handle + "#" + id; }
    }

    /** Unit of serialisation: one connected component of coupled keys. */
    public static final class Group {
        final int id;
        final ArrayDeque<Job> queue = new ArrayDeque<>();
        boolean running, ready;            // guarded by the engine lock
        long headSeq;                      // seq of queue head while ready
        final List<Key> members = new ArrayList<>();

        Group(int id) { this.id = id; }

        public int id() { return id; }
        public List<Key> members() { return List.copyOf(members); }
    }

    record Job(Key key, Set<Object> levels, Runnable body, long seq) {}

    /** One published claim. */
    public record Claim(Key key, String typeId, int refs) {}

    /** Immutable published ownership: level -> (pos -> claim). Replaced only at the barrier. */
    public record Snapshot(long epoch, Map<Object, Map<Long, Claim>> byLevel) {
        public Claim get(Object level, long pos) {
            Map<Long, Claim> m = byLevel.get(level);
            return m == null ? null : m.get(pos);
        }
    }

    private sealed interface Request permits ClaimReq, ReleaseReq, CoupleReq {}
    private record ClaimReq(Key key, Object level, long[] pos, String[] types) implements Request {}
    private record ReleaseReq(Key key, Object level, long[] pos) implements Request {}
    private record CoupleReq(Key key, Object level, long pos, boolean couple) implements Request {}

    // ------------------------------------------------------------------ state

    private final Host host;
    private final int poolSize;
    private final String threadPrefix;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition work = lock.newCondition();
    /** TEST ONLY fault injection proving the tests detect a broken engine (negative controls in KeyedDomainTests):
     *  1 = a running group stays schedulable (breaks I1/I4), 2 = ready groups ordered by group id instead of head job
     *  sequence (breaks pool-size-1 == serial order). Never set outside KeyedDomainTests. */
    static volatile int TEST_FAULT;
    private final PriorityQueue<Group> readyQueue = new PriorityQueue<>((a, b) -> TEST_FAULT == 2
            ? Integer.compare(a.id, b.id) : Long.compare(a.headSeq, b.headSeq));
    private final List<Thread> workers = new ArrayList<>();
    private volatile boolean stopped;
    private final AtomicLong seq = new AtomicLong();
    private final AtomicInteger keyIds = new AtomicInteger(), groupIds = new AtomicInteger();

    private final ThreadLocal<Job> current = new ThreadLocal<>();
    /** False until the first submit started the pool: hot-path hooks skip their ThreadLocal lookup while false. */
    private volatile boolean started;

    public boolean started() { return started; }

    final AtomicInteger pendingTotal = new AtomicInteger();
    final Map<Object, AtomicInteger> pendingByLevel = new ConcurrentHashMap<>();

    /** Every live key (for barriers, stats, edge resolution). Identity lookup per handle is in {@link #key}. */
    private final Map<String, Map<Integer, List<Key>>> keysByHandle = new ConcurrentHashMap<>();
    private final Set<Key> allKeys = ConcurrentHashMap.newKeySet();

    private final ConcurrentLinkedQueue<Request> requests = new ConcurrentLinkedQueue<>();
    private volatile Snapshot snap = new Snapshot(0, Map.of());
    /** Coupling edges, key -> neighbours (MAIN, barrier only). */
    private final Map<Key, Set<Key>> edges = new IdentityHashMap<>();

    final LongAdder jobsRun = new LongAdder(), jobFailures = new LongAdder(), submitted = new LongAdder(),
            refusedSubmits = new LongAdder(), refusedClaims = new LongAdder(), demotions = new LongAdder(),
            merges = new LongAdder(), splits = new LongAdder(), coupleUnresolved = new LongAdder(),
            barriers = new LongAdder(), workerDeaths = new LongAdder(), maxConcurrentGroups = new LongAdder();
    private final AtomicInteger runningGroups = new AtomicInteger();
    private final AtomicInteger peakRunning = new AtomicInteger();

    public KeyedDomainEngine(Host host, int poolSize, String threadPrefix) {
        this.host = host;
        this.poolSize = Math.max(1, poolSize);
        this.threadPrefix = threadPrefix;
    }

    public int poolSize() { return poolSize; }

    // ------------------------------------------------------------------ keys

    /** Any thread: the key of {@code identity} in {@code handle} (== comparison, weakly held). */
    public Key key(String handle, Object identity) {
        if (identity == null) throw new IllegalArgumentException("identity");
        Map<Integer, List<Key>> byHash = keysByHandle.computeIfAbsent(handle, h -> new ConcurrentHashMap<>());
        int h = System.identityHashCode(identity);
        synchronized (byHash) {
            List<Key> l = byHash.computeIfAbsent(h, x -> new ArrayList<>(1));
            for (Key k : l) if (k.identity.get() == identity) return k;
            Key k = new Key(handle, keyIds.incrementAndGet(), identity);
            Group g = new Group(groupIds.incrementAndGet());
            g.members.add(k);
            k.group = g;
            l.add(k);
            allKeys.add(k);
            return k;
        }
    }

    // ------------------------------------------------------------------ submit / run

    /** MAIN. False = not queued (caller runs inline). */
    public boolean submit(Key key, Set<?> levels, Runnable body) {
        if (stopped || key == null || key.demoted || levels == null || levels.isEmpty() || body == null || !host.isMain()) {
            refusedSubmits.increment();
            if (key != null) key.refused.increment();
            return false;
        }
        Set<Object> lv = Set.copyOf(levels);
        for (Object l : lv) pendingByLevel.computeIfAbsent(l, x -> new AtomicInteger()).incrementAndGet();
        pendingTotal.incrementAndGet();
        key.pending.incrementAndGet();
        submitted.increment();
        Job j = new Job(key, lv, body, seq.incrementAndGet());
        lock.lock();
        try {
            ensureWorkers();
            Group g = key.group;
            g.queue.add(j);
            if (!g.running && !g.ready) {
                g.ready = true;
                g.headSeq = g.queue.peek().seq;
                readyQueue.add(g);
                work.signal();
            }
        } finally {
            lock.unlock();
        }
        return true;
    }

    private void ensureWorkers() {   // lock held
        if (!started) host.started();
        started = true;
        workers.removeIf(t -> !t.isAlive());
        while (workers.size() < poolSize) {
            Thread t = new Thread(this::workerLoop, threadPrefix + workers.size());
            t.setDaemon(true);
            workers.add(t);
            t.start();
        }
    }

    private void workerLoop() {
        try {
            while (!stopped) {
                Group g;
                Job j;
                lock.lock();
                try {
                    while (!stopped && readyQueue.isEmpty()) work.awaitNanos(250_000_000L);
                    if (stopped) return;
                    g = readyQueue.poll();
                    g.ready = false;
                    g.running = true;
                    j = g.queue.poll();
                    if (TEST_FAULT == 1 && !g.queue.isEmpty()) {          // injected fault: group stays schedulable
                        g.running = false;
                        g.ready = true;
                        g.headSeq = g.queue.peek().seq;
                        readyQueue.add(g);
                        work.signal();
                    }
                } finally {
                    lock.unlock();
                }
                int r = runningGroups.incrementAndGet();
                peakRunning.accumulateAndGet(r, Math::max);
                try {
                    runJob(j);
                } finally {
                    runningGroups.decrementAndGet();
                    lock.lock();
                    try {
                        g.running = false;
                        if (!g.queue.isEmpty() && !g.ready) {
                            g.ready = true;
                            g.headSeq = g.queue.peek().seq;
                            readyQueue.add(g);
                            work.signal();
                        }
                    } finally {
                        lock.unlock();
                    }
                    finish(j);
                }
            }
        } catch (InterruptedException e) {
            // shutdown
        } catch (Throwable t) {
            workerDeaths.increment();
            host.log("KeyedDomainEngine: worker " + Thread.currentThread().getName() + " died", t);
        }
    }

    private void runJob(Job j) {
        Key k = j.key;
        long t0 = System.nanoTime();
        current.set(j);
        try {
            host.enter(k, j.levels);
            Runnable hook = k.onStart;
            if (hook != null) hook.run();
            j.body.run();
            k.jobs.increment();
            jobsRun.increment();
        } catch (Throwable t) {
            k.failures.increment();
            jobFailures.increment();
            if (!k.demoted) {
                k.demoted = true;
                demotions.increment();
            }
            host.log("Keyed domain job failed — key " + k + " DEMOTED (claims dropped at the next barrier)", t);
        } finally {
            try {
                host.exit(k);
            } catch (Throwable t) {
                host.log("KeyedDomainEngine: host.exit failed", t);
            }
            current.remove();
            k.nanos.add(System.nanoTime() - t0);
        }
    }

    private void finish(Job j) {
        for (Object l : j.levels) pendingByLevel.get(l).decrementAndGet();
        j.key.pending.decrementAndGet();
        pendingTotal.decrementAndGet();
        host.signal();
    }

    // ------------------------------------------------------------------ queries

    /** Key of the job running on this thread, else null. */
    public Key currentKey() {
        if (!started) return null;
        Job j = current.get();
        return j == null ? null : j.key;
    }

    /** Group of the job running on this thread, else null. Stable for the job's duration (membership changes only at
     *  the barrier, when nothing runs). */
    public Group currentGroup() {
        if (!started) return null;
        Job j = current.get();
        return j == null ? null : j.key.group;
    }

    public Snapshot snapshot() { return snap; }

    /** Published owner of {@code pos}, or null. */
    public Key ownerOf(Object level, long pos) {
        Claim c = snap.get(level, pos);
        return c == null ? null : c.key;
    }

    public boolean idle() { return pendingTotal.get() == 0; }
    public boolean levelIdle(Object level) {
        AtomicInteger p = pendingByLevel.get(level);
        return p == null || p.get() == 0;
    }
    public boolean anyClaims() { return !snap.byLevel.isEmpty(); }

    /** Are all members of {@code g} idle (no job queued or running)? */
    public boolean groupIdle(Group g) {
        lock.lock();
        try {
            return !g.running && g.queue.isEmpty();
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ awaits (MAIN)

    public void awaitAll() {
        if (pendingTotal.get() != 0) host.await(() -> pendingTotal.get() == 0);
        if (pendingTotal.get() == 0 && host.isMain()) barrier();
    }

    public void awaitLevel(Object level) {
        AtomicInteger p = pendingByLevel.get(level);
        if (p != null && p.get() != 0) host.await(() -> p.get() == 0);
    }

    public void awaitKey(Key k) {
        if (k.pending.get() != 0) host.await(() -> k.pending.get() == 0);
    }

    // ------------------------------------------------------------------ ownership requests (MAIN)

    public void claim(Key k, Object level, long[] pos, String[] types) {
        if (pos.length != types.length) throw new IllegalArgumentException("positions/types length");
        requests.add(new ClaimReq(k, level, pos.clone(), types.clone()));
    }

    public void release(Key k, Object level, long[] pos) {
        requests.add(new ReleaseReq(k, level, pos.clone()));
    }

    public void couple(Key k, Object level, long pos, boolean couple) {
        requests.add(new CoupleReq(k, level, pos, couple));
    }

    public boolean hasRequests() { return !requests.isEmpty() || anyDemotedWithState(); }

    private boolean anyDemotedWithState() {
        for (Key k : allKeys) if (k.demoted && (hasClaims(k) || edges.containsKey(k))) return true;
        return false;
    }

    private boolean hasClaims(Key k) {
        for (Map<Long, Claim> m : snap.byLevel.values()) for (Claim c : m.values()) if (c.key == k) return true;
        return false;
    }

    /**
     * MAIN, every keyed job idle: apply demotions, claims/releases (in request order), couplings; recompute groups;
     * publish one epoch. Returns true if ownership or grouping changed.
     */
    public boolean barrier() {
        if (!host.isMain() || pendingTotal.get() != 0) return false;
        if (requests.isEmpty() && !anyDemotedWithState()) {
            purgeDeadKeys();
            return false;
        }
        barriers.increment();
        Snapshot s = snap;
        Map<Object, Map<Long, Claim>> copy = new HashMap<>();
        for (var e : s.byLevel.entrySet()) copy.put(e.getKey(), new HashMap<>(e.getValue()));
        boolean changed = false, edgesChanged = false;
        // 1. demoted keys lose everything first
        for (Key k : allKeys) {
            if (!k.demoted) continue;
            for (Map<Long, Claim> m : copy.values()) changed |= m.values().removeIf(c -> c.key == k);
            Set<Key> nb = edges.remove(k);
            if (nb != null) {
                for (Key o : nb) { Set<Key> on = edges.get(o); if (on != null) { on.remove(k); if (on.isEmpty()) edges.remove(o); } }
                edgesChanged = true;
            }
        }
        // 2. claims / releases in request order; couplings resolved against the resulting ownership
        List<CoupleReq> couples = new ArrayList<>();
        for (Request r; (r = requests.poll()) != null; ) {
            if (r instanceof ClaimReq c) {
                if (c.key.demoted) { refusedClaims.add(c.pos.length); continue; }
                Map<Long, Claim> m = copy.computeIfAbsent(c.level, x -> new HashMap<>());
                for (int i = 0; i < c.pos.length; i++) {
                    Claim cur = m.get(c.pos[i]);
                    if ((cur != null && cur.key != c.key) || (cur != null && !cur.typeId.equals(c.types[i]))
                            || (cur == null && host.externallyOwned(c.level, c.pos[i]))) {
                        refusedClaims.increment();
                        continue;
                    }
                    m.put(c.pos[i], new Claim(c.key, c.types[i], cur == null ? 1 : cur.refs + 1));
                    changed = true;
                }
            } else if (r instanceof ReleaseReq rr) {
                Map<Long, Claim> m = copy.get(rr.level);
                if (m == null) continue;
                for (long p : rr.pos) {
                    Claim cur = m.get(p);
                    if (cur == null || cur.key != rr.key) continue;
                    if (cur.refs > 1) m.put(p, new Claim(cur.key, cur.typeId, cur.refs - 1));
                    else m.remove(p);
                    changed = true;
                }
            } else if (r instanceof CoupleReq cr) {
                couples.add(cr);
            }
        }
        for (CoupleReq cr : couples) {
            if (cr.key.demoted) continue;
            Map<Long, Claim> m = copy.get(cr.level);
            Claim owner = m == null ? null : m.get(cr.pos);
            if (owner == null) {
                if (cr.couple) coupleUnresolved.increment();
                continue;
            }
            Key o = owner.key;
            if (o == cr.key) continue;
            if (cr.couple) {
                edgesChanged |= edges.computeIfAbsent(cr.key, x -> java.util.Collections.newSetFromMap(new IdentityHashMap<>())).add(o);
                edges.computeIfAbsent(o, x -> java.util.Collections.newSetFromMap(new IdentityHashMap<>())).add(cr.key);
            } else {
                Set<Key> a = edges.get(cr.key), b = edges.get(o);
                if (a != null && a.remove(o)) edgesChanged = true;
                if (b != null) b.remove(cr.key);
                if (a != null && a.isEmpty()) edges.remove(cr.key);
                if (b != null && b.isEmpty()) edges.remove(o);
            }
        }
        if (edgesChanged) regroup();
        if (changed) {
            copy.values().removeIf(Map::isEmpty);
            Map<Object, Map<Long, Claim>> frozen = new HashMap<>();
            for (var e : copy.entrySet()) frozen.put(e.getKey(), Map.copyOf(e.getValue()));
            publish(new Snapshot(s.epoch + 1, Map.copyOf(frozen)));
        } else if (edgesChanged) {
            snap = new Snapshot(s.epoch + 1, s.byLevel);
        }
        purgeDeadKeys();
        return changed || edgesChanged;
    }

    /** Connected components of the coupling graph become groups (barrier only: every queue empty, nothing running). */
    private void regroup() {
        lock.lock();
        try {
            Map<Group, Integer> before = new IdentityHashMap<>();
            for (Key k : allKeys) before.merge(k.group, 1, Integer::sum);
            Set<Key> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            int newGroups = 0;
            for (Key k : allKeys) {
                if (seen.contains(k)) continue;
                // BFS over edges
                List<Key> comp = new ArrayList<>();
                ArrayDeque<Key> q = new ArrayDeque<>();
                q.add(k);
                seen.add(k);
                while (!q.isEmpty()) {
                    Key x = q.poll();
                    comp.add(x);
                    for (Key y : edges.getOrDefault(x, Set.of())) if (seen.add(y)) q.add(y);
                }
                // keep the existing group object when the component equals it exactly (no churn for untouched keys)
                Group g0 = k.group;
                boolean same = g0.members.size() == comp.size() && g0.members.containsAll(comp);
                if (same) continue;
                Group g = new Group(groupIds.incrementAndGet());
                g.members.addAll(comp);
                for (Key x : comp) x.group = g;
                newGroups++;
                if (comp.size() > 1) merges.increment();
            }
            Map<Group, Integer> after = new IdentityHashMap<>();
            for (Key k : allKeys) after.merge(k.group, 1, Integer::sum);
            if (after.size() > before.size()) splits.add(after.size() - before.size());
        } finally {
            lock.unlock();
        }
    }

    /** Drop keys whose identity is gone and that hold nothing (no claims, no edges, nothing pending). */
    private void purgeDeadKeys() {
        for (Key k : allKeys) {
            if (k.identity.get() != null || k.pending.get() != 0 || edges.containsKey(k) || hasClaims(k)) continue;
            Map<Integer, List<Key>> byHash = keysByHandle.get(k.handle);
            if (byHash != null) synchronized (byHash) {
                for (var it = byHash.values().iterator(); it.hasNext(); ) {
                    List<Key> l = it.next();
                    l.remove(k);
                    if (l.isEmpty()) it.remove();
                }
            }
            allKeys.remove(k);
        }
    }

    /** Keys whose identity was collected but which still hold claims (the addon forgot to release). */
    public int orphanKeys() {
        int n = 0;
        for (Key k : allKeys) if (k.identity.get() == null && hasClaims(k)) n++;
        return n;
    }

    public void onJobStart(Key k, Runnable hook) { k.onStart = hook; }

    private void publish(Snapshot next) {
        boolean any = !next.byLevel.isEmpty();
        if (any) host.claimsPresent(true);
        snap = next;
        if (!any) host.claimsPresent(false);
    }

    /** MAIN, every keyed job idle: a chunk unloads — drop every keyed claim inside it (one new epoch). */
    public int dropClaims(Object level, java.util.function.LongPredicate inChunk) {
        Snapshot s = snap;
        Map<Long, Claim> m = s.byLevel.get(level);
        if (m == null) return 0;
        Map<Long, Claim> nm = new HashMap<>(m);
        int before = nm.size();
        nm.keySet().removeIf(inChunk::test);
        int dropped = before - nm.size();
        if (dropped == 0) return 0;
        Map<Object, Map<Long, Claim>> copy = new HashMap<>(s.byLevel);
        if (nm.isEmpty()) copy.remove(level); else copy.put(level, Map.copyOf(nm));
        publish(new Snapshot(s.epoch + 1, Map.copyOf(copy)));
        return dropped;
    }

    /** Any thread: does any claim exist in {@code level} matching {@code inChunk}? (cheap pre-check for unloads) */
    public boolean hasClaimIn(Object level, java.util.function.LongPredicate inChunk) {
        Map<Long, Claim> m = snap.byLevel.get(level);
        if (m == null) return false;
        for (long p : m.keySet()) if (inChunk.test(p)) return true;
        return false;
    }

    public void shutdown() {
        stopped = true;
        lock.lock();
        try {
            work.signalAll();
        } finally {
            lock.unlock();
        }
        for (Thread t : workers) t.interrupt();
    }

    // ------------------------------------------------------------------ telemetry

    public int peakConcurrentGroups() { return peakRunning.get(); }

    public String stats(String handleFilter) {
        int keys = 0, demoted = 0, owned = 0;
        Set<Group> groups = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (Key k : allKeys) {
            if (handleFilter != null && !handleFilter.equals(k.handle)) continue;
            keys++;
            if (k.demoted) demoted++;
            groups.add(k.group);
        }
        for (Map<Long, Claim> m : snap.byLevel.values())
            for (Claim c : m.values()) if (handleFilter == null || handleFilter.equals(c.key.handle)) owned++;
        return "keyed" + (handleFilter == null ? "" : " '" + handleFilter + "'") + " pool=" + poolSize
                + " workers=" + workers.size() + " keys=" + keys + " groups=" + groups.size() + " demoted=" + demoted
                + " owned=" + owned + " epoch=" + snap.epoch + " submitted=" + submitted.sum() + " jobs=" + jobsRun.sum()
                + " failures=" + jobFailures.sum() + " refusedSubmits=" + refusedSubmits.sum()
                + " refusedClaims=" + refusedClaims.sum() + " coupleUnresolved=" + coupleUnresolved.sum()
                + " merges=" + merges.sum() + " splits=" + splits.sum() + " barriers=" + barriers.sum()
                + " pending=" + pendingTotal.get() + " peakParallelGroups=" + peakRunning.get()
                + " orphanKeys=" + orphanKeys() + " workerDeaths=" + workerDeaths.sum();
    }

    /** Per-key lines (top {@code n} by job time). */
    public List<String> keyLines(int n) {
        List<Key> l = new ArrayList<>(allKeys);
        l.sort((a, b) -> Long.compare(b.nanos.sum(), a.nanos.sum()));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            Key k = l.get(i);
            out.add(k + " group=" + k.group.id + "(" + k.group.members.size() + ") jobs=" + k.jobs.sum() + " failures="
                    + k.failures.sum() + " refused=" + k.refused.sum() + " pending=" + k.pending.get() + " ms="
                    + k.nanos.sum() / 1_000_000 + (k.demoted ? " DEMOTED" : "") + (k.identity.get() == null ? " (identity gone)" : ""));
        }
        return out;
    }

    // test support
    Set<Key> keysForTest() { return Set.copyOf(allKeys); }
    Map<Key, Set<Key>> edgesForTest() { return edges; }
    static Set<Object> levelSet(Object... l) { return new HashSet<>(java.util.Arrays.asList(l)); }
}
