package net.nestworld.compat.ae2.glue;

import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import net.minecraftforge.server.ServerLifecycleHooks;

/**
 * AE2-UNPIN-001 CRAFT-CALC-DEDUPE (flag {@code craftCalcDedupe}, verify {@code craftCalcDedupeVerify=N}): rig census
 * 2026-11-30 — 70 % of crafting calculations are the same (grid, tick, key) and 96 % end with missing items. Within one
 * grid and one server tick, an identical request (same key, amount, strategy, same cached-inventory buffer, no job
 * submitted in between) is computed by AE2 from the identical snapshot with the same deterministic algorithm, so it gets
 * the plan of the first request:
 * <ul>
 * <li>missing-items plan (simulation) — returned shared: requesters never submit it;</li>
 * <li>craftable plan — never shared: the duplicate then starts its own real calculation (AE2's own call) and waits for it
 *     (its craft request is decided up to ~1 tick later; owner-accepted latency class);</li>
 * <li>verify: every N-th dedupe also runs the real calculation and compares the plans; first mismatch disables the
 *     dedupe for the rest of the run.</li>
 * </ul>
 */
public final class CraftCalcDedupe {
    private CraftCalcDedupe() {}

    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.craftCalcDedupe");
    static final int VERIFY = Integer.getInteger("nestworld.compatAe2.craftCalcDedupeVerify", 64);
    static volatile boolean disabled;
    static volatile String disabledWhy = "-";

    private record Key(Object service, int tick, Object buffer, long epoch, AEKey what, long amount, CalculationStrategy strategy) {}

    private static final Map<Object, long[]> EPOCH = new IdentityHashMap<>();          // service -> {submitJob count}
    private static final Map<Key, Future<ICraftingPlan>> FIRST = new HashMap<>();
    private static int mapTick = Integer.MIN_VALUE;
    private static long seq;
    static final LongAdder calls = new LongAdder(), shared = new LongAdder(), sharedSimulation = new LongAdder(),
            craftableFallback = new LongAdder(), verified = new LongAdder(), mismatches = new LongAdder();

    static final java.util.concurrent.ConcurrentHashMap<String, LongAdder> SUBMIT_RESULTS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Census of CraftingService.submitJob outcomes by result ("ok" or the error code) and thread kind. */
    public static void submitResult(appeng.api.networking.crafting.ICraftingSubmitResult r) {
        String k = (r == null ? "null" : r.successful() ? "ok" : String.valueOf(r.errorCode()))
                + (Ae2Compat.onMainThread() ? "@main" : "@" + (GridWorker.isWorkerThread() ? "worker" : "other"));
        SUBMIT_RESULTS.computeIfAbsent(k, x -> new LongAdder()).increment();
    }

    static final LongAdder submitHead = new LongAdder();

    public static synchronized void submitted(Object service) {
        submitHead.increment();
        EPOCH.computeIfAbsent(service, k -> new long[1])[0]++;
    }

    /** Called instead of AE2's beginCraftingCalculation; {@code real} is AE2's own call. */
    public static synchronized Future<ICraftingPlan> begin(Object service, Object buffer, AEKey what, long amount, CalculationStrategy strategy,
                                                           Supplier<Future<ICraftingPlan>> real) {
        calls.increment();
        if (disabled) return real.get();
        var srv = ServerLifecycleHooks.getCurrentServer();
        int tick = srv == null ? 0 : srv.getTickCount();
        if (tick != mapTick) { FIRST.clear(); mapTick = tick; }
        long epoch = EPOCH.computeIfAbsent(service, k -> new long[1])[0];
        Key k = new Key(service, tick, buffer, epoch, what, amount, strategy);
        Future<ICraftingPlan> first = FIRST.get(k);
        if (first == null) {
            Future<ICraftingPlan> f = real.get();
            FIRST.put(k, f);
            return f;
        }
        shared.increment();
        Future<ICraftingPlan> verifyReal = (VERIFY > 0 && ++seq % VERIFY == 0) ? real.get() : null;
        return new Shared(first, real, verifyReal);
    }

