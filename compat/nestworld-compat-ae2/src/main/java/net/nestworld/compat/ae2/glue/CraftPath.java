package net.nestworld.compat.ae2.glue;

import appeng.api.config.Actionable;
import appeng.api.config.PowerMultiplier;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.execution.CraftingCpuHelper;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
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
 *   <li><b>MAIN-BATCH</b> ({@code craftMainBatch}, default ON; model A only): on the AE2 worker, consecutive attempts of one
 *   task are run on MAIN as ONE synchronous call — the same provider calls in the same order, stopping at the first
 *   success, at the budget or at a provider class that is not audited. The worker reads the energy (SIMULATE, side-effect
 *   free) and the pattern power (on the not yet pushed inputs) once BEFORE the batch — vanilla reads it before every push, and nothing but a successful push (always the last
 *   call of a batch) changes it — and AE2's loop is then replayed from the recorded answers (no second call).</li>
 * </ul>
 * Counters: {@code nwcompatae2 gridcensus craftpath}.
 */
public final class CraftPath {
    private CraftPath() {}

    public static final boolean BUDGET = !"false".equals(System.getProperty("nestworld.compatAe2.craftBudget"));
    public static final int BUDGET_ATTEMPTS = Math.max(1, Integer.getInteger("nestworld.compatAe2.craftBudgetAttempts", 16));
    public static final boolean BUSY_SKIP = !"false".equals(System.getProperty("nestworld.compatAe2.craftBusySkip"));
    public static final boolean BATCH = !"false".equals(System.getProperty("nestworld.compatAe2.craftMainBatch"));

    static final LongAdder execCalls = new LongAdder(), busyAsked = new LongAdder(), busyTrue = new LongAdder(), busySkips = new LongAdder(),
            pushAsked = new LongAdder(), pushOk = new LongAdder(), pushFailed = new LongAdder(), budgetStops = new LongAdder(),
            batches = new LongAdder(), batchProviders = new LongAdder(), batchRefused = new LongAdder(), batchEnergyShort = new LongAdder(),
            replayedBusy = new LongAdder(), replayedPush = new LongAdder(), replayedSim = new LongAdder(), replayedPower = new LongAdder(), unauditedInBatch = new LongAdder(),
            jobs = new LongAdder(), firstOkJobs = new LongAdder(), firstOkNanos = new LongAdder(), modulateCalls = new LongAdder();
    static volatile long firstOkMaxNanos;
    static final DoubleAdder energyCharged = new DoubleAdder();
    static volatile long resetNanos = System.nanoTime();

    /** Audited provider classes for MAIN-BATCH: a failed {@code pushPattern} has no side effect, {@code isBusy} is a pure read. */
    static boolean batchable(Object p) {
        String n = p.getClass().getName();
        return n.equals("appeng.helpers.patternprovider.PatternProviderLogic")
                || n.equals("net.pedroksl.advanced_ae.common.logic.AdvPatternProviderLogic");
    }

    // ------------------------------------------------------------------ per CPU logic state

    /** Held by each CPU logic (mixin field); used only by the thread running that CPU's tick. */
    public static final class CpuState {
        final boolean adv;
        final IdentityHashMap<Object, int[]> failures = new IdentityHashMap<>();   // task (pattern) -> failed attempts this tick
        final IdentityHashMap<Object, Long> busySeen = new IdentityHashMap<>(); // provider -> send-list version when busy
        ICraftingLink link;
        long jobSeenNanos;
        boolean firstOk;
        IEnergyService es;
        KeyCounter[] container;                                                    // last extracted inputs of the running loop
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
            this.es = es;
            this.iter = null;
            this.container = null;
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
            this.container = null;
            this.es = null;
        }

        public void extracted(KeyCounter[] c) {
            this.container = c;
        }

