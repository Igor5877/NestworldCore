package net.nestworld.compat.ae2.glue;

import appeng.api.config.Actionable;
import appeng.api.config.PowerMultiplier;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.stacks.KeyCounter;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

/**
 * 0.10.11 CRAFT-PATH: the crafting CPUs' provider loop ({@code executeCrafting} of AE2's {@code CraftingCpuLogic} and of
 * AdvancedAE's {@code AdvCraftingCPULogic} — byte-identical loops) made cheaper without changing what it does.
 * <ul>
 *   <li><b>CRAFT-BUDGET</b> ({@code -Dnestworld.compatAe2.craftBudget}, default ON; {@code craftBudgetAttempts}, default 16):
 *   per CPU, per task (pattern) and per tick at most N FAILED provider attempts (busy answer or refused push). On exhaustion
 *   the provider loop of that task ends between two completed attempts (the loop's {@code hasNext} answers false), so AE2's
 *   own code returns the extracted inputs ({@code reinjectPatternInputs}); the next tick continues where AE2's own
 *   round-robin provider cursor ({@code NetworkCraftingProviders.CraftingProviderList}'s shared cycle iterator) stands.
 *   Successful pushes are never charged; every task of every job gets its own budget every tick (no task / job / grid can
 *   use another's budget); task order (AE2's map order) is unchanged; nothing is carried across ticks except AE2's cursor.
 *   A provider that refused is asked again at the latest after ceil(providers / N) ticks (bounded re-check; there is no
 *   provider-side availability signal on Forge 1.20.1).</li>
 *   <li><b>BUSY-SKIP</b> ({@code craftBusySkip}, default ON): a provider that answered busy in this tick is not asked again
 *   in the same tick while its send list is provably unchanged (same list object, same structural modification count —
 *   {@link VersionedSendList}; only AE2's and AdvancedAE's pattern provider logics carry it). The version is read on the
 *   thread that runs the provider call (MAIN); never on the worker.</li>
 * </ul>
 * Counters: {@code nwcompatae2 gridcensus craftpath}.
 */
public final class CraftPath {
    private CraftPath() {}

    public static final boolean BUDGET = !"false".equals(System.getProperty("nestworld.compatAe2.craftBudget"));
    public static final int BUDGET_ATTEMPTS = Math.max(1, Integer.getInteger("nestworld.compatAe2.craftBudgetAttempts", 16));
    public static final boolean BUSY_SKIP = !"false".equals(System.getProperty("nestworld.compatAe2.craftBusySkip"));

    static final LongAdder execCalls = new LongAdder(), busyAsked = new LongAdder(), busyTrue = new LongAdder(), busySkips = new LongAdder(),
            pushAsked = new LongAdder(), pushOk = new LongAdder(), pushFailed = new LongAdder(), budgetStops = new LongAdder(),
            jobs = new LongAdder(), firstOkJobs = new LongAdder(), firstOkNanos = new LongAdder(), modulateCalls = new LongAdder();
    static volatile long firstOkMaxNanos;
    static final DoubleAdder energyCharged = new DoubleAdder();
    static volatile long resetNanos = System.nanoTime();

    // ------------------------------------------------------------------ per CPU logic state

    /** Held by each CPU logic (mixin field); used only by the thread running that CPU's tick. */
    public static final class CpuState {
        final boolean adv;
        final IdentityHashMap<Object, int[]> failures = new IdentityHashMap<>();   // task (pattern) -> failed attempts this tick
        final IdentityHashMap<Object, Long> busySeen = new IdentityHashMap<>(); // provider -> send-list version when busy
        ICraftingLink link;
        long jobSeenNanos;
        boolean firstOk;
        ProviderIter iter;                                                         // provider loop of the running task

        public CpuState(boolean adv) {
            this.adv = adv;
        }

        /** HEAD of tickCraftingLogic: a new tick for this CPU. */
        public void tick() {
            for (int[] f : failures.values()) f[0] = 0;
            busySeen.clear();
        }

        /** executeCrafting entry. */
        public void exec(IEnergyService es, ICraftingLink link) {
            execCalls.increment();
            this.iter = null;
            if (link != this.link) {
                this.link = link;
                failures.clear();
                busySeen.clear();
                firstOk = false;
                if (link != null) {
                    jobSeenNanos = System.nanoTime();
                    jobs.increment();
                }
            }
        }

        public void exit() {
            this.iter = null;
        }

        public void extracted(KeyCounter[] c) {
        }

        public Iterable<ICraftingProvider> providers(IPatternDetails details, Iterable<ICraftingProvider> under) {
            if (!BUDGET) {
                iter = null;
                return under;
            }
            int[] f = failures.computeIfAbsent(details, k -> new int[1]);
            ProviderIter it = new ProviderIter(this, details, under.iterator(), f);
            iter = it;
            return () -> it;
        }

        boolean busyCached(Object provider) {
            if (!BUSY_SKIP || !(provider instanceof BusyVersioned v)) return false;
            Long seen = busySeen.get(provider);
            if (seen == null) return false;
            long now = v.nw$busyVersion();
            return now >= 0 && seen == now;
        }