    private static boolean same(ICraftingPlan a, ICraftingPlan b) {
        return a.simulation() == b.simulation() && a.bytes() == b.bytes() && a.multiplePaths() == b.multiplePaths()
                && Objects.equals(a.finalOutput(), b.finalOutput()) && counts(a.usedItems()).equals(counts(b.usedItems()))
                && counts(a.emittedItems()).equals(counts(b.emittedItems())) && counts(a.missingItems()).equals(counts(b.missingItems()))
                && a.patternTimes().equals(b.patternTimes());
    }

    private static Map<AEKey, Long> counts(KeyCounter c) {
        Map<AEKey, Long> m = new HashMap<>();
        if (c != null) for (var e : c) m.put(e.getKey(), e.getLongValue());
        return m;
    }

    /** The duplicate's future: the first plan if it is a missing-items plan, otherwise a real calculation of its own. */
    private static final class Shared implements Future<ICraftingPlan> {
        private final Future<ICraftingPlan> first;
        private final Supplier<Future<ICraftingPlan>> real;
        private Future<ICraftingPlan> own, verifyReal;
        private boolean counted;

        Shared(Future<ICraftingPlan> first, Supplier<Future<ICraftingPlan>> real, Future<ICraftingPlan> verifyReal) {
            this.first = first; this.real = real; this.verifyReal = verifyReal;
        }

        private ICraftingPlan firstPlan() {
            try { return first.get(); } catch (Exception e) { return null; }
        }

        /** first done: decide (shared simulation plan, or start own). */
        private synchronized void decide() {
            if (own != null || counted || !first.isDone()) return;
            ICraftingPlan p = firstPlan();
            if (p != null && p.simulation()) {
                counted = true;
                sharedSimulation.increment();
            } else {
                craftableFallback.increment();
                own = real.get();
            }
        }

        private void verify(ICraftingPlan mine) {
            Future<ICraftingPlan> v = verifyReal;
            if (v == null || !v.isDone()) return;
            verifyReal = null;
            try {
                ICraftingPlan r = v.get();
                verified.increment();
                if (r == null || mine == null || !same(r, mine)) {
                    mismatches.increment();
                    disabled = true;
                    disabledWhy = "plan mismatch: shared=" + mine + " real=" + r;
                    Ae2Compat.LOG.error("[nestworld-compat-ae2] craftCalcDedupe DISABLED: {}", disabledWhy);
                }
            } catch (Exception e) {
                // a failed real calculation is not a mismatch of the shared plan
            }
        }

        @Override public boolean cancel(boolean b) { return own != null ? own.cancel(b) : false; }
        @Override public boolean isCancelled() { return own != null ? own.isCancelled() : first.isCancelled(); }

        @Override public boolean isDone() {
            decide();
            boolean done = own != null ? own.isDone() : first.isDone();
            if (done && own == null && verifyReal != null) verify(firstPlan());
            return done;
        }

        @Override public ICraftingPlan get() throws InterruptedException, ExecutionException {
            if (!first.isDone()) first.get();
            decide();
            ICraftingPlan p = own != null ? own.get() : first.get();
            if (own == null && verifyReal != null && verifyReal.isDone()) verify(p);
            return p;
        }

        @Override public ICraftingPlan get(long t, TimeUnit u) throws InterruptedException, ExecutionException, TimeoutException {
            if (!first.isDone()) first.get(t, u);
            decide();
            return own != null ? own.get(t, u) : first.get();
        }
    }

    static String status() {
        return "craftCalcDedupe{on=" + ON + " disabled=" + disabled + " calls=" + calls.sum() + " shared=" + shared.sum()
                + " sharedMissingPlan=" + sharedSimulation.sum() + " craftableFallback=" + craftableFallback.sum()
                + " verified=" + verified.sum() + " mismatches(must be 0)=" + mismatches.sum() + " why=" + disabledWhy + "} submitJob{head=" + submitHead.sum() + "}" + new java.util.TreeMap<>(SUBMIT_RESULTS);
    }
}
