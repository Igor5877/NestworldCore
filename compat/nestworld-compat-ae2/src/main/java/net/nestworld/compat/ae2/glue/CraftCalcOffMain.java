package net.nestworld.compat.ae2.glue;

import appeng.api.networking.crafting.ICraftingPlan;
import appeng.me.Grid;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import net.minecraftforge.server.ServerLifecycleHooks;

/**
 * AE2-UNPIN-001 CRAFT-CALC-OFF-MAIN (flag {@code craftCalcOffMain}, model A only): a crafting calculation requested by a
 * device tick that MAIN runs for a worker-owned grid ({@link AsyncMainDevices}) is started by the grid's worker instead
 * of MAIN — the expensive part of the start is the full network snapshot (NetworkCraftingSimulationState). The requester
 * receives a future that is "not done" until the worker has started AE2's own calculation and that calculation finished
 * (AE2 calculations are asynchronous anyway; the start moves by at most a tick). If the worker has not started it after
 * {@link #FALLBACK_TICKS}, the next poll from a grid-owning context starts it inline (never lost).
 */
public final class CraftCalcOffMain {
    private CraftCalcOffMain() {}

    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.craftCalcOffMain");
    static final int FALLBACK_TICKS = 3;
    static final LongAdder deferred = new LongAdder(), startedOnWorker = new LongAdder(), fallbackInline = new LongAdder(),
            submitRefused = new LongAdder();

    /** MAIN inside an async device tick of {@code grid}: hand the start to the worker; null ⇒ caller starts inline. */
    public static Future<ICraftingPlan> defer(Grid grid, Supplier<Future<ICraftingPlan>> start) {
        Deferred d = new Deferred(start);
        Runnable body = () -> GridPhaseGate.phase(grid, false, () -> { d.startHere(true); return null; });
        if (!GridWorker.submit(grid, body)) {
            submitRefused.increment();
            return null;
        }
        deferred.increment();
        return d;
    }

    private static int now() {
        var s = ServerLifecycleHooks.getCurrentServer();
        return s == null ? 0 : s.getTickCount();
    }

    private static final class Deferred implements Future<ICraftingPlan> {
        private final Supplier<Future<ICraftingPlan>> start;
        private final int enqTick = now();
        private volatile Future<ICraftingPlan> inner;
        private volatile boolean cancelled;

        Deferred(Supplier<Future<ICraftingPlan>> start) { this.start = start; }

        synchronized void startHere(boolean worker) {
            if (inner != null || cancelled) return;
            inner = start.get();
            (worker ? startedOnWorker : fallbackInline).increment();
        }

        /** Requester poll (grid context: MAIN device tick or worker). Late start ⇒ inline fallback. */
        @Override public boolean isDone() {
            Future<ICraftingPlan> f = inner;
            if (f == null) {
                if (cancelled) return true;
                if (now() - enqTick < FALLBACK_TICKS) return false;
                startHere(false);
                f = inner;
            }
            return f != null && f.isDone();
        }

        @Override public boolean cancel(boolean b) {
            synchronized (this) {
                if (inner == null) { cancelled = true; return true; }
            }
            return inner.cancel(b);
        }

        @Override public boolean isCancelled() { return inner != null ? inner.isCancelled() : cancelled; }

        @Override public ICraftingPlan get() throws InterruptedException, ExecutionException {
            if (inner == null) startHere(false);
            if (inner == null) throw new java.util.concurrent.CancellationException();
            return inner.get();
        }

        @Override public ICraftingPlan get(long t, TimeUnit u) throws InterruptedException, ExecutionException, TimeoutException {
            if (inner == null) startHere(false);
            if (inner == null) throw new java.util.concurrent.CancellationException();
            return inner.get(t, u);
        }
    }

    static String status() {
        return "craftCalcOffMain{on=" + ON + " deferred=" + deferred.sum() + " startedOnWorker=" + startedOnWorker.sum()
                + " fallbackInline=" + fallbackInline.sum() + " submitRefused=" + submitRefused.sum() + "}";
    }
}
