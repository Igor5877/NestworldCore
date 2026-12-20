package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGrid;
import appeng.me.Grid;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * 0.10.10 ADVCPU: the AdvancedAE (1.3.5/1.3.6) crafting CPU — {@code AdvCraftingCPULogic}, ticked from AdvancedAE's mixin
 * into {@code CraftingService.onServerEndTick}, i.e. inside the grid's server END phase (on the AE2 worker in models B/A).
 * Its provider calls ({@code isBusy}, {@code pushPattern}) are served on MAIN exactly like AE2's CPU
 * (AdvCraftingCpuMainServiceMixin); its MAIN-side writes (CPU menu cancel / listeners, {@code getActiveCPUs} kills,
 * cluster cancel / destroy) run under P(G) for non-owner callers (Adv*IngressGuardMixin → {@link GridWorker#craftGuard}).
 * No compile dependency on AdvancedAE: grids are resolved reflectively. Counters: real wrapper entries vs CPU calls
 * (a claimed route needs a non-zero real-execution counter) and the per-provider-class push census (measurement).
 */
public final class AdvCpu {
    private AdvCpu() {}

    public static final LongAdder execCalls = new LongAdder(), tickCalls = new LongAdder(), tickNanos = new LongAdder(),
            busyWrapped = new LongAdder(), pushWrapped = new LongAdder(), mainServicedBusy = new LongAdder(),
            mainServicedPush = new LongAdder(), refused = new LongAdder(), guardCalls = new LongAdder(), guardNoGrid = new LongAdder(),
            queueNanos = new LongAdder(), bodyNanos = new LongAdder(), replyNanos = new LongAdder(), servicedCalls = new LongAdder();
    /** provider class → {isBusy calls, isBusy true, push attempts, push ok, push nanos, isBusy nanos}. */
    static final Map<String, long[]> BY_PROVIDER = new ConcurrentHashMap<>();
    /** thread kind of executeCrafting entries: MAIN / worker / other. */
    static final Map<String, LongAdder> EXEC_THREAD = new ConcurrentHashMap<>();

    private static final Map<Class<?>, MethodHandle> GET_GRID = new ConcurrentHashMap<>();

    /** Grid of an AdvCraftingCPU / AdvCraftingCPUCluster ({@code getGrid()}) or of an AdvCraftingCPULogic (its {@code cpu}). */
    public static Grid gridOf(Object o) {
        try {
            Object target = o;
            if (o.getClass().getName().equals(MixinProof.ADV_CPU)) {
                var f = o.getClass().getDeclaredField("cpu");
                f.setAccessible(true);
                target = f.get(o);
            }
            if (target == null) return null;
            MethodHandle mh = GET_GRID.computeIfAbsent(target.getClass(), c -> {
                try {
                    return MethodHandles.publicLookup().findVirtual(c, "getGrid", MethodType.methodType(IGrid.class))
                            .asType(MethodType.methodType(IGrid.class, Object.class));
                } catch (ReflectiveOperationException e) { return null; }
            });
            if (mh == null) return null;
            return (IGrid) mh.invokeExact(target) instanceof Grid g ? g : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** MAIN-side Adv CPU write: under P(G) for non-owner callers; a grid that cannot be resolved runs as before (counted). */
    public static <T> T guard(Object self, Supplier<T> call) {
        guardCalls.increment();
        Grid g = gridOf(self);
        if (g == null) { guardNoGrid.increment(); return call.get(); }
        return GridWorker.craftGuard(g, call);
    }

    public static void execEntered() {
        execCalls.increment();
        String k = GridWorker.isWorkerThread() ? "worker" : Ae2Compat.onMainThread() ? "MAIN" : Thread.currentThread().getName().contains("Region") ? "region" : "other";
        EXEC_THREAD.computeIfAbsent(k, x -> new LongAdder()).increment();
    }

    static long[] row(Object provider) {
        return BY_PROVIDER.computeIfAbsent(provider == null ? "null" : provider.getClass().getName(), k -> new long[6]);
    }

    public static void census(Object provider, boolean push, boolean result, long nanos) {
        long[] r = row(provider);
        synchronized (r) {
            if (push) { r[2]++; if (result) r[3]++; r[4] += nanos; }
            else { r[0]++; if (result) r[1]++; r[5] += nanos; }
        }
    }

    /** Synchronous MAIN service of one provider call with queue / body / reply timing (worker only; elsewhere direct). */
    public static <T> T serviced(String key, Supplier<T> body) {
        if (!GridWorker.isWorkerThread()) return body.get();
        long t0 = System.nanoTime();
        long[] t = new long[2];
        T r = MainService.call(key, () -> {
            t[0] = System.nanoTime();
            try { return body.get(); } finally { t[1] = System.nanoTime(); }
        });
        long t3 = System.nanoTime();
        servicedCalls.increment();
        queueNanos.add(t[0] - t0);
        bodyNanos.add(t[1] - t[0]);
        replyNanos.add(t3 - t[1]);
        return r;
    }

    public static String status() {
        StringBuilder sb = new StringBuilder("advCpu{coverage=" + (MixinProof.advCpuCoverage() == null ? "ACTIVE" : MixinProof.advCpuCoverage())
                + " execCalls=" + execCalls.sum() + " byThread=" + EXEC_THREAD + " tickCalls=" + tickCalls.sum() + " tickMs=" + tickNanos.sum() / 1_000_000
                + " wrapped{isBusy=" + busyWrapped.sum() + " push=" + pushWrapped.sum() + "} mainServiced{isBusy=" + mainServicedBusy.sum()
                + " push=" + mainServicedPush.sum() + " calls=" + servicedCalls.sum() + " queueMs=" + queueNanos.sum() / 1_000_000 + " bodyMs="
                + bodyNanos.sum() / 1_000_000 + " replyMs=" + replyNanos.sum() / 1_000_000 + "} refusedBeforeCall=" + refused.sum()
                + " guard{calls=" + guardCalls.sum() + " noGrid=" + guardNoGrid.sum() + "}}");
        BY_PROVIDER.forEach((k, r) -> {
            synchronized (r) {
                sb.append("\n  provider ").append(k).append(" isBusy=").append(r[0]).append(" (true ").append(r[1]).append(", ")
                        .append(r[5] / 1_000_000).append(" ms) push attempts=").append(r[2]).append(" ok=").append(r[3]).append(" pushMs=")
                        .append(r[4] / 1_000_000).append(r[3] > 0 ? String.format(" ms/ok=%.4f", r[4] / 1e6 / r[3]) : "");
            }
        });
        return sb.toString();
    }
}
