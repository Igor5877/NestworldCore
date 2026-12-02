package net.nestworld.region;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * CORE-KEYED-DOMAINS-001 K1 — deterministic tests of {@link KeyedDomainEngine} (plain Java, no server). Same style as
 * the other Core deterministic suites: each test returns PASS/FAIL with its evidence line. Run at server start with
 * {@code -Dnestworld.keyedDomainTest=true} (from {@link KeyedDomainSelfTest}) or standalone:
 * {@code java -cp <core classes> net.nestworld.region.KeyedDomainTests}. The "MAIN" thread of the engine is the thread
 * that created the test host.
 */
public final class KeyedDomainTests {
    private KeyedDomainTests() {}

    /** Engine host for tests: MAIN = creating thread, await = poll, levels as strings. */
    static final class TestHost implements KeyedDomainEngine.Host {
        final Thread main = Thread.currentThread();
        final Set<Long> external = ConcurrentHashMap.newKeySet();
        final List<String> logs = Collections.synchronizedList(new ArrayList<>());
        final Object mon = new Object();

        @Override public boolean isMain() { return Thread.currentThread() == main; }
        @Override public void await(BooleanSupplier done) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            synchronized (mon) {
                while (!done.getAsBoolean()) {
                    if (System.nanoTime() > deadline) throw new IllegalStateException("test await timeout");
                    try { mon.wait(1); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                }
            }
        }
        @Override public void signal() { synchronized (mon) { mon.notifyAll(); } }
        @Override public void enter(KeyedDomainEngine.Key key, Set<Object> levels) {}
        @Override public void exit(KeyedDomainEngine.Key key) {}
        @Override public boolean externallyOwned(Object level, long pos) { return external.contains(pos); }
        @Override public void log(String message, Throwable failure) { logs.add(message + ": " + failure); }
    }

    record Result(String name, boolean pass, String detail) {
        @Override public String toString() { return (pass ? "PASS " : "FAIL ") + name + " — " + detail; }
    }

    public static List<Result> runAll() {
        List<Result> out = new ArrayList<>();
        out.add(run("I1+I4 stress (pool 3: 64 keys x 200, 4 keys x 2000 with work)", KeyedDomainTests::i1Stress));
        out.add(run("I2 claim refusal (other key, external owner, type)", KeyedDomainTests::i2Refusal));
        out.add(run("coupling: merge/split only at barrier, serialised, FIFO across keys", KeyedDomainTests::coupling));
        out.add(run("failure => demotion, other groups unaffected", KeyedDomainTests::demotion));
        out.add(run("pool size 1 == serial handle order (recorded scenario)", KeyedDomainTests::poolOneEqualsSerial));
        out.add(run("awaitLevel / awaitKey / non-MAIN submit refused", KeyedDomainTests::awaits));
        out.add(run("parallelism: two keys run concurrently with pool 2", KeyedDomainTests::parallel));
        out.add(run("stock Forge: openKeyed without a backend = inline handle", KeyedDomainTests::stockForgeInline));
        return out;
    }

    private interface Body { String run() throws Exception; }

    private static Result run(String name, Body b) {
        try {
            return new Result(name, true, b.run());
        } catch (AssertionError | Exception e) {
            return new Result(name, false, String.valueOf(e.getMessage()));
        }
    }

