package net.nestworld.region;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * PLAYER-TICK-MENU-SPLIT-001 (docs/PLAYER-TICK-MENU-SPLIT-001.md): when the Phase 11 #31.3 experiment routes a
 * player's {@code level.tickNonPassenger(player)} onto a region thread, the player's open menu must not be ticked
 * there (a mod menu such as a storage terminal reads mod state whose owner may be MAIN).
 *
 * <p>Mechanics (flag {@code -Dnestworld.playerTickMenuOnMain}, default true):
 * <ol>
 *   <li>MAIN, right before it buckets a routed player for the region round, runs that player's menu unit
 *       ({@link ServerPlayer#nestworldTickContainerMenu()}: broadcastChanges + stillValid/closeContainer) —
 *       the same place in the player's tick where vanilla runs it (start of ServerPlayer.tick).</li>
 *   <li>The routed Runnable marks its thread ({@link #enterRouted}/{@link #exitRouted}); inside, the vanilla
 *       call site in ServerPlayer.tick asks {@link #skipInRoutedTick} and skips the unit MAIN already ran.</li>
 *   <li>Any other {@code AbstractContainerMenu.broadcastChanges()} reached on a marked thread (e.g. advancement
 *       rewards granted from CriteriaTriggers.TICK inside ServerPlayer.tick) is queued ({@link #deferBroadcast})
 *       and run by MAIN right after the player-tick round ({@link #drainOnMain}).</li>
 * </ol>
 * Players not routed by the experiment never see a marker: {@link #skipInRoutedTick} and {@link #deferBroadcast}
 * return false after one ThreadLocal read, so their behaviour is unchanged.
 *
 * <p>MENU-PIN-AFFINITY-001 (docs/MENU-PIN-AFFINITY-001.md, flag {@code -Dnestworld.menuPinAffinity}, default true)
 * extends this to every player tick that runs off the main thread, for menus pinned to MAIN ({@link MenuPinAffinity}):
 * a passenger player is ticked by its vehicle (on the vehicle owner's region thread) — MAIN runs its pinned menu's unit
 * in step 3b ({@link #preRunPassengerOnMain}) and the call site skips it ({@link #skipInRoutedTick}, which despite its
 * name now decides for every player tick); with the split flag off, a routed player's pinned menu still goes to MAIN;
 * any other {@code broadcastChanges()} of a pinned menu reached off the main thread is queued for MAIN.
 */
public final class NestworldPlayerMenuDeferral {
    private static final Logger LOGGER = LogManager.getLogger("NestWorld/PlayerMenuDeferral");

    public static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("nestworld.playerTickMenuOnMain", "true"));

    private static final ThreadLocal<Object> ROUTED = new ThreadLocal<>();
    private static final ConcurrentLinkedQueue<AbstractContainerMenu> PENDING_BROADCASTS = new ConcurrentLinkedQueue<>();

    // Counters (read by /nestworld playertickexperiment status).
    static final LongAdder PRE_RUN_ON_MAIN = new LongAdder();
    static final LongAdder SKIPPED_IN_ROUTED_TICK = new LongAdder();
    static final LongAdder RAN_OFF_MAIN = new LongAdder();          // flag false: unit ran on the routed thread
    static final LongAdder BROADCASTS_DEFERRED = new LongAdder();
    static final LongAdder BROADCASTS_DRAINED = new LongAdder();
    static final LongAdder BROADCASTS_OFF_MAIN = new LongAdder();   // flag false: extra broadcast on routed thread
    static final Map<String, LongAdder> PRE_RUN_BY_CLASS = new ConcurrentHashMap<>();
    static final Map<String, LongAdder> OFF_MAIN_BY_CLASS = new ConcurrentHashMap<>();
    static final Map<String, LongAdder> DEFERRED_BROADCAST_BY_CLASS = new ConcurrentHashMap<>();
    static volatile String lastPreRunThread = "-", lastRoutedTickThread = "-", lastOffMainThread = "-",
            lastDrainThread = "-";

    private NestworldPlayerMenuDeferral() {}

    private static void count(Map<String, LongAdder> m, Object o) {
        if (m.size() < 512 || m.containsKey(o.getClass().getName())) {
            m.computeIfAbsent(o.getClass().getName(), k -> new LongAdder()).increment();
        }
    }

    /**
     * MAIN, before the routed player's tick is bucketed: run the menu unit here. Flag on: every menu. Flag off:
     * only a menu pinned to MAIN (MENU-PIN-AFFINITY-001); the routed call site then skips it by the tick stamp.
     */
    public static void preRunOnMain(ServerPlayer player) {
        mainThread = Thread.currentThread();
        AbstractContainerMenu menu = player.containerMenu;
        if (!ENABLED) {
            String owner = MenuPinAffinity.ENABLED ? MenuPinAffinity.pinnedOwner(menu, player) : null;
            if (owner != null) runPinnedUnitOnMain(player, owner);
            return;
        }
        player.nestworldTickContainerMenu();
        PRE_RUN_ON_MAIN.increment();
        count(PRE_RUN_BY_CLASS, menu);
        lastPreRunThread = Thread.currentThread().getName();
    }

    // ---- MENU-PIN-AFFINITY-001 ------------------------------------------------------------------------------------

    /** Server thread, captured on MAIN (step 3b); null before the first tick (then nothing is deferred). */
    private static volatile Thread mainThread;
    /** Player UUID → server tick in which MAIN ran that player's pinned menu unit (pre-run). */
    private static final Map<java.util.UUID, Integer> MAIN_UNIT_TICK = new ConcurrentHashMap<>();

    private static boolean ranOnMainThisTick(ServerPlayer p) {
        Integer t = MAIN_UNIT_TICK.get(p.getUUID());
        return t != null && t == p.server.getTickCount();
    }

    private static void runPinnedUnitOnMain(ServerPlayer player, String owner) {
        player.nestworldTickContainerMenu();
        MAIN_UNIT_TICK.put(player.getUUID(), player.server.getTickCount());
        MenuPinAffinity.count(MenuPinAffinity.UNITS_ON_MAIN, owner);
        MenuPinAffinity.lastMainUnitThread = Thread.currentThread().getName();
    }

    /**
     * MAIN, step 3b, for a player that is a passenger (its tick is run by the root vehicle's tick — on the vehicle
     * owner's region thread unless the vehicle is pinned): when its open menu is pinned to MAIN, MAIN runs the menu
     * unit here, once per server tick, before the region round; the call site in the passenger's tick then skips it.
     * Not run when vanilla would not tick the passenger this tick (removed, other level, vehicle not entity-ticking).
     */
    public static void preRunPassengerOnMain(ServerLevel level, ServerPlayer player) {
        mainThread = Thread.currentThread();
        if (!MenuPinAffinity.ENABLED) return;
        if (player.isRemoved() || player.level() != level || !player.isPassenger()) return;
        Entity root = player.getRootVehicle();
        if (root == player || root.isRemoved() || !level.isPositionEntityTicking(root.blockPosition())) return;
        String owner = MenuPinAffinity.pinnedOwner(player.containerMenu, player);
        if (owner == null) return;
        runPinnedUnitOnMain(player, owner);
    }

    /**
     * Call site, not a routed-self tick (or routed with the split flag off). True = the vanilla call must not run the
     * unit: off MAIN with the flag on, a pinned menu is left to MAIN, an unpinned one is run here on the decided
     * instance ({@link #runUnitOnDecidedMenu}). False = vanilla call runs it (MAIN, or kill switch off).
     */
    private static boolean affinitySkip(ServerPlayer self) {
        if (self.server.isSameThread()) {
            // a passenger whose vehicle ticks on MAIN after MAIN already ran the unit this tick
            if (MenuPinAffinity.ENABLED && self.isPassenger() && ranOnMainThisTick(self)) {
                MenuPinAffinity.MAIN_DUPLICATE_SKIPS.increment();
                return true;
            }
            return false;
        }
        AbstractContainerMenu menu = self.containerMenu;
        String owner = MenuPinAffinity.pinnedOwner(menu, self);
        String thread = Thread.currentThread().getName();
        if (!MenuPinAffinity.ENABLED) {
            if (owner != null) {
                MenuPinAffinity.count(MenuPinAffinity.PINNED_OFF_MAIN, owner);
                MenuPinAffinity.lastPinnedOffMainThread = thread;
            } else if (menu != null) {
                MenuPinAffinity.count(MenuPinAffinity.UNPINNED_OFF_MAIN, menu.getClass().getName());
                MenuPinAffinity.lastUnpinnedOffMainThread = thread;
            }
            return false;
        }
        if (owner != null || ranOnMainThisTick(self)) {
            MenuPinAffinity.count(MenuPinAffinity.REGION_SKIPS, owner != null ? owner : "(ran on MAIN this tick)");
            MenuPinAffinity.lastRegionSkipThread = thread;
            return true;
        }
        if (menu == null) return false;
        {
            MenuPinAffinity.count(MenuPinAffinity.UNPINNED_OFF_MAIN, menu.getClass().getName());
            MenuPinAffinity.lastUnpinnedOffMainThread = thread;
            // Run the unit HERE on the very instance the decision was made for: the vanilla call would re-read
            // containerMenu, and MAIN may have just opened a pinned menu (openScreen → containerMenu = menu → Open
            // event → addSlotListener → broadcastChanges on MAIN) — that menu must never be broadcast here.
            runUnitOnDecidedMenu(self, menu);
        }
        return true;
    }

    /**
     * The vanilla menu unit ({@code ServerPlayer.nestworldTickContainerMenu}) applied to {@code menu}, the instance
     * the off-main decision was made for. Identical to vanilla while {@code containerMenu} is unchanged; if MAIN replaced
     * the menu meanwhile, the close part is skipped (it would close MAIN's new menu) — the replaced menu was already
     * closed by the open path.
     */
    private static void runUnitOnDecidedMenu(ServerPlayer self, AbstractContainerMenu menu) {
        menu.broadcastChanges();
        if (!menu.stillValid(self) && self.containerMenu == menu) {
            self.closeContainer();
            self.containerMenu = self.inventoryMenu;
        }
    }

    /** Routed Runnable, around {@code level.tickNonPassenger(player)}. */
    public static void enterRouted(ServerPlayer player) {
        ROUTED.set(player);
    }

    public static void exitRouted() {
        ROUTED.remove();
    }

    /**
     * Vanilla call site (ServerPlayer.tick): true = skip the menu unit, MAIN ran it before dispatch. With the flag
     * off it never skips but records that the menu was ticked on the routed (region) thread — negative control.
     */
    public static boolean skipInRoutedTick(ServerPlayer self) {
        if (!isRoutedSelf(self)) {
            // MENU-PIN-AFFINITY-001: every other player tick (passengers on a region thread, vehicles on MAIN).
            return affinitySkip(self);
        }
        lastRoutedTickThread = Thread.currentThread().getName();
        if (!ENABLED) {
            if (affinitySkip(self)) return true;   // affinity on: pinned → MAIN; unpinned → ran here on the decided instance
            RAN_OFF_MAIN.increment();
            count(OFF_MAIN_BY_CLASS, self.containerMenu);
            lastOffMainThread = Thread.currentThread().getName();
            return false;
        }
        SKIPPED_IN_ROUTED_TICK.increment();
        return true;
    }

    /** True only on a thread currently running {@code self}'s routed tick. */
    static boolean isRoutedSelf(Object self) {
        Object routed = ROUTED.get();
        return routed != null && routed == self;
    }

    /** AbstractContainerMenu.broadcastChanges() head: true = queued for MAIN (only on a routed-tick thread). */
    public static boolean deferBroadcast(AbstractContainerMenu menu) {
        if (ROUTED.get() == null) {
            // MENU-PIN-AFFINITY-001: a pinned menu's broadcast reached on any thread other than MAIN → MAIN.
            Thread main = mainThread;
            if (main == null || Thread.currentThread() == main || !MenuPinAffinity.ENABLED) return false;
            return deferPinned(menu);
        }
        if (!ENABLED) {
            if (MenuPinAffinity.ENABLED && deferPinned(menu)) return true;
            BROADCASTS_OFF_MAIN.increment();
            return false;
        }
        PENDING_BROADCASTS.add(menu);
        BROADCASTS_DEFERRED.increment();
        count(DEFERRED_BROADCAST_BY_CLASS, menu);
        return true;
    }

    private static boolean deferPinned(AbstractContainerMenu menu) {
        String owner = MenuPinAffinity.pinnedOwner(menu, null);
        if (owner == null) return false;
        PENDING_BROADCASTS.add(menu);
        MenuPinAffinity.count(MenuPinAffinity.DEFERRED_BROADCASTS, owner);
        return true;
    }

    /** MAIN, right after the player-tick round (every tick; a no-op when nothing is queued). */
    public static void drainOnMain() {
        mainThread = Thread.currentThread();
        if (PENDING_BROADCASTS.isEmpty()) return;
        Set<AbstractContainerMenu> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractContainerMenu m; (m = PENDING_BROADCASTS.poll()) != null; ) {
            if (!seen.add(m)) continue;   // one broadcast syncs every change made so far
            try {
                m.broadcastChanges();
                BROADCASTS_DRAINED.increment();
            } catch (Throwable t) {
                LOGGER.warn("[PLAYER-TICK-MENU-SPLIT] deferred broadcastChanges of {} failed: {}",
                        m.getClass().getName(), t.toString());
            }
        }
        lastDrainThread = Thread.currentThread().getName();
    }

    private static String top(Map<String, LongAdder> m, int n) {
        List<Map.Entry<String, LongAdder>> l = new ArrayList<>(m.entrySet());
        l.sort((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            sb.append("\n    ").append(l.get(i).getValue().sum()).append("  ").append(l.get(i).getKey());
        }
        return sb.length() == 0 ? " (none)" : sb.toString();
    }

    public static List<String> statusLines() {
        List<String> out = new ArrayList<>();
        out.add("PLAYER-TICK-MENU-SPLIT-001 playerTickMenuOnMain=" + ENABLED
                + " menusOnMain(preRun)=" + PRE_RUN_ON_MAIN.sum()
                + " skippedInRoutedTick=" + SKIPPED_IN_ROUTED_TICK.sum()
                + " menusTickedOffMain=" + RAN_OFF_MAIN.sum()
                + " broadcastsDeferred=" + BROADCASTS_DEFERRED.sum()
                + " broadcastsDrainedOnMain=" + BROADCASTS_DRAINED.sum()
                + " broadcastsOffMain=" + BROADCASTS_OFF_MAIN.sum());
        out.add("  threads: lastPreRun=" + lastPreRunThread + " lastRoutedPlayerTick=" + lastRoutedTickThread
                + " lastOffMainMenuTick=" + lastOffMainThread + " lastDrain=" + lastDrainThread);
        out.add("  menus ticked on MAIN by class (top 10):" + top(PRE_RUN_BY_CLASS, 10));
        out.add("  menus ticked OFF main by class (top 10):" + top(OFF_MAIN_BY_CLASS, 10));
        out.add("  extra broadcasts deferred by class (top 10):" + top(DEFERRED_BROADCAST_BY_CLASS, 10));
        return out;
    }

    /**
     * Startup self-test of the marker logic (no world needed; nestworld.autoPinTest / nestworld.menuDeferralTest).
     * Uses null-safe paths only: the marker identity rules and the broadcast queue gate.
     */
    public static boolean selfTest() {
        boolean ok = true;
        StringBuilder fail = new StringBuilder();
        Object a = new Object(), b = new Object();
        // 1. No marker: nothing is skipped (the path every non-routed player takes).
        if (isRoutedSelf(a) || isRoutedSelf(null) || ROUTED.get() != null) { ok = false; fail.append(" unmarked"); }
        // 2. Marker = a: a is routed, b (another player ticked inside a's routed tick) is not.
        ROUTED.set(a);
        boolean aYes = isRoutedSelf(a), bNo = !isRoutedSelf(b), nullNo = !isRoutedSelf(null);
        // 3. The marker must not leak to another thread (MAIN / another region thread).
        final boolean[] otherSees = {true};
        Thread t = new Thread(() -> otherSees[0] = isRoutedSelf(a), "nw-menu-deferral-selftest");
        t.start();
        try { t.join(5000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        // 4. exitRouted clears.
        exitRouted();
        boolean cleared = !isRoutedSelf(a) && ROUTED.get() == null;
        if (!aYes || !bNo || !nullNo) { ok = false; fail.append(" identity a=").append(aYes).append(" b=").append(!bNo); }
        if (otherSees[0]) { ok = false; fail.append(" threadLeak"); }
        if (!cleared) { ok = false; fail.append(" exit"); }
        LOGGER.info("[PLAYER-TICK-MENU-SPLIT SELF-TEST] {}{} (flag playerTickMenuOnMain={})", ok ? "PASS" : "FAIL",
                ok ? "" : fail.toString(), ENABLED);
        return ok;
    }
}