        void noteBusy(Object provider) {
            if (!BUSY_SKIP || !(provider instanceof BusyVersioned v)) return;
            long now = v.nw$busyVersion();
            if (now >= 0) busySeen.put(provider, now);
        }

        // ---- call-site hooks (both CPU mixins)

        /** isBusy call site. {@code op} = the rest of the wrapper chain (MAIN service on the worker). */
        public boolean isBusy(ICraftingProvider p, java.util.function.Supplier<Boolean> op) {
            ProviderIter it = iter;
            boolean b;
            if (BUSY_SKIP && Ae2Compat.onMainThread() && busyCached(p)) {
                busySkips.increment();                        // version read on MAIN, where the provider lives and is asked
                b = true;
            } else {
                busyAsked.increment();
                b = op.get();
                if (b && BUSY_SKIP && Ae2Compat.onMainThread()) noteBusy(p);
            }
            if (b) {
                busyTrue.increment();
                if (it != null) it.failed();
            }
            return b;
        }

        /** extractAEPower call sites (SIMULATE before the push, MODULATE after a success). */
        public double energy(double amt, Actionable mode, PowerMultiplier pm, java.util.function.Supplier<Double> op) {
            if (mode == Actionable.SIMULATE) return op.get();
            double d = op.get();
            modulateCalls.increment();
            energyCharged.add(d);
            return d;
        }

        /** pushPattern call site. */
        public boolean push(ICraftingProvider p, IPatternDetails details, KeyCounter[] in, java.util.function.Supplier<Boolean> op) {
            ProviderIter it = iter;
            pushAsked.increment();
            boolean ok = op.get();
            if (ok) {
                pushOk.increment();
                if (!firstOk && link != null) {
                    firstOk = true;
                    long d = System.nanoTime() - jobSeenNanos;
                    firstOkJobs.increment();
                    firstOkNanos.add(d);
                    if (d > firstOkMaxNanos) firstOkMaxNanos = d;
                }
            } else {
                pushFailed.increment();
                if (it != null) it.failed();
            }
            return ok;
        }
    }

    // ------------------------------------------------------------------ provider loop

    /**
     * The provider iterator AE2's loop runs over: AE2's own (round-robin) iterator, ended early when this task's failure
     * budget for the tick is used up.
     * Never kept beyond the loop (a new one per {@code getProviders} call).
     */
    static final class ProviderIter implements Iterator<ICraftingProvider> {
        final CpuState st;
        final IPatternDetails details;
        final Iterator<ICraftingProvider> under;
        final int[] fail;

        ProviderIter(CpuState st, IPatternDetails details, Iterator<ICraftingProvider> under, int[] fail) {
            this.st = st;
            this.details = details;
            this.under = under;
            this.fail = fail;
        }

        void failed() {
            fail[0]++;
        }

        @Override
        public boolean hasNext() {
            if (BUDGET && fail[0] >= BUDGET_ATTEMPTS) {
                if (under.hasNext()) budgetStops.increment();
                return false;
            }
            return under.hasNext();
        }

        @Override
        public ICraftingProvider next() {
            return under.next();
        }
    }

    // ------------------------------------------------------------------ report

    public static String reset() {
        for (LongAdder a : new LongAdder[] { execCalls, busyAsked, busyTrue, busySkips, pushAsked, pushOk, pushFailed, budgetStops, jobs,
                firstOkJobs, firstOkNanos, modulateCalls }) a.reset();
        energyCharged.reset();
        firstOkMaxNanos = 0;
        resetNanos = System.nanoTime();
        return "craftpath counters reset";
    }

    public static String status() {
        double secs = Math.max(1e-9, (System.nanoTime() - resetNanos) / 1e9);
        long ok = pushOk.sum();
        double e = energyCharged.sum();
        long fo = firstOkJobs.sum();
        return String.format("craftPath{budget=%s attempts=%d busySkip=%s energyFast=%s secs=%.1f execCalls=%d "
                        + "busyAsked=%d busyTrue=%d busySkips=%d pushAsked=%d pushOk=%d pushFailed=%d attempts/s=%.1f ok/s=%.2f budgetStops=%d "
                        + "energy{charged=%.3f modulateCalls=%d perOk=%s} jobs=%d firstOk{jobs=%d meanMs=%s maxMs=%.1f} kernel{fastNested=%d singleResolves=%d}}",
                BUDGET, BUDGET_ATTEMPTS, BUSY_SKIP, net.nestworld.compat.ae2.kernel.Ae2Kernel.FAST, secs, execCalls.sum(),
                busyAsked.sum(), busyTrue.sum(), busySkips.sum(), pushAsked.sum(), ok, pushFailed.sum(),
                (busyAsked.sum() + pushAsked.sum()) / secs, ok / secs, budgetStops.sum(), e, modulateCalls.sum(),
                ok > 0 ? String.format("%.6f", e / ok) : "-", jobs.sum(), fo, fo > 0 ? String.format("%.1f", firstOkNanos.sum() / 1e6 / fo) : "-",
                firstOkMaxNanos / 1e6, Ae2Compat.KERNEL.metrics.fastNested.sum(), Specs.singleResolves());
    }
}