    private static void check(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    private static Set<Object> L(String l) { return Set.of(l); }

    // ------------------------------------------------------------------ tests

    /** I1 under contention: per key never two at once, per key strictly FIFO; many keys, small pool. */
    static String i1Stress() {
        return i1Stress(64, 200, 0) + "; " + i1Stress(4, 2000, 2000);
    }

    /** {@code spin} = busy iterations per job: makes a same-key overlap observable if the engine ever allowed one. */
    static String i1Stress(int keys, int perKey, int spin) {
        TestHost h = new TestHost();
        KeyedDomainEngine e = new KeyedDomainEngine(h, 3, "test-keyed-");
        try {
            KeyedDomainEngine.Key[] k = new KeyedDomainEngine.Key[keys];
            AtomicBoolean[] inside = new AtomicBoolean[keys];
            int[] last = new int[keys];
            AtomicInteger violations = new AtomicInteger(), orderViolations = new AtomicInteger();
            for (int i = 0; i < keys; i++) { k[i] = e.key("t", new Object()); inside[i] = new AtomicBoolean(); last[i] = -1; }
            Object[] ids = new Object[keys];
            for (int n = 0; n < perKey; n++) {
                for (int i = 0; i < keys; i++) {
                    final int ki = i, seq = n;
                    boolean ok = e.submit(k[i], L(i % 2 == 0 ? "ow" : "nether"), () -> {
                        if (!inside[ki].compareAndSet(false, true)) violations.incrementAndGet();
                        if (last[ki] != seq - 1) orderViolations.incrementAndGet();
                        last[ki] = seq;
                        for (int x = 0; x < spin; x++) Thread.onSpinWait();
                        inside[ki].set(false);
                    });
                    check(ok, "submit refused");
                }
            }
            e.awaitAll();
            check(violations.get() == 0, "I1 violations=" + violations.get());
            check(orderViolations.get() == 0, "I4 order violations=" + orderViolations.get());
            for (int i = 0; i < keys; i++) check(last[i] == perKey - 1, "key " + i + " ran " + (last[i] + 1));
            check(e.idle(), "not idle");
            return keys + " keys x " + perKey + ": jobs=" + e.jobsRun.sum() + " I1 violations=0 order violations=0 peakParallelGroups="
                    + e.peakConcurrentGroups();
        } finally {
            e.shutdown();
        }
    }

    static String i2Refusal() {
        TestHost h = new TestHost();
        KeyedDomainEngine e = new KeyedDomainEngine(h, 2, "test-keyed-");
        try {
            KeyedDomainEngine.Key a = e.key("t", new Object()), b = e.key("u", new Object());
            h.external.add(7L);
            e.claim(a, "ow", new long[] {1, 2}, new String[] {"x", "x"});
            e.claim(b, "ow", new long[] {1, 3}, new String[] {"x", "x"});   // 1 conflicts with a (other handle too)
            e.claim(b, "ow", new long[] {7}, new String[] {"x"});           // externally (serial domain) owned
            check(e.ownerOf("ow", 1) == null, "claim effective before barrier");
            e.awaitAll();
            check(e.ownerOf("ow", 1) == a && e.ownerOf("ow", 2) == a && e.ownerOf("ow", 3) == b, "owners after barrier");
            check(e.ownerOf("ow", 7) == null, "external position claimed");
            e.claim(a, "ow", new long[] {2}, new String[] {"y"});            // type mismatch with own claim
            e.awaitAll();
            check(e.refusedClaims.sum() == 3, "refusedClaims=" + e.refusedClaims.sum());
            e.release(a, "ow", new long[] {1});
            e.awaitAll();
            check(e.ownerOf("ow", 1) == null, "release");
            return "refusedClaims=3 (other key, external, type) epoch=" + e.snapshot().epoch();
        } finally {
            e.shutdown();
        }
    }

    /** Coupling: before the barrier two keys run in parallel; after it never; FIFO across them; split after uncouple. */
    static String coupling() throws Exception {
        TestHost h = new TestHost();
        KeyedDomainEngine e = new KeyedDomainEngine(h, 2, "test-keyed-");
        try {
            KeyedDomainEngine.Key a = e.key("ae2", new Object()), b = e.key("mek", new Object());
            e.claim(a, "ow", new long[] {10}, new String[] {"grid"});
            e.claim(b, "ow", new long[] {20}, new String[] {"machine"});
            e.awaitAll();
            e.couple(a, "ow", 20, true);
            check(a.group() != b.group(), "merged before barrier");
            // not yet coupled: both can overlap
            check(overlaps(e, a, b), "a/b did not overlap while uncoupled");
            e.awaitAll();                                                   // barrier: merge
            check(a.group() == b.group(), "not merged at barrier");
            List<String> order = Collections.synchronizedList(new ArrayList<>());
            AtomicInteger inGroup = new AtomicInteger(), overlap = new AtomicInteger();
            String[] expected = new String[40];
            for (int i = 0; i < 40; i++) {
                KeyedDomainEngine.Key k = (i % 3 == 0) ? b : a;
                String tag = k.handle() + i;
                expected[i] = tag;
                e.submit(k, L("ow"), () -> {
                    if (inGroup.incrementAndGet() > 1) overlap.incrementAndGet();
                    order.add(tag);
                    try { Thread.sleep(1); } catch (InterruptedException ignored) { }
                    inGroup.decrementAndGet();
                });
            }
            e.awaitAll();
            check(overlap.get() == 0, "coupled keys overlapped " + overlap.get());
            check(order.equals(List.of(expected)), "group FIFO across keys broken: " + order);
            e.couple(a, "ow", 20, false);
            check(a.group() == b.group(), "split before barrier");
            e.awaitAll();
            check(a.group() != b.group(), "not split at barrier");
            check(overlaps(e, a, b), "a/b did not overlap after split");
            e.couple(a, "ow", 999, true);                                    // nobody owns 999
            e.awaitAll();
            check(e.coupleUnresolved.sum() == 1, "coupleUnresolved=" + e.coupleUnresolved.sum());
            return "merge at barrier, 40 jobs serial in submission order, split at barrier, unresolved couple counted";
        } finally {
            e.shutdown();
        }
    }

    /** Submit one long job per key and see whether they ran at the same time. */
    private static boolean overlaps(KeyedDomainEngine e, KeyedDomainEngine.Key a, KeyedDomainEngine.Key b) throws Exception {
        CountDownLatch both = new CountDownLatch(2);
        AtomicBoolean met = new AtomicBoolean();
        Runnable r = () -> {
            both.countDown();
            try { met.compareAndSet(false, both.await(2, TimeUnit.SECONDS)); } catch (InterruptedException ignored) { }
        };
        e.submit(a, L("ow"), r);
        e.submit(b, L("ow"), r);
        e.awaitKey(a);
        e.awaitKey(b);
        return met.get();
    }

    static String demotion() {
        TestHost h = new TestHost();
        KeyedDomainEngine e = new KeyedDomainEngine(h, 2, "test-keyed-");
        try {
            KeyedDomainEngine.Key a = e.key("t", new Object()), b = e.key("t", new Object());
            e.claim(a, "ow", new long[] {1}, new String[] {"x"});
            e.claim(b, "ow", new long[] {2}, new String[] {"x"});
            e.awaitAll();
            AtomicInteger afterFail = new AtomicInteger(), bRan = new AtomicInteger();
            CountDownLatch gate = new CountDownLatch(1);
            e.submit(a, L("ow"), () -> {
                try { gate.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
                throw new IllegalStateException("boom (test)");
            });
            e.submit(a, L("ow"), afterFail::incrementAndGet);                // accepted before the failure: still runs once
            gate.countDown();
            for (int i = 0; i < 50; i++) e.submit(b, L("ow"), bRan::incrementAndGet);
            e.awaitKey(a);
            check(a.demoted(), "a not demoted");
            check(!e.submit(a, L("ow"), () -> { }), "submit accepted for a demoted key");
            check(afterFail.get() == 1, "queued job after failure ran " + afterFail.get());
            check(e.ownerOf("ow", 1) == a, "claims dropped before the barrier");
            e.awaitAll();
            check(e.ownerOf("ow", 1) == null, "demoted key kept its claim after the barrier");
            check(e.ownerOf("ow", 2) == b && bRan.get() == 50 && !b.demoted(), "other group affected");
            check(e.submit(b, L("ow"), () -> { }), "b refused");
            e.awaitAll();
            return "a demoted on exception, later submit refused, queued job ran once, claim dropped at barrier, b ran 50/50";
        } finally {
            e.shutdown();
        }
    }

    /** Recorded scenario: 3 keys, interleaved, jobs with varying length. Pool 1 must execute in global submission order —
     *  exactly what the serial handle does (one FIFO queue, one thread). */
    static String poolOneEqualsSerial() {
        TestHost h = new TestHost();
        KeyedDomainEngine e = new KeyedDomainEngine(h, 1, "test-keyed-");
        try {
            KeyedDomainEngine.Key[] k = {e.key("t", new Object()), e.key("t", new Object()), e.key("t", new Object())};
            List<Integer> serialOrder = new ArrayList<>(), keyedOrder = Collections.synchronizedList(new ArrayList<>());
            int[] pattern = {0, 0, 1, 2, 1, 0, 2, 2, 1, 0, 1, 1, 2, 0, 0, 2};
            for (int round = 0; round < 10; round++) {
                for (int i = 0; i < pattern.length; i++) {
                    int id = round * 100 + i;
                    serialOrder.add(id);                                     // serial handle: global FIFO
                    e.submit(k[pattern[i]], L(i % 2 == 0 ? "ow" : "end"), () -> {
                        keyedOrder.add(id);
                        if (id % 7 == 0) try { Thread.sleep(1); } catch (InterruptedException ignored) { }
                    });
                }
                if (round % 3 == 2) e.awaitAll();                            // barriers at the same points
            }
            e.awaitAll();
            check(keyedOrder.equals(serialOrder), "order differs at index " + firstDiff(serialOrder, keyedOrder));
            return "160 jobs, 3 keys, order identical to the serial handle's FIFO";
        } finally {
            e.shutdown();
        }
    }

    private static int firstDiff(List<Integer> a, List<Integer> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) if (!a.get(i).equals(b.get(i))) return i;
        return Math.min(a.size(), b.size());
    }

    static String awaits() throws Exception {
        TestHost h = new TestHost();
        KeyedDomainEngine e = new KeyedDomainEngine(h, 2, "test-keyed-");
        try {
            KeyedDomainEngine.Key a = e.key("t", new Object()), b = e.key("t", new Object());
            CountDownLatch release = new CountDownLatch(1);
            e.submit(a, L("ow"), () -> { try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { } });
            AtomicBoolean bDone = new AtomicBoolean();
            e.submit(b, L("nether"), () -> bDone.set(true));
            e.awaitLevel("nether");
            check(bDone.get(), "awaitLevel(nether) returned before b");
            check(!e.levelIdle("ow"), "ow idle while a blocked");
            AtomicBoolean refused = new AtomicBoolean();
            Thread t = new Thread(() -> refused.set(!e.submit(b, L("ow"), () -> { })));
            t.start();
            t.join();
            check(refused.get(), "non-MAIN submit accepted");
            release.countDown();
            e.awaitKey(a);
            check(e.levelIdle("ow") && e.idle(), "not idle after awaitKey");
            check(!e.submit(a, Set.of(), () -> { }), "empty level set accepted");
            return "awaitLevel scoped to its level, awaitKey, non-MAIN and empty-levels submits refused";
        } finally {
            e.shutdown();
        }
    }

    static String parallel() throws Exception {
        TestHost h = new TestHost();
        KeyedDomainEngine e = new KeyedDomainEngine(h, 2, "test-keyed-");
        try {
            KeyedDomainEngine.Key a = e.key("t", new Object()), b = e.key("t", new Object());
            check(overlaps(e, a, b), "two keys did not run concurrently");
            return "two keys of one level ran concurrently on 2 pool threads";
        } finally {
            e.shutdown();
        }
    }

    /** Negative controls: with an injected engine fault the corresponding test must FAIL. */
    public static List<Result> runNegativeControls() {
        List<Result> out = new ArrayList<>();
        try {
            KeyedDomainEngine.TEST_FAULT = 1;
            Result r = run("I1+I4 stress", KeyedDomainTests::i1Stress);
            out.add(new Result("negative control fault=1 (group stays schedulable) detected by I1 stress", !r.pass, r.detail));
            KeyedDomainEngine.TEST_FAULT = 2;
            r = run("pool 1 == serial", KeyedDomainTests::poolOneEqualsSerial);
            out.add(new Result("negative control fault=2 (ready order by group id) detected by pool-1 test", !r.pass, r.detail));
        } finally {
            KeyedDomainEngine.TEST_FAULT = 0;
        }
        return out;
    }

    /** Without a registered backend (stock Forge) the facade must hand out the inline handle. On a NestWorld server the
     *  backend is installed, so this test reports SKIPPED there; it is run standalone (no backend) for evidence. */
    static String stockForgeInline() {
        if (net.nestworld.modapi.domain.DomainBackendRegistry.current() != null) return "SKIPPED (backend installed: NestWorld server)";
        net.nestworld.modapi.domain.KeyedDomainHandle h = net.nestworld.modapi.domain.NestWorldDomains.openKeyed("t");
        Object id = new Object();
        net.nestworld.modapi.domain.DomainKey k = h.key(id);
        AtomicBoolean ran = new AtomicBoolean();
        boolean queued = h.submit(k, Set.of(), () -> ran.set(true));
        h.claim(k, null, new long[] {1}, new String[] {"x"});
        h.couple(k, null, 1);
        h.awaitAll();
        check(!queued && !ran.get(), "inline handle queued a job");
        check(!h.owns(k, null, 1), "inline handle owns a claim");
        check(h.currentKey() == null && !h.isDomainThread() && !k.demoted() && k.identity() == id, "inline key/thread state");
        check(h.stats().contains("INLINE"), "stats: " + h.stats());
        return "submit=false (caller runs inline), claims/coupling no-ops, " + h.stats();
    }

    public static void main(String[] args) {
        boolean ok = true;
        for (Result r : runNegativeControls()) {
            System.out.println(r);
            ok &= r.pass;
        }
        for (Result r : runAll()) {
            System.out.println(r);
            ok &= r.pass;
        }
        System.out.println(ok ? "KEYED ENGINE TESTS: PASS" : "KEYED ENGINE TESTS: FAIL");
        System.exit(ok ? 0 : 1);
    }
}
