package net.nestworld.compat.ae2.kernel;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Concurrency kernel of nestworld-compat-ae2 (docs/compat/AE2-COMPAT-DESIGN-001.3.md, approved).
 * Plain Java, no Minecraft or AE2 types: the Mixin glue maps AE2 entries onto {@link #guarded}.
 *
 * <p>Guarantees, each tied to a design section:
 * <ul>
 *   <li>One AE2 concurrency domain = the member grids' {@link DomainLock}s, held together; outermost
 *       entries take T0 (topology) first, then domains in ascending serial order, then validate
 *       (001 §3, 001.1 §4). Nested entries never block on a lower-order lock: they try once and
 *       otherwise refuse with no side effects (M2).</li>
 *   <li>NORMAL → QUIESCING → DEGRADED (001.3 §2–§4): in-flight NORMAL operations are counted in
 *       correctness-grade atomic stripes; the mode is validated after acquisition and before the
 *       first mutation; one CAS owner completes the transition and runs pending admissions under the
 *       global lock G; a detector's original call returns only after its admission ran.</li>
 *   <li>M1 (001.2 §2, 001.3 §6): notifications deferred inside a section are delivered in exact FIFO
 *       order on the same thread at the outermost exit, after the locks are released; delivery stops
 *       at the first exception, which propagates; the rest are discarded.</li>
 *   <li>T2 (001.4 §2): {@link #suspended} fully leaves the outermost section before device code runs
 *       and re-enters through a fresh outer entry under the current mode; a suspended thread is
 *       never counted in flight, so device code may itself enter AE2 during QUIESCING.</li>
 * </ul>
 */
public final class Ae2Kernel {
    public enum Mode { NORMAL, QUIESCING, DEGRADED }

    /** Test hook points (deterministic interleaving tests only; {@code null} in production). */
    public enum Point { AFTER_MODE_READ, AFTER_INCREMENT, BEFORE_MODE_CHECK, BEFORE_BODY, AFTER_DECREMENT, AFTER_PUBLISH, BEFORE_CAS, AFTER_CAS, SUSPENDED }

    @FunctionalInterface
    public interface Body<T> {
        T run() throws Throwable;
    }

    @FunctionalInterface
    public interface Hook {
        void at(Point point);
    }

    private static final int NORMAL = 0, QUIESCING = 1, DEGRADED = 2;
    private static final int STRIPES = 64;              // power of two
    private static final int PAD = 16;                  // ints per stripe: one 64-byte line each
    private static final int MAX_VALIDATE_RETRIES = 1000;

    private final AtomicIntegerArray inflight = new AtomicIntegerArray(STRIPES * PAD);
    private final AtomicInteger mode = new AtomicInteger(NORMAL);
    private final ReentrantLock t0 = new ReentrantLock();
    private final ReentrantLock g = new ReentrantLock();
    private final ConcurrentLinkedQueue<Admission> pending = new ConcurrentLinkedQueue<>();
    private final ThreadLocal<Section> sections = ThreadLocal.withInitial(Section::new);
    /**
     * 0.10.11 ENERGY-FAST (kill switch {@code -Dnestworld.compatAe2.energyFastPath=false}): the section of one bound
     * hot thread (the server thread) is read from a field instead of the thread-local map; any other thread uses the
     * thread-local as before. {@link Section#owner} is final, so a reader can only ever use its own section.
     */
    public static final boolean FAST = !"false".equals(System.getProperty("nestworld.compatAe2.energyFastPath"));
    private volatile Section hot;
    private final Consumer<String> diagnostics;
    public final Metrics metrics = new Metrics();
    private volatile Hook hook;

    public Ae2Kernel(Consumer<String> diagnostics) {
        this.diagnostics = diagnostics;
    }

    public Mode mode() {
        return Mode.values()[mode.get()];
    }

    /** The current thread's section (ENERGY-FAST: the bound hot thread's section without a thread-local lookup). */
    private Section section() {
        Section h = hot;
        if (h != null && h.owner == Thread.currentThread()) return h;
        return sections.get();
    }

    /** ENERGY-FAST: binds the calling thread (the server thread) as the hot thread; no effect with the switch off. */
    public void bindHotThread() {
        if (FAST) hot = sections.get();
    }

    // ------------------------------------------------------------------ AE2-NETDIAG-001 (observation only)

    /** Reason of the first mode transition (the unaudited path / admission that left NORMAL); null while NORMAL. */
    public volatile String modeReason;
    /** Wall time (ms) and thread of the last mode transition; 0 / null while NORMAL. */
    public volatile long modeSinceMillis;
    public volatile String modeThread;
    /** Observer of mode transitions ({@code from, to, reason}); never changes the transition. */
    public volatile TransitionListener transitionListener;

    @FunctionalInterface
    public interface TransitionListener {
        void transition(String from, String to, String reason);
    }

    private void noteMode(String from, String to, String reason) {
        if (modeReason == null || "NORMAL".equals(from)) modeReason = reason;
        modeSinceMillis = System.currentTimeMillis();
        modeThread = Thread.currentThread().getName();
        TransitionListener l = transitionListener;
        if (l != null) {
            try {
                l.transition(from, to, reason);
            } catch (Throwable ignored) {
                // observation only
            }
        }
    }

    /** Tests only. */
    public void setHook(Hook hook) {
        this.hook = hook;
    }

    /** True while the current thread is inside a guarded section (any depth). */
    public boolean inSection() {
        return section().depth > 0;
    }

    /** True while the current thread runs under the global lock G (DEGRADED entry or admission). */
    public boolean inDegradedSection() {
        Section s = section();
        return s.depth > 0 && s.degraded;
    }

    // ------------------------------------------------------------------ guarded execution

    /**
     * Runs {@code body} as a guarded AE2 entry described by {@code spec}. A nested entry that cannot
     * take a lower-order lock without blocking throws {@link NestedRefusal} (M2): callers whose AE2
     * contract has a "nothing moved" result catch it.
     */
    public <T> T guarded(DomainSpec spec, Body<T> body) throws Throwable {
        return run(spec, body, true);
    }

    /**
     * {@link #guarded} for entries with no refusal value (topology, accounting, TickManager). A nested
     * lower-order lock that cannot be taken without blocking is an unaudited path here: aborting the
     * entry halfway would corrupt AE2, and blocking could deadlock, so it fails loud and the kernel
     * switches to serialization (001.4 §4: lock-order enforcement stays active everywhere).
     */
    public <T> T guardedStrict(DomainSpec spec, Body<T> body) throws Throwable {
        return run(spec, body, false);
    }

    private <T> T run(DomainSpec spec, Body<T> body, boolean refusable) throws Throwable {
        Section s = section();
        if (s.depth > 0) {
            return nested(s, spec, body, refusable);
        }
        enterOuter(s, spec);
        if (spec.topology()) s.topology++;
        s.entered = true;
        s.depth = 1;
        T result = null;
        Throwable opEx = null;
        try {
            point(Point.BEFORE_BODY);
            result = body.run();
        } catch (Throwable t) {
            opEx = t;
        }
        s.depth = 0;
        if (spec.topology()) s.topology--;
        if (s.entered) {                                   // false only if a T2 resume failed to re-enter
            s.entered = false;
            exitOuter(s);
        }
        Throwable admissionEx = null;
        if (!s.own.isEmpty()) {
            for (Admission a : s.own) {
                if (a.failure != null && admissionEx == null) admissionEx = a.failure;
            }
            s.own.clear();
        }
        Throwable callbackEx = null;
        if (!FAST || !s.deferred.isEmpty()) {            // ENERGY-FAST: nothing deferred => nothing to swap or deliver
            ArrayList<Object> queue = s.deferred;
            s.deferred = new ArrayList<>();
            callbackEx = deliver(queue);
        }
        Throwable opFirst = opEx != null ? opEx : admissionEx;
        if (callbackEx != null) {
            if (opFirst != null) {
                // 001.3 §6: the callback would have unwound first in vanilla; E_op is reported, not attached
                diagnostics.accept("AE2 guarded operation exception superseded by a deferred callback exception: " + opFirst);
            }
            throw callbackEx;
        }
        if (opFirst != null) throw opFirst;
        return result;
    }

    /** {@link #guarded} without checked exceptions (for Mixin wrappers). */
    public <T> T guardedUnchecked(DomainSpec spec, Body<T> body) {
        try {
            return guarded(spec, body);
        } catch (Throwable t) {
            throw Ae2Kernel.<RuntimeException>sneaky(t);
        }
    }

    /** {@link #guardedStrict} without checked exceptions (for Mixin wrappers). */
    public <T> T guardedStrictUnchecked(DomainSpec spec, Body<T> body) {
        try {
            return guardedStrict(spec, body);
        } catch (Throwable t) {
            throw Ae2Kernel.<RuntimeException>sneaky(t);
        }
    }

    /**
     * ENERGY-FAST nested entry for a single-lock non-topology spec: when the current thread is already inside a section
     * that holds {@code lock} (or runs DEGRADED), {@link #guarded} would acquire nothing, validate a set equal to the one it
     * resolved and only add one nesting level — this does exactly that without the spec. Returns the section token
     * (pass it to {@link #exitNestedHeld}) or {@code null} when the general path is required. The caller guarantees the
     * spec's member set is exactly {@code {lock}}.
     */
    public Object enterNestedHeld(DomainLock lock) {
        if (!FAST) return null;
        Section s = section();
        if (s.depth <= 0 || !(s.degraded || lock.isHeldByCurrentThread())) return null;
        s.depth++;
        metrics.fastNested.increment();
        return s;
    }

    public void exitNestedHeld(Object token) {
        ((Section) token).depth--;
    }

    /** True while the current thread is inside a topology section (T0 entry, any depth, any mode). */
    public boolean inTopologySection() {
        Section s = section();
        return s.depth > 0 && s.topology > 0;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> E sneaky(Throwable t) throws E {
        throw (E) t;
    }

    // ------------------------------------------------------------------ T2 suspension

    /**
     * T2 suspension (AE2-COMPAT-DESIGN-001.4 §2): runs arbitrary device code from inside an outermost
     * guarded section without holding anything. The section is fully left first (locks released,
     * in-flight decremented, a pending transition completed, the section's own admissions awaited,
     * M1 notifications delivered), {@code device} runs at depth 0, and the section is then re-entered
     * as a fresh outer entry under the mode current at that moment, resolving and validating
     * {@code resumeSpec} again. No kernel state is carried across; the caller must revalidate every
     * piece of AE2 state it read before the call.
     *
     * <p>The section is re-entered on every path (also when delivery or {@code device} throws), so
     * the code that unwinds afterwards still runs guarded; the first exception then propagates and
     * {@code device} is not run if delivery failed. Only the outermost frame may suspend; anything
     * else is an unaudited path.
     */
    public <T> T suspended(DomainSpec resumeSpec, Body<T> device) throws Throwable {
        Section s = section();
        if (s.depth != 1 || !s.entered || s.redirect != null) {
            throw unaudited("T2 suspension requested from depth " + s.depth + (s.redirect != null ? " inside an admission" : ""));
        }
        // leave: exactly the outermost exit of guarded()
        int savedTopology = s.topology;                    // device code starts with a clean frame stack
        s.topology = 0;
        s.depth = 0;
        s.entered = false;
        exitOuter(s);
        Throwable leaveEx = null;
        for (Admission a : s.own) {
            if (a.failure != null && leaveEx == null) leaveEx = a.failure;
        }
        s.own.clear();
        ArrayList<Object> queue = s.deferred;
        s.deferred = new ArrayList<>();
        Throwable callbackEx = deliver(queue);
        if (callbackEx != null) {
            if (leaveEx != null) diagnostics.accept("AE2 admission exception superseded by a deferred callback exception: " + leaveEx);
            leaveEx = callbackEx;
        }
        metrics.suspensions.increment();
        T result = null;
        Throwable deviceEx = leaveEx;
        if (leaveEx == null) {
            point(Point.SUSPENDED);
            try {
                result = device.run();
            } catch (Throwable t) {
                deviceEx = t;
            }
        }
        // resume: a fresh outer entry under the current mode
        try {
            enterOuter(s, resumeSpec);
        } catch (Throwable t) {
            if (deviceEx != null) t.addSuppressed(deviceEx);
            throw t;                                       // not entered: guarded() skips the exit
        }
        s.entered = true;
        s.depth = 1;
        s.topology = savedTopology;
        metrics.resumes.increment();
        if (deviceEx != null) throw deviceEx;
        return result;
    }

    /** {@link #suspended} without checked exceptions (for Mixin wrappers). */
    public <T> T suspendedUnchecked(DomainSpec resumeSpec, Body<T> device) {
        try {
            return suspended(resumeSpec, device);
        } catch (Throwable t) {
            throw Ae2Kernel.<RuntimeException>sneaky(t);
        }
    }

    // ------------------------------------------------------------------ M1 deferral

    /**
     * Defers a notification if the current thread is inside a guarded section (M1); returns
     * {@code false} when it is not, in which case the caller runs the notification inline.
     */
    public boolean defer(Runnable notification) {
        Section s = section();
        if (s.depth == 0) return false;
        (s.redirect != null ? s.redirect : s.deferred).add(notification);
        metrics.deferred.increment();
        return true;
    }

    private Throwable deliver(List<Object> queue) {
        for (Object o : queue) {
            if (o instanceof Admission a) {
                Throwable t = deliver(a.notifications);
                if (t != null) return t;
            } else {
                try {
                    ((Runnable) o).run();
                } catch (Throwable t) {
                    metrics.callbackExceptions.increment();
                    return t;                     // stop at the first exception; the rest is discarded
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ M5c detection

    /**
     * Called from inside a guarded section when an unaudited participant must be admitted. In
     * DEGRADED (holding G) the continuation runs now; otherwise it is queued as the exact continuation,
     * the mode moves to QUIESCING, and the current outermost call returns only after it ran under G.
     */
    public void admitUnknown(Runnable continuation, String diagnostic) {
        Section s = section();
        if (s.depth == 0) throw new IllegalStateException("admitUnknown outside a guarded section");
        diagnostics.accept(diagnostic);
        metrics.unknownDetected.increment();
        if (s.degraded) {
            continuation.run();
            metrics.admissions.increment();
            return;
        }
        Admission a = new Admission(continuation);
        (s.redirect != null ? s.redirect : s.deferred).add(a);   // FIFO position of its notifications
        s.own.add(a);
        pending.add(a);                                          // before publication (happens-before)
        if (mode.compareAndSet(NORMAL, QUIESCING)) noteMode("NORMAL", "QUIESCING", diagnostic);
        point(Point.AFTER_PUBLISH);
    }

    /** An unaudited path was reached: serialize from now on, fail this operation loud. */
    public UnauditedPathException unaudited(String what) {
        diagnostics.accept("AE2 unaudited path: " + what);
        metrics.unauditedPaths.increment();
        if (mode.compareAndSet(NORMAL, QUIESCING)) noteMode("NORMAL", "QUIESCING", what);
        return new UnauditedPathException(what);
    }

    // ------------------------------------------------------------------ outer entry / exit

    private void enterOuter(Section s, DomainSpec spec) {
        for (int round = 0; ; round++) {
            int m = mode.get();
            if (m == DEGRADED) {
                g.lock();
                s.degraded = true;
                metrics.degradedEntries.increment();
                return;
            }
            if (m == QUIESCING) {
                tryCompleteTransition(s);
                if (mode.get() == QUIESCING) park(round);
                continue;
            }
            point(Point.AFTER_MODE_READ);
            int stripe = stripeIndex();
            inflight.incrementAndGet(stripe * PAD);       // (1) announce in-flight
            s.stripe = stripe;
            point(Point.AFTER_INCREMENT);
            acquireOuter(s, spec);                         // (2) T0, ascending domains, validate
            point(Point.BEFORE_MODE_CHECK);
            if (mode.get() != NORMAL) {                    // (3) final NORMAL check before the first mutation
                releaseAll(s);
                inflight.decrementAndGet(stripe * PAD);
                s.stripe = -1;
                metrics.backouts.increment();
                tryCompleteTransition(s);
                continue;
            }
            s.degraded = false;
            metrics.normalEntries.increment();
            return;
        }
    }

    private void exitOuter(Section s) {
        if (s.degraded) {
            s.degraded = false;
            g.unlock();
            return;
        }
        releaseAll(s);
        inflight.decrementAndGet(s.stripe * PAD);          // (5)
        s.stripe = -1;
        point(Point.AFTER_DECREMENT);
        if (mode.get() != NORMAL) tryCompleteTransition(s);
        for (int round = 0; hasUndone(s.own); round++) {   // the original call waits for its admission
            tryCompleteTransition(s);
            if (hasUndone(s.own)) park(round);
        }
    }

    private static boolean hasUndone(List<Admission> own) {
        if (own.isEmpty()) return false;
        for (Admission a : own) if (!a.done) return true;
        return false;
    }

    private void acquireOuter(Section s, DomainSpec spec) {
        if (spec.topology()) {
            t0.lock();
            s.holdsT0 = true;
        }
        for (int attempt = 0; ; attempt++) {
            for (DomainLock d : sortedDistinct(spec.resolve())) {
                if (d.lock.isHeldByCurrentThread()) continue;
                if (!d.lock.tryLock()) {
                    metrics.contended.increment();
                    d.lock.lock();
                }
                s.held.add(d);
                metrics.acquisitions.increment();
            }
            if (spec.validate()) return;
            releaseDomainsDownTo(s, 0);
            metrics.retries.increment();
            if (attempt > MAX_VALIDATE_RETRIES) {
                releaseAll(s);
                throw new IllegalStateException("AE2 domain validation did not converge after " + attempt + " retries");
            }
            park(attempt);
        }
    }

    // ------------------------------------------------------------------ nested entry

    private <T> T nested(Section s, DomainSpec spec, Body<T> body, boolean refusable) throws Throwable {
        int before = s.held.size();
        boolean tookT0 = false;
        if (!s.degraded) {
            if (spec.topology() && !s.holdsT0) {
                if (!s.held.isEmpty()) throw unaudited("T0 requested while AE2 domain locks are held");
                t0.lock();
                s.holdsT0 = true;
                tookT0 = true;
            }
            acquireNested(s, spec, before, refusable);
        }
        s.depth++;
        if (spec.topology()) s.topology++;
        try {
            return body.run();
        } finally {
            if (spec.topology()) s.topology--;
            s.depth--;
            releaseDomainsDownTo(s, before);
            if (tookT0) {
                s.holdsT0 = false;
                t0.unlock();
            }
        }
    }

    private void acquireNested(Section s, DomainSpec spec, int base, boolean refusable) {
        for (int attempt = 0; ; attempt++) {
            boolean ok = true;
            for (DomainLock d : sortedDistinct(spec.resolve())) {
                if (d.lock.isHeldByCurrentThread()) continue;
                if (d.serial() > maxHeldSerial(s)) {
                    d.lock.lock();                          // ordered: safe to block
                    s.held.add(d);
                    metrics.acquisitions.increment();
                } else if (d.lock.tryLock()) {              // lower order: never block
                    s.held.add(d);
                    metrics.outOfOrderTries.increment();
                } else {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                releaseDomainsDownTo(s, base);
                if (!refusable) throw unaudited("nested lower-order AE2 domain unavailable in a non-refusable entry");
                metrics.refusals.increment();
                throw NestedRefusal.INSTANCE;
            }
            if (spec.validate()) return;
            releaseDomainsDownTo(s, base);
            metrics.retries.increment();
            if (attempt > MAX_VALIDATE_RETRIES) {
                if (!refusable) throw unaudited("nested AE2 domain validation did not converge");
                metrics.refusals.increment();
                throw NestedRefusal.INSTANCE;
            }
        }
    }

    // ------------------------------------------------------------------ transition

    /** Completes QUIESCING → DEGRADED if no NORMAL operation is in flight; exactly one CAS owner. */
    void tryCompleteTransition(Section s) {
        if (mode.get() != QUIESCING) return;
        if (inflightSum() != 0) return;
        point(Point.BEFORE_CAS);
        if (!mode.compareAndSet(QUIESCING, DEGRADED)) return;
        metrics.transitions.increment();
        noteMode("QUIESCING", "DEGRADED", modeReason);
        point(Point.AFTER_CAS);
        g.lock();
        boolean savedDegraded = s.degraded;
        int savedDepth = s.depth;
        ArrayList<Object> savedRedirect = s.redirect;
        s.degraded = true;
        s.depth = savedDepth + 1;                          // continuations run as nested DEGRADED code
        try {
            Admission a;
            while ((a = pending.poll()) != null) {
                s.redirect = a.notifications;
                try {
                    a.continuation.run();
                } catch (Throwable t) {
                    a.failure = t;
                } finally {
                    s.redirect = savedRedirect;
                    metrics.admissions.increment();
                    a.done = true;
                }
            }
        } finally {
            s.degraded = savedDegraded;
            s.depth = savedDepth;
            g.unlock();
        }
        diagnostics.accept("AE2 compat: switched to DEGRADED (global serialization) until restart");
    }

    int inflightSum() {
        int sum = 0;
        for (int i = 0; i < STRIPES; i++) sum += inflight.get(i * PAD);
        return sum;
    }

    // ------------------------------------------------------------------ helpers

    private void releaseAll(Section s) {
        releaseDomainsDownTo(s, 0);
        if (s.holdsT0) {
            s.holdsT0 = false;
            t0.unlock();
        }
    }

    private static void releaseDomainsDownTo(Section s, int size) {
        for (int i = s.held.size() - 1; i >= size; i--) {
            s.held.remove(i).lock.unlock();
        }
    }

    private static long maxHeldSerial(Section s) {
        long max = Long.MIN_VALUE;
        for (DomainLock d : s.held) if (d.serial() > max) max = d.serial();
        return max;
    }

    private static List<DomainLock> sortedDistinct(List<DomainLock> in) {
        if (in.size() <= 1) return in;
        ArrayList<DomainLock> out = new ArrayList<>(in);
        out.sort(null);
        for (int i = out.size() - 1; i > 0; i--) if (out.get(i) == out.get(i - 1)) out.remove(i);
        return out;
    }

    private static int stripeIndex() {
        return (int) (Thread.currentThread().getId() & (STRIPES - 1));
    }

    private static void park(int round) {
        LockSupport.parkNanos(Math.min(1_000_000L, 20_000L << Math.min(round, 6)));
    }

    private void point(Point p) {
        Hook h = hook;
        if (h != null) h.at(p);
    }

    // ------------------------------------------------------------------ state

    static final class Section {
        final Thread owner = Thread.currentThread();       // ThreadLocal initial value: created on its own thread
        int depth;
        int topology;                                       // open frames whose spec is topology
        boolean entered;                                    // this thread currently holds an outer entry
        boolean degraded;
        int stripe = -1;
        boolean holdsT0;
        final ArrayList<DomainLock> held = new ArrayList<>();
        ArrayList<Object> deferred = new ArrayList<>();     // Runnable or Admission (FIFO marker)
        ArrayList<Object> redirect;                         // set while a continuation runs
        final ArrayList<Admission> own = new ArrayList<>();
    }

    static final class Admission {
        final Runnable continuation;
        final ArrayList<Object> notifications = new ArrayList<>();
        volatile boolean done;
        volatile Throwable failure;

        Admission(Runnable continuation) {
            this.continuation = continuation;
        }
    }

    public static final class Metrics {
        public final LongAdder normalEntries = new LongAdder();
        public final LongAdder degradedEntries = new LongAdder();
        public final LongAdder acquisitions = new LongAdder();
        public final LongAdder contended = new LongAdder();
        public final LongAdder retries = new LongAdder();
        public final LongAdder backouts = new LongAdder();
        public final LongAdder outOfOrderTries = new LongAdder();
        public final LongAdder refusals = new LongAdder();
        public final LongAdder deferred = new LongAdder();
        public final LongAdder callbackExceptions = new LongAdder();
        public final LongAdder unknownDetected = new LongAdder();
        public final LongAdder admissions = new LongAdder();
        public final LongAdder transitions = new LongAdder();
        public final LongAdder unauditedPaths = new LongAdder();
        public final LongAdder suspensions = new LongAdder();
        public final LongAdder resumes = new LongAdder();
        public final LongAdder fastNested = new LongAdder();
    }
}