        public Iterable<ICraftingProvider> providers(IPatternDetails details, Iterable<ICraftingProvider> under) {
            if (!BUDGET && !(BATCH && GridWorker.isWorkerThread())) {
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
            Rec r = it != null ? it.current : null;
            boolean b;
            if (r != null && r.provider == p && r.asked) {
                replayedBusy.increment();
                if (r.busyEx != null) throw sneaky(r.busyEx);
                b = r.busy;
            } else if (r != null && r.provider == p && r.energyShort) {
                return false;                                  // not asked: the loop breaks at its energy check (see batch())
            } else if (BUSY_SKIP && Ae2Compat.onMainThread() && busyCached(p)) {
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
            if (mode == Actionable.SIMULATE) {
                ProviderIter it = iter;
                Rec r = it != null ? it.current : null;
                if (r != null && r.simKnown) {
                    replayedSim.increment();
                    return r.sim;
                }
                return op.get();
            }
            double d = op.get();
            modulateCalls.increment();
            energyCharged.add(d);
            return d;
        }

        /**
         * calculatePatternPower call site. A replayed provider was already pushed on MAIN, and a crafting machine (molecular
         * assembler) may have drained the input KeyCounters: the power AE2 computes now must be the one of the inputs BEFORE
         * the push (computed once before the batch, on the same container) — otherwise the MODULATE charge after a replayed
         * success would be taken on the drained container (rig finding A11-1S/-2S, Cube Warper: energy per craft 0.11 vs 4.6).
         */
        public double power(java.util.function.Supplier<Double> op) {
            ProviderIter it = iter;
            Rec r = it != null ? it.current : null;
            if (r != null && r.powerKnown) {
                replayedPower.increment();
                return r.power;
            }
            return op.get();
        }

        /** pushPattern call site. */
        public boolean push(ICraftingProvider p, IPatternDetails details, KeyCounter[] in, java.util.function.Supplier<Boolean> op) {
            ProviderIter it = iter;
            Rec r = it != null ? it.current : null;
            boolean ok;
            if (r != null && r.provider == p && r.pushKnown) {
                replayedPush.increment();
                if (r.pushEx != null) throw sneaky(r.pushEx);
                ok = r.pushed;
                if (ok) Census.replayed(adv, p, r);
            } else {
                pushAsked.increment();
                ok = op.get();
            }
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

    /** One provider of a MAIN batch: the recorded answers AE2's loop replays. */
    static final class Rec {
        final ICraftingProvider provider;
        boolean asked, busy, pushKnown, pushed, simKnown, energyShort, powerKnown;
        double sim, power;
        Throwable busyEx, pushEx;
        long units;
        Map<AEKey, Long> keys;

        Rec(ICraftingProvider provider) {
            this.provider = provider;
        }
    }

    /**
     * The provider iterator AE2's loop runs over: AE2's own (round-robin) iterator, ended early when this task's failure
     * budget for the tick is used up; on the worker (MAIN-BATCH) it pulls providers in batches answered on MAIN.
     * Never kept beyond the loop (a new one per {@code getProviders} call).
     */
    static final class ProviderIter implements Iterator<ICraftingProvider> {
        final CpuState st;
        final IPatternDetails details;
        final Iterator<ICraftingProvider> under;
        final int[] fail;
        final ArrayDeque<Rec> replay = new ArrayDeque<>();
        Rec current;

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
            if (!replay.isEmpty()) return true;
            if (BUDGET && fail[0] >= BUDGET_ATTEMPTS) {
                if (under.hasNext()) budgetStops.increment();
                return false;
            }
            if (BATCH && GridWorker.isWorkerThread() && st.container != null && st.es != null) {
                if (!under.hasNext()) return false;
                if (batch()) return true;
            }
            return under.hasNext();
        }

        @Override
        public ICraftingProvider next() {
            Rec r = replay.poll();
            current = r;
            return r != null ? r.provider : under.next();
        }

        /** MAIN-BATCH (worker): fills {@link #replay}; false ⇒ the plain per-call path for this step. */
        private boolean batch() {
            KeyCounter[] container = st.container;
            double power = CraftingCpuHelper.calculatePatternPower(container);
            double sim = st.es.extractAEPower(power, Actionable.SIMULATE, PowerMultiplier.CONFIG);
            if (sim < power - 0.01) {
                // AE2's loop would break at its first non-busy provider: let it reach that check once, nothing is pushed
                Rec r = new Rec(under.next());
                r.energyShort = true;
                r.simKnown = true;
                r.sim = sim;
                r.powerKnown = true;
                r.power = power;
                replay.add(r);
                batchEnergyShort.increment();
                return true;
            }
            int limit = BUDGET ? BUDGET_ATTEMPTS - fail[0] : Integer.MAX_VALUE;
            boolean census = Census.on(st.adv);
            ArrayDeque<Rec> out = new ArrayDeque<>();
            try {
                MainService.call("craftpath batch", () -> {
                    int fails = 0;
                    while (fails < limit && under.hasNext()) {
                        ICraftingProvider p = under.next();
                        Rec r = new Rec(p);
                        out.add(r);
                        if (!batchable(p)) {                      // not audited: AE2's loop asks it through the normal path
                            unauditedInBatch.increment();
                            break;
                        }
                        r.simKnown = true;
                        r.sim = sim;
                        r.powerKnown = true;
                        r.power = power;
                        r.asked = true;
                        try {
                            if (st.busyCached(p)) {
                                busySkips.increment();
                                r.busy = true;
                            } else {
                                busyAsked.increment();
                                r.busy = p.isBusy();
                                if (r.busy) st.noteBusy(p);
                            }
                        } catch (Throwable t) {
                            r.busyEx = t;
                            break;
                        }
                        if (r.busy) {
                            fails++;
                            continue;
                        }
                        r.pushKnown = true;
                        if (census) Census.snapshot(r, container);
                        try {
                            pushAsked.increment();
                            r.pushed = p.pushPattern(details, container);
                        } catch (Throwable t) {
                            r.pushEx = t;
                            break;
                        }
                        if (r.pushed) break;
                        fails++;
                    }
                    return null;
                });
            } catch (MainService.Refused refused) {
                batchRefused.increment();
                // nothing was called on MAIN (refusal happens before the body); providers already pulled are asked normally
                for (Rec r : out) {
                    Rec plain = new Rec(r.provider);
                    replay.add(plain);
                }
                return !replay.isEmpty();
            }
            batches.increment();
            batchProviders.add(out.size());
            replay.addAll(out);
            return !replay.isEmpty();
        }
    }

    // ------------------------------------------------------------------ rig census for replayed pushes

    /** The rig push census (CraftPushCensusMixin / AdvCraftPushCensusMixin) is bypassed by a replayed push: book it here. */
    static final class Census {
        static boolean on(boolean adv) {
            return adv ? MixinProof.APPLIED.containsKey("AdvCraftPushCensusMixin") : MixinProof.APPLIED.containsKey("CraftPushCensusMixin");
        }

        static void snapshot(Rec r, KeyCounter[] inputs) {
            Map<AEKey, Long> snap = new java.util.HashMap<>();
            long units = 0;
            for (KeyCounter kc : inputs) if (kc != null) for (var e : kc) { units += e.getLongValue(); snap.merge(e.getKey(), e.getLongValue(), Long::sum); }
            r.units = units;
            r.keys = snap;
        }

        static void replayed(boolean adv, Object provider, Rec r) {
            if (r.keys == null) return;                       // census not applied
            IfaceLedger.craftPush(r.units);
            CraftLedger.pushedUnits(r.units);
            if (adv) {
                CraftLedger.pushedKeys(r.keys, "adv");
                AdvCpu.census(provider, true, true, 0);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException sneaky(Throwable t) throws E {
        throw (E) t;
    }

    // ------------------------------------------------------------------ report

    public static String reset() {
        for (LongAdder a : new LongAdder[] { execCalls, busyAsked, busyTrue, busySkips, pushAsked, pushOk, pushFailed, budgetStops, batches,
                batchProviders, batchRefused, batchEnergyShort, replayedBusy, replayedPush, replayedSim, replayedPower, unauditedInBatch, jobs, firstOkJobs,
                firstOkNanos, modulateCalls }) a.reset();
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
        return String.format("craftPath{budget=%s attempts=%d busySkip=%s mainBatch=%s energyFast=%s secs=%.1f execCalls=%d "
                        + "busyAsked=%d busyTrue=%d busySkips=%d pushAsked=%d pushOk=%d pushFailed=%d attempts/s=%.1f ok/s=%.2f budgetStops=%d "
                        + "batches=%d batchProviders=%d batchRefused=%d batchEnergyShort=%d unauditedInBatch=%d replayed{busy=%d push=%d sim=%d power=%d} "
                        + "energy{charged=%.3f modulateCalls=%d perOk=%s} jobs=%d firstOk{jobs=%d meanMs=%s maxMs=%.1f} kernel{fastNested=%d singleResolves=%d}}",
                BUDGET, BUDGET_ATTEMPTS, BUSY_SKIP, BATCH, net.nestworld.compat.ae2.kernel.Ae2Kernel.FAST, secs, execCalls.sum(),
                busyAsked.sum(), busyTrue.sum(), busySkips.sum(), pushAsked.sum(), ok, pushFailed.sum(),
                (busyAsked.sum() + pushAsked.sum()) / secs, ok / secs, budgetStops.sum(), batches.sum(), batchProviders.sum(), batchRefused.sum(),
                batchEnergyShort.sum(), unauditedInBatch.sum(), replayedBusy.sum(), replayedPush.sum(), replayedSim.sum(), replayedPower.sum(), e, modulateCalls.sum(),
                ok > 0 ? String.format("%.6f", e / ok) : "-", jobs.sum(), fo, fo > 0 ? String.format("%.1f", firstOkNanos.sum() / 1e6 / fo) : "-",
                firstOkMaxNanos / 1e6, Ae2Compat.KERNEL.metrics.fastNested.sum(), Specs.singleResolves());
    }
}
