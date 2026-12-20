package net.nestworld.compat.ae2.glue;

import appeng.api.stacks.KeyCounter;
import appeng.me.Grid;
import java.util.concurrent.atomic.LongAdder;

/**
 * AE2-CUBEWARPER-PERF-001 item 2 (TERMINAL-SNAPSHOT, model A only; OPT-IN
 * {@code -Dnestworld.compatAe2.terminalSnapshot=true}, default off). An open ME terminal lists the whole network on MAIN at every
 * broadcast ({@code MEStorageMenu.broadcastChanges} → {@code NetworkStorage.getAvailableStacks}); with MAIN-READ-SNAPSHOT
 * that listing waits for the worker's running phase of the grid (P(G)). Now the worker publishes the listing at the end
 * of the grid's last phase of each tick (server END) while a terminal of the grid was listed in the last ticks, and a
 * terminal broadcast copies the published listing instead of waiting — when, and only when, that listing was computed
 * AFTER the same menu's previous broadcast started.
 *
 * <p>Bound (what the player sees): a change that stock AE2 would show at broadcast B_i is shown at B_i or B_{i+1}: a change
 * before B_i started is inside every listing computed after B_i started, which is the condition for serving one at
 * B_{i+1}; otherwise B_{i+1} lists live as before. Broadcasts run once per tick ⇒ at most one tick later. A menu's first
 * broadcast always lists live. Display only: every transfer still goes through NetworkStorage insert / extract under
 * P(G) and moves what is really there.
 */
public final class TerminalSnapshot {
    private TerminalSnapshot() {}

    /** Opt-in (default OFF): no measurable gain on the Cube Warper test base (AE2-CUBEWARPER-MODEL-A §10). */
    public static final boolean ON = GridWorker.ENABLED && GridWorker.OWNERSHIP
            && Boolean.getBoolean("nestworld.compatAe2.terminalSnapshot");
    /** A grid keeps publishing while a terminal listed it within this many ticks. */
    static final int DEMAND_TICKS = 3;

    private record Snap(KeyCounter stacks, long startNanos, int tick) {}

    static final LongAdder published = new LongAdder(), publishNanos = new LongAdder(), served = new LongAdder(),
            live = new LongAdder(), liveFirst = new LongAdder(), liveStale = new LongAdder(), liveNoSnapshot = new LongAdder();

    /** MAIN: the broadcasting menu's "start of my previous listing" slot (outermost NetworkStorage listing only). */
    private static final ThreadLocal<long[]> MENU = new ThreadLocal<>();

    public static long[] enterMenu(long[] slot) {
        long[] prev = MENU.get();
        MENU.set(slot);
        return prev;
    }

    public static void exitMenu(long[] prev) {
        MENU.set(prev);
    }

    /** NetworkStorage listing wrapper: take the menu context (only the outermost listing of a broadcast uses it). */
    public static long[] takeMenu() {
        long[] s = MENU.get();
        if (s != null) MENU.set(null);
        return s;
    }

    public static void restoreMenu(long[] slot) {
        if (slot != null) MENU.set(slot);
    }

    /** MAIN, a terminal broadcast's listing of grid {@code g}: true ⇒ {@code out} filled from the published snapshot. */
    public static boolean serve(Grid g, KeyCounter out, long[] slot) {
        if (!ON || g == null || slot == null || !Ae2Compat.onMainThread()) return false;
        var srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (srv != null) ((NwGrid) g).nw$listDemandTick(srv.getTickCount());
        long now = System.nanoTime();
        long prev = slot[0];
        slot[0] = now;
        if (prev == 0) { live.increment(); liveFirst.increment(); return false; }
        Snap s = (Snap) ((NwGrid) g).nw$listSnapshot();
        if (s == null) { live.increment(); liveNoSnapshot.increment(); return false; }
        if (s.startNanos - prev <= 0) { live.increment(); liveStale.increment(); return false; }
        out.addAll(s.stacks);
        served.increment();
        return true;
    }

    /** Worker, end of the grid's server END phase (P(G) held): publish the listing if a terminal wants it. */
    public static void publish(Grid g) {
        if (!ON || g == null) return;
        var srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (srv == null) return;
        int tick = srv.getTickCount();
        NwGrid n = (NwGrid) g;
        int demand = n.nw$listDemandTick();   // Integer.MIN_VALUE = never listed (no int overflow in the comparison)
        if (demand == Integer.MIN_VALUE || (long) tick - demand > DEMAND_TICKS) {
            if (n.nw$listSnapshot() != null) n.nw$listSnapshot(null);
            return;
        }
        long t0 = System.nanoTime();
        KeyCounter kc = new KeyCounter();
        g.getStorageService().getInventory().getAvailableStacks(kc);   // owner thread under P(G): the live listing
        n.nw$listSnapshot(new Snap(kc, t0, tick));
        published.increment();
        publishNanos.add(System.nanoTime() - t0);
    }

    static String status() {
        long p = published.sum();
        return "terminalSnapshot{on=" + ON + " published=" + p + " publishUs/each=" + (p == 0 ? "-" : publishNanos.sum() / p / 1000)
                + " served=" + served.sum() + " live=" + live.sum() + " (first=" + liveFirst.sum() + " stale=" + liveStale.sum()
                + " none=" + liveNoSnapshot.sum() + ")}";
    }
}
