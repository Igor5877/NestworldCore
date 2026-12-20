package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGridNode;
import appeng.me.Grid;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * AE2-GRID-DOMAIN-001 G1 (model B): AE2 side of the Core ExecutionDomain primitive
 * (docs/contracts/ExecutionDomainPrimitive.md). The grid's {@code onLevelEndTick / onServerEndTick} phases of eligible
 * grids are submitted, unchanged and in AE2 order, to the Core domain "ae2" with the set of levels the grid touches; Core
 * keeps MAIN out of those levels' BE phase / chunk tasks / save / stop until they finish and gives the job an
 * acting-main lease. AE2-specific duties stay here: eligibility, P(G) on NetworkStorage ingress, and ordering — MAIN
 * waits ({@link #awaitAll}) before the grid's next start phases and before any MAIN topology change.
 * OFF unless {@code -Dnestworld.compatAe2.gridWorker=true}; no compile dependency on Core or modapi (reflection).
 */
public final class GridWorker {
    public static final boolean ENABLED = Boolean.getBoolean("nestworld.compatAe2.gridWorker");
    private static final MethodHandle OPEN, SUBMIT, AWAIT, IS_DOMAIN, STATS, SUBMIT_OWNED, CLAIM, RELEASE, EPOCH, OWNS;
    /** Model A (TZ §3″): participating host BEs are owned by the AE2 domain while it runs the grid. */
    public static final boolean OWNERSHIP = Boolean.getBoolean("nestworld.compatAe2.gridOwnership");
    static {
        MethodHandle o = null, s = null, a = null, d = null, st = null, so = null, cl2 = null, rl = null, ep = null, ow = null;
        if (ENABLED) {
            try {
                ClassLoader cl = GridWorker.class.getClassLoader();
                Class<?> facade = Class.forName("net.nestworld.modapi.domain.NestWorldDomains", true, cl);
                Class<?> handle = Class.forName("net.nestworld.modapi.domain.DomainHandle", true, cl);
                var l = MethodHandles.publicLookup();
                o = l.findStatic(facade, "open", MethodType.methodType(handle, String.class)).asType(MethodType.methodType(Object.class, String.class));
                s = l.findVirtual(handle, "submit", MethodType.methodType(boolean.class, Set.class, Runnable.class))
                        .asType(MethodType.methodType(boolean.class, Object.class, Set.class, Runnable.class));
                a = l.findVirtual(handle, "awaitAll", MethodType.methodType(void.class)).asType(MethodType.methodType(void.class, Object.class));
                d = l.findVirtual(handle, "isDomainThread", MethodType.methodType(boolean.class)).asType(MethodType.methodType(boolean.class, Object.class));
                st = l.findVirtual(handle, "stats", MethodType.methodType(String.class)).asType(MethodType.methodType(String.class, Object.class));
                try {
                    so = l.findVirtual(handle, "submitOwned", MethodType.methodType(boolean.class, Set.class, Runnable.class))
                            .asType(MethodType.methodType(boolean.class, Object.class, Set.class, Runnable.class));
                    cl2 = l.findVirtual(handle, "claim", MethodType.methodType(void.class, ResourceKey.class, long[].class, String[].class))
                            .asType(MethodType.methodType(void.class, Object.class, ResourceKey.class, long[].class, String[].class));
                    rl = l.findVirtual(handle, "release", MethodType.methodType(void.class, ResourceKey.class, long[].class))
                            .asType(MethodType.methodType(void.class, Object.class, ResourceKey.class, long[].class));
                    ep = l.findVirtual(handle, "ownershipEpoch", MethodType.methodType(long.class)).asType(MethodType.methodType(long.class, Object.class));
                    ow = l.findVirtual(handle, "owns", MethodType.methodType(boolean.class, ResourceKey.class, long.class))
                            .asType(MethodType.methodType(boolean.class, Object.class, ResourceKey.class, long.class));
                } catch (Throwable noOwnership) {
                    so = cl2 = rl = ep = ow = null;
                }
            } catch (Throwable unavailable) {
                o = s = a = d = st = so = cl2 = rl = ep = ow = null;
                Ae2Compat.LOG.warn("[nestworld-compat-ae2] grid worker requested but the Core ExecutionDomain API is absent — inline");
            }
        }
        OPEN = o; SUBMIT = s; AWAIT = a; IS_DOMAIN = d; STATS = st; SUBMIT_OWNED = so; CLAIM = cl2; RELEASE = rl; EPOCH = ep; OWNS = ow;
    }

    private static volatile Object handle;

    /** 0.10.10 WORKER-GATE: the Core API the worker paths need is present (and, with ownership, the claim API). */
    static boolean coreApi() {
        if (OPEN == null || SUBMIT == null || AWAIT == null || IS_DOMAIN == null) return false;
        if (OWNERSHIP && (SUBMIT_OWNED == null || CLAIM == null || RELEASE == null || EPOCH == null || OWNS == null)) return false;
        return handle() != null;
    }
    private static final Map<Grid, Object[]> LEVELS = new WeakHashMap<>();   // MAIN only: {topoGen, Set<ResourceKey>}
    public static final LongAdder submitted = new LongAdder(), inline = new LongAdder(), ingressLocked = new LongAdder(),
            ingressContended = new LongAdder(), awaits = new LongAdder(), mainHops = new LongAdder(), submittedOwned = new LongAdder(),
            claimRequests = new LongAdder(), releaseRequests = new LongAdder(), promotions = new LongAdder(), demotions = new LongAdder(),
            demotionRequests = new LongAdder();

    private GridWorker() {}

    private static Object handle() {
        Object h = handle;
        if (h == null && OPEN != null) {
            try { h = (Object) OPEN.invokeExact("ae2"); } catch (Throwable t) { h = null; }
            handle = h;
            if (h != null) registerAuditedSetBlockSites();
        }
        return h;
    }

    /** Fast-Live call-site audit 2026-11-12 (TZ §3″.2, owner): setBlock(pos, state, 2), result popped, no
     *  read-after-write; only the client-visible formed/active block state lags ≤ 1 tick. */
    private static void registerAuditedSetBlockSites() {
        String[][] sites = {
                { "net.pedroksl.advanced_ae.common.entities.AdvCraftingBlockEntity", "updateSubType" },
                { "com.glodblock.github.extendedae.common.tileentities.matrix.TileAssemblerMatrixBase", "updateSubType" },
                { "com.extendedae_plus.content.matrix.supermatrix.SuperAssemblerMatrixBlockEntity", "eap$updateSuperMatrixStatus" },
                { "com.extendedae_plus.content.matrix.PatternCorePlusBlockEntity", "eap$updateSuperMatrixStatus" },
                // AE2 15.4.11 (bytecode audit 2026-11-12, bereach.py): own position, result popped, no read-after-write
                { "appeng.blockentity.networking.EnergyCellBlockEntity", "updateStateForPowerLevel" },  // charge display level
                { "appeng.blockentity.networking.ControllerBlockEntity", "updateState" },             // online/conflicted look
                { "appeng.blockentity.crafting.CraftingBlockEntity", "updateSubType" },               // formed/powered look
                { "appeng.blockentity.AEBaseBlockEntity", "markForUpdate" },
                // MasterfulMachinery 0.1.35.10 (bytecode audit 2026-11-12): setBlock of the controller's own position /
                // its claimed group's port, result popped, no read-after-write (state re-derived next call, idempotent)
                { "io.ticticboom.mods.mm.controller.machine.register.MachineControllerBlockEntity", "setPortState" },
                { "io.ticticboom.mods.mm.controller.machine.register.MachineControllerBlockEntity", "updateControllerState" } };                        // BE-derived block state
        try {
            var m = Class.forName("net.nestworld.region.ExecutionDomains", true, GridWorker.class.getClassLoader())
                    .getMethod("allowDeferredSetBlock", String.class, String.class);
            for (String[] s : sites) m.invoke(null, s[0], s[1]);
        } catch (Throwable t) {
            Ae2Compat.LOG.warn("[nestworld-compat-ae2] Core has no BlockMutationOp allowlist — deferred setBlock sites not registered");
        }
    }

    /** Is {@code t} the AE2 domain worker thread (Core names it NestWorld-Domain-ae2)? */
    public static boolean isWorkerThread(Thread t) {
        return t != null && "NestWorld-Domain-ae2".equals(t.getName());
    }

    /** AE2-NETDIAG-001: NetworkStorage insert/extract by non-owner threads take P(G) (worker ingress mixin active). */
    static boolean ingressActive() {
        return ENABLED && handle != null;
    }

    public static boolean isWorkerThread() {
        Object h = handle;
        if (h == null || IS_DOMAIN == null) return false;
        try { return (boolean) IS_DOMAIN.invokeExact(h); } catch (Throwable t) { return false; }
    }

    /** MAIN: hand one original grid phase to the Core domain; false ⇒ caller runs it inline (today's behaviour). */
    /** AE2-UNPIN-001 (flag inlineUnownedGrids): a grid that is not worker-owned and none of whose host block entities is
     *  claimed by the domain runs its phases inline on MAIN, without waiting for the worker (no exclusive lease job that
     *  MAIN's level barriers would wait for behind the long owned jobs). State it touches outside its own grid is guarded
     *  (local locks / P(G) of the other grid). */
    public static final boolean INLINE_UNOWNED = Boolean.getBoolean("nestworld.compatAe2.inlineUnownedGrids");
    static final LongAdder inlineUnowned = new LongAdder();
    private static final Map<Grid, long[]> SHARE_CACHE = new java.util.WeakHashMap<>();   // MAIN only: {size, epoch, shares}

    public static boolean inlineConcurrently(Grid grid) {
        if (!INLINE_UNOWNED || !ENABLED || grid == null || isOwned(grid) || !Ae2Compat.onMainThread()) return false;
        if (hasPendingJobs(grid)) { inlineRefusedPending.increment(); return false; }   // never tick one grid on two threads
        Object h = handle;
        long epoch;
        try { epoch = h == null || EPOCH == null ? -1 : (long) EPOCH.invokeExact(h); } catch (Throwable t) { return false; }
        long[] c = SHARE_CACHE.get(grid);
        if (c == null || c[0] != ((NwGrid) grid).nw$topoGen() || c[1] != epoch) {
            boolean shares = false;
            for (IGridNode node : grid.getNodes()) {
                Object o = node.getOwner();
                net.minecraft.world.level.block.entity.BlockEntity be = o instanceof net.minecraft.world.level.block.entity.BlockEntity b ? b
                        : o instanceof appeng.parts.AEBasePart part && part.getHost() != null ? part.getHost().getBlockEntity() : null;
                if (be != null && be.getLevel() instanceof net.minecraft.server.level.ServerLevel lvl && ownsPosition(lvl, be.getBlockPos())) {
                    shares = true;
                    break;
                }
            }
            c = new long[] { ((NwGrid) grid).nw$topoGen(), epoch, shares ? 1 : 0 };
            SHARE_CACHE.put(grid, c);
        }
        if (c[2] != 0) return false;
        inlineUnowned.increment();
        return true;
    }

    /** Grid → jobs submitted and not finished (any thread). A grid with a pending job is never run inline concurrently. */
    private static final java.util.concurrent.ConcurrentHashMap<Grid, java.util.concurrent.atomic.AtomicInteger> PENDING_JOBS = new java.util.concurrent.ConcurrentHashMap<>();
    static final LongAdder inlineRefusedPending = new LongAdder();

    static boolean hasPendingJobs(Grid g) {
        var c = PENDING_JOBS.get(g);
        return c != null && c.get() > 0;
    }

    /** AE2-UNPIN-001 BLOCK-CB census: per grid {phases started on the worker, phases running}. */
    private static final Map<Grid, long[]> PHASES = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    static long[] phaseState(Grid g) {
        long[] ph = PHASES.get(g);
        if (ph == null) return new long[2];
        synchronized (ph) { return ph.clone(); }
    }

    public static boolean submit(Grid grid, Runnable body0) {
        return submit(grid, null, body0);
    }

    /** MAIN: a grid's END phase for {@code level}; owned phases may be held and handed over together (APPFLUX-COALESCE). */
    public static boolean submitLevelEnd(Grid grid, Level level, Runnable body0) {
        return submit(grid, level, false, body0);
    }

    /** MAIN, overlapStart: a grid's level START phase; owned ones are held like END phases (APPFLUX-COALESCE). */
    public static boolean submitLevelStart(Grid grid, Level level, Runnable body0) {
        return submit(grid, level, true, body0);
    }

    private static boolean submit(Grid grid, Level endLevel, Runnable body0) {
        return submit(grid, endLevel, false, body0);
    }

    private static boolean submit(Grid grid, Level endLevel, boolean start, Runnable body0) {
        if (!ENABLED || SUBMIT == null || !Ae2Compat.onMainThread()) return false;
        // 0.10.10 WORKER-GATE: one decision before ownedNow / claims / any submission (B and A alike)
        String refusal = WorkerAdmission.refusal(grid);
        if (refusal != null) {
            admissionLost(grid, refusal);
            WorkerAdmission.decided(grid, WorkerAdmission.MAIN, refusal);
            return false;
        }
        Object h = handle();
        if (h == null) return false;
        Set<ResourceKey<Level>> levels = levelsOf(grid);
        if (levels.isEmpty()) return false;
        var pc = PENDING_JOBS.computeIfAbsent(grid, k -> new java.util.concurrent.atomic.AtomicInteger());
        long[] ph = PHASES.computeIfAbsent(grid, k -> new long[2]);   // {started, running} (BLOCK-CB census)
        Runnable body = () -> {
            synchronized (ph) { ph[0]++; ph[1]++; }
            try { body0.run(); } finally { synchronized (ph) { ph[1]--; } pc.decrementAndGet(); }
        };
        return submitCounted(h, grid, levels, body, pc, endLevel, start);
    }

    private static boolean submitCounted(Object h, Grid grid, Set<ResourceKey<Level>> levels, Runnable body,
                                         java.util.concurrent.atomic.AtomicInteger pc, Level endLevel, boolean start) {
        try {
            if (OWNERSHIP && SUBMIT_OWNED != null && ownedNow(h, grid)) {
                pc.incrementAndGet();                 // counted BEFORE the worker can run (and decrement) it
                if (endLevel != null && DistBatch.ON) {
                    // APPFLUX-COALESCE: held; handed to the domain together with the phases submitted right after it
                    HELD_LEVELS.add(endLevel);
                    HELD_START.add(start);
                    HELD_BODIES.add(body);
                    HELD_TOUCHED.addAll(levels);
                    heldPhases.increment();
                    submittedOwned.increment();
                    WorkerAdmission.decided(grid, WorkerAdmission.A, null);
                    // a phase of a level the grid has nodes in may tick devices: hand it over now (worker overlap as before)
                    if (!start && levels.contains(endLevel.dimension())) flushHeld();
                    return true;
                }
                flushHeld();
                if ((boolean) SUBMIT_OWNED.invokeExact(h, levels, body)) {
                    submittedOwned.increment();
                    WorkerAdmission.decided(grid, WorkerAdmission.A, null);
                    return true;
                }
                pc.decrementAndGet();
                // 0.10.10: a refused owned submission never falls through to a B submission of the same phase
                inline.increment();
                WorkerAdmission.decided(grid, WorkerAdmission.MAIN, "submitOwned refused by Core");
                return false;
            }
            // AE2-UNPIN-001 inlineUnownedGrids: AFTER ownedNow (which drives claims/promotion) — a grid that is not owned and
            // shares no claimed host runs inline on MAIN without awaitAll (fixed 2026-11-30: the check ran before ownedNow,
            // so no grid was ever claimed and the worker stayed idle)
            if (INLINE_UNOWNED && inlineConcurrently(grid)) { WorkerAdmission.decided(grid, WorkerAdmission.MAIN, null); return false; }
            if (!WorkerAdmission.ALLOW_B) {         // 0.10.10: model B only for the verified B profile
                WorkerAdmission.refusedB.increment();
                WorkerAdmission.decided(grid, WorkerAdmission.MAIN, "not A and allowModelB=false");
                return false;
            }
            flushHeld();                              // APPFLUX-COALESCE: a domain job never overtakes a held phase
            pc.incrementAndGet();
            if ((boolean) SUBMIT.invokeExact(h, levels, body)) {
                submitted.increment();
                WorkerAdmission.decided(grid, WorkerAdmission.B, null);
                return true;
            }
            pc.decrementAndGet();
        } catch (Throwable t) {
            Ae2Compat.LOG.error("[nestworld-compat-ae2] grid worker submit failed — inline", t);
        }
        inline.increment();
        return false;
    }

    // ---------------------------------------------------------------- APPFLUX-COALESCE (DistBatch), MAIN only

    private static final java.util.ArrayList<Level> HELD_LEVELS = new java.util.ArrayList<>();
    private static final java.util.ArrayList<Runnable> HELD_BODIES = new java.util.ArrayList<>();
    private static final java.util.ArrayList<Boolean> HELD_START = new java.util.ArrayList<>();
    private static final Set<ResourceKey<Level>> HELD_TOUCHED = new HashSet<>();
    /** Every level a claim was ever requested for: Core may divert owned BE ticks there (a domain submission). */
    private static final Set<ResourceKey<Level>> CLAIMED_LEVELS_EVER = new HashSet<>();
    public static final LongAdder heldPhases = new LongAdder(), heldFlushes = new LongAdder(), heldInline = new LongAdder();

    /**
     * MAIN: hand the held owned END phases to the domain as ONE job running them in the original order. Called before
     * anything else is submitted, before every await, before a level with claimed positions ticks (Core submits its
     * diverted owned BE ticks and may await the domain there), at server tick start/end and before save / stop.
     */
    public static void flushHeld() {
        if (HELD_BODIES.isEmpty() || !Ae2Compat.onMainThread()) return;
        java.util.List<Level> lv = java.util.List.copyOf(HELD_LEVELS);
        java.util.List<Runnable> bodies = java.util.List.copyOf(HELD_BODIES);
        java.util.List<Boolean> starts = java.util.List.copyOf(HELD_START);
        HELD_START.clear();
        Set<ResourceKey<Level>> touched = Set.copyOf(HELD_TOUCHED);
        HELD_LEVELS.clear();
        HELD_BODIES.clear();
        HELD_TOUCHED.clear();
        heldFlushes.increment();
        Runnable combined = () -> DistBatch.runCombined(lv, starts, bodies);
        Object h = handle;
        if (WorkerAdmission.GATE && WorkerAdmission.globalRefusal() != null) h = null;   // admission lost since holding: MAIN below
        try {
            if (h != null && SUBMIT_OWNED != null && (boolean) SUBMIT_OWNED.invokeExact(h, touched, combined)) return;
        } catch (Throwable t) {
            Ae2Compat.LOG.error("[nestworld-compat-ae2] combined END job submit failed — inline", t);
        }
        // domain gone (stop): what the callers did for a refused phase — wait for the domain, run inline on MAIN
        heldInline.increment();
        awaitAllNoFlush();
        for (Runnable b : bodies) b.run();
    }

    /** MAIN, before {@code level} ticks: a level with claimed positions may get Core-submitted owned BE ticks. */
    public static void beforeLevelTick(Level level) {
        if (level == null || !Ae2Compat.onMainThread() || HELD_BODIES.isEmpty()) return;
        if (CLAIMED_LEVELS_EVER.contains(level.dimension())) flushHeld();
    }

    /**
     * AE2-GRID-DOMAIN-MVP-001 (owner 2026-11-13): with {@code -Dnestworld.compatAe2.overlapStart=true} grid START phases
     * are also submitted to the domain (FIFO after the previous tick's END phases) and MAIN no longer waits at tick
     * start; the ownership barrier (flips, host escapes) moves to ONE await per server tick right before the first END
     * phase is submitted — the worker's window becomes MAIN's level ticking instead of MAIN's wait.
     */
    public static final boolean OVERLAP_START = Boolean.getBoolean("nestworld.compatAe2.overlapStart");
    private static int lastEndBarrierTick = Integer.MIN_VALUE;
    public static final LongAdder endBarriers = new LongAdder(), startSubmitted = new LongAdder();

    /** MAIN, before an END phase submission: the per-tick barrier (once per server tick). */
    public static void endOfTickBarrier() {
        if (!OVERLAP_START || !Ae2Compat.onMainThread()) return;
        var srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        int t = srv == null ? 0 : srv.getTickCount();
        if (t == lastEndBarrierTick) return;
        lastEndBarrierTick = t;
        endBarriers.increment();
        awaitAll();
    }

    /** MAIN: every submitted grid phase has finished (before the next start phases and before MAIN topology). */
    static final java.util.concurrent.ConcurrentHashMap<String, long[]> AWAIT_SITES = new java.util.concurrent.ConcurrentHashMap<>();

    static String awaitSites() {
        StringBuilder sb = new StringBuilder("awaitAll by site (>20us):");
        AWAIT_SITES.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue()[1], x.getValue()[1])).limit(8)
                .forEach(e -> sb.append("\n  ").append(e.getValue()[0]).append("x ").append(e.getValue()[1] / 1_000_000).append(" ms ").append(e.getKey()));
        return sb.toString();
    }

    public static void awaitAll() {
        flushHeld();                                  // APPFLUX-COALESCE: "every submitted phase finished" includes held ones
        awaitAllNoFlush();
    }

    private static void awaitAllNoFlush() {
        Object h = handle;
        if (h == null || AWAIT == null || !Ae2Compat.onMainThread()) return;
        awaits.increment();
        long nwT0 = System.nanoTime();
        try { AWAIT.invokeExact(h); } catch (Throwable t) { Ae2Compat.LOG.error("[nestworld-compat-ae2] grid worker await failed", t); return; }
        long nwDt = System.nanoTime() - nwT0;
        if (nwDt > 20_000) {   // AE2-UNPIN-001 attribution: MAIN await time by caller (only waits > 20 us walk the stack)
            String site = StackWalker.getInstance().walk(st -> st.skip(1).limit(3)
                    .map(f -> f.getClassName().substring(f.getClassName().lastIndexOf('.') + 1) + "." + f.getMethodName())
                    .reduce((a, b) -> a + "<" + b).orElse("?"));
            AWAIT_SITES.computeIfAbsent(site, k -> new long[2]);
            long[] a = AWAIT_SITES.get(site);
            synchronized (a) { a[0]++; a[1] += nwDt; }
        }
        HostEscape.drainOnMain();   // domain idle: one-shot MAIN escapes of claimed hosts (HOST_ESCAPE_MAIN)
        if (OWNERSHIP && EPOCH != null && !BusTransit.commitPassRunning()) {
            // ownership barrier: the domain is idle and no MAIN commit pass runs — flip commit-queue owners here only
            try {
                long epoch = (long) EPOCH.invokeExact(h);
                var srvB = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                int tickB = srvB == null ? 0 : srvB.getTickCount();
                for (var e : OWNED.entrySet()) {
                    Owned o = e.getValue();
                    // 0.10.10 OWNERSHIP-VERIFY: an active grid is re-verified whenever the published epoch moved
                    if (o.promoted && !o.demotePending && o.claimed != null && o.verifiedEpoch != epoch) {
                        String v = verify(h, o.claimed);
                        if (v == null) o.verifiedEpoch = epoch;
                        else {
                            ownershipReverifyFailed.increment();
                            lastPartial = v;
                            o.demotePending = true;
                            o.demoteReason = "re-verify at epoch " + epoch + ": " + v;
                        }
                    }
                    if (o.promoted && (o.demotePending || o.claimed == null)) {
                        BusTransit.setWorkerOwned(e.getKey(), false);
                        o.promoted = false;
                        PROMOTED.remove(e.getKey());
                        o.demotePending = false;
                        demotions.increment();
                        String why = o.demoteReason != null ? o.demoteReason : o.claimed == null ? "claim released" : "requested (runtime coverage)";
                        var srvT = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                        why = "tick " + (srvT == null ? -1 : srvT.getTickCount()) + " " + why;
                        DEMOTION_REASONS.computeIfAbsent(why.length() > 160 ? why.substring(0, 160) : why, k -> new LongAdder()).increment();
                        o.demoteReason = null;
                    } else if (!o.promoted && !o.demotePending && o.claimed != null && epoch > o.requestedAtEpoch) {
                        // 0.10.10 OWNERSHIP-VERIFY: promote only when EVERY claimed position is really ours (Core may refuse
                        // claims: another domain, another type) — an epoch that moved proves nothing about our own claims
                        String v = verify(h, o.claimed);
                        if (v != null) {
                            ownershipPartial.increment();
                            lastPartial = v;
                            WorkerAdmission.REASONS.computeIfAbsent("B: " + (v.length() > 120 ? v.substring(0, 120) : v), k -> new LongAdder()).increment();
                            try { releaseAll(h, o.claimed); } catch (Throwable t) { Ae2Compat.LOG.error("[nestworld-compat-ae2] release after partial ownership failed", t); }
                            o.claimed = null;
                            o.requestedAtEpoch = Long.MAX_VALUE;
                            o.retryAfterTick = tickB + GridOwnership.RECHECK_TICKS;
                            continue;
                        }
                        ownershipVerified.increment();
                        o.verifiedEpoch = epoch;
                        BusTransit.setWorkerOwned(e.getKey(), true);
                        o.promoted = true;
                        PROMOTED.add(e.getKey());
                        promotions.increment();
                    }
                }
            } catch (Throwable t) {
                Ae2Compat.LOG.error("[nestworld-compat-ae2] ownership barrier flip failed", t);
            }
        }
    }

    /** Runtime coverage violation (BusTransit): send the grid back to model B at the next barrier. */
    static void requestDemotion(Grid grid) {
        Owned o = OWNED.get(grid);
        if (o != null) {
            o.demotePending = true;
            StackWalker.StackFrame f = StackWalker.getInstance().walk(st -> st.skip(1).findFirst().orElse(null));
            o.demoteReason = "requested by " + (f == null ? "?" : f.getClassName().substring(f.getClassName().lastIndexOf('.') + 1) + "#" + f.getMethodName());
        }
        demotionRequests.increment();
    }

    /** Is {@code pos} owned by the AE2 domain in the published snapshot (claimed class 1/1′ participant)? */
    static boolean ownsPosition(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos) {
        Object h = handle;
        if (h == null || OWNS == null) return false;
        try { return (boolean) OWNS.invokeExact(h, level.dimension(), pos.asLong()); } catch (Throwable t) { return false; }
    }

    /**
     * NetworkStorage insert/extract from a thread that is not the grid's current owner: take P(G) so the call is
     * serialised with a phase the worker may be running. Inside the grid's own phase (P held) or with the worker off:
     * straight through. A caller already inside a kernel section must not block on P (lock order P → T0 → domains):
     * it waits with tryLock only — contention there is counted (must be 0 on the rig gate).
     */
    public static long ingress(Grid g, LongSupplier call) {
        if (!ENABLED || g == null || handle == null) return call.getAsLong();
        ReentrantLock p = ((NwGrid) g).nw$p();
        if (p.isHeldByCurrentThread()) return call.getAsLong();
        if (MainService.delegatedFor(g)) {           // MAIN acting for G's parked worker (it holds P(G)): MVP-001
            MainService.delegatedIngress.increment();
            return call.getAsLong();
        }
        if (PLocks.holdsAny()) {
            // MVP-001 cross-grid rule: already holding another grid's P ⇒ tryLock only; miss ⇒ nothing this tick (0)
            if (!p.tryLock()) {
                PLocks.miss(g, null);
                return 0L;
            }
            PLocks.crossGridTryLockHit.increment();
        } else if (Ae2Compat.KERNEL.inSection()) {
            if (!p.tryLock()) {
                ingressContended.increment();
                return call.getAsLong();          // diagnostics-only fallback; rig gate requires ingressContended == 0
            }
        } else {
            MainService.lockOnMain(g, p);           // MAIN services parked-worker calls while waiting (no deadlock)
        }
        PLocks.acquired();
        try {
            ingressLocked.increment();
            return call.getAsLong();
        } finally {
            PLocks.released();
            p.unlock();
        }
    }

    /** AE2-CUBEWARPER-MODEL-A-001 MAIN-READ-SNAPSHOT: {@link #ingress} for a call that returns an object (whole-network
     *  reads by a non-owner thread: NetworkStorage.getAvailableStacks, the crafting simulation's cached-inventory copy). */
    /** Kill switch / negative control of MAIN-READ-SNAPSHOT: {@code -Dnestworld.compatAe2.mainReadSnapshot=false}. */
    public static final boolean MAIN_READ_SNAPSHOT = !"false".equals(System.getProperty("nestworld.compatAe2.mainReadSnapshot"));

    /**
     * AE2-CUBEWARPER-PERF-001 CRAFT-INGRESS-GUARD (correctness; default ON with the worker, kill switch
     * {@code -Dnestworld.compatAe2.craftIngressGuard=false}): a crafting-state mutation from a thread that is not running
     * the grid's phase (player craft confirm / cancel, requesters serviced on MAIN, rig CraftLoad) is serialised with the
     * worker's phase by P(G). Unlike {@link #ingress} it never answers "nothing" for a missed lock: the call always runs —
     * holding another grid's P (cross-grid rule: never block) or inside a kernel section it runs as before, unguarded,
     * counted. Result and exceptions are the original call's.
     */
    public static final boolean CRAFT_GUARD = ENABLED && !"false".equals(System.getProperty("nestworld.compatAe2.craftIngressGuard"));
    public static final LongAdder craftGuarded = new LongAdder(), craftGuardDirect = new LongAdder(), craftGuardUnguarded = new LongAdder();

    public static <T> T craftGuard(Grid g, java.util.function.Supplier<T> call) {
        if (!CRAFT_GUARD || g == null || handle == null) return call.get();
        ReentrantLock p = ((NwGrid) g).nw$p();
        if (p.isHeldByCurrentThread() || MainService.delegatedFor(g)) { craftGuardDirect.increment(); return call.get(); }
        if (PLocks.holdsAny() || Ae2Compat.KERNEL.inSection()) { craftGuardUnguarded.increment(); return call.get(); }
        MainService.lockOnMain(g, p);           // MAIN services parked-worker calls while waiting; other threads block
        PLocks.acquired();
        try {
            craftGuarded.increment();
            return call.get();
        } finally {
            PLocks.released();
            p.unlock();
        }
    }

    static String craftGuardStatus() {
        return "craftIngressGuard{on=" + CRAFT_GUARD + " guarded=" + craftGuarded.sum() + " direct(owner)=" + craftGuardDirect.sum()
                + " unguarded(cross-grid/kernel)=" + craftGuardUnguarded.sum() + "}";
    }

    public static <T> T ingressCall(Grid g, java.util.function.Supplier<T> call) {
        Object[] out = new Object[1];
        ingress(g, () -> { out[0] = call.get(); return 0L; });
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    /** Per grid: the participant set claimed for it and the epoch at which the claim was requested. MAIN only. */
    private static final class Owned {
        GridOwnership.Participants claimed;
        long requestedAtEpoch = Long.MAX_VALUE;
        boolean promoted, demotePending;           // flipped only at the barrier in awaitAll()
        String demoteReason;                       // attribution (owner: every demotion explained)
        long verifiedEpoch = Long.MIN_VALUE;       // 0.10.10: epoch at which every claimed position was last verified
        int retryAfterTick = Integer.MIN_VALUE;    // 0.10.10: after a partial / refused claim set, no new claim before this tick
    }

    // ---------------------------------------------------------------- 0.10.10 OWNERSHIP-VERIFY (MAIN only)
    /** (level, pos) → the grid whose claim request this addon sent: exclusivity, so a release never decrements another
     *  grid's Core reference count (Core counts refs per domain, not per grid). */
    private static final Map<ResourceKey<Level>, java.util.HashMap<Long, Grid>> POS_OWNER = new java.util.HashMap<>();
    public static final LongAdder ownershipVerified = new LongAdder(), ownershipPartial = new LongAdder(), ownershipReverifyFailed = new LongAdder(),
            sharedPositionRefusals = new LongAdder(), unknownOwnerRefusals = new LongAdder(), releaseNotApplied = new LongAdder(),
            positionsVerified = new LongAdder();
    static volatile String lastPartial = "-";
    /** TEST-ONLY (rig): claim all positions but one (as if Core refused it): promotion must stay off (negative control). */
    static final boolean TEST_OWNERSHIP_DROP = RigTools.flag("testOwnershipDrop");

    /** null ⇒ every position of {@code p} is published as owned by the domain, loaded, and holds the recorded BE of the claimed type. */
    private static String verify(Object h, GridOwnership.Participants p) {
        int total = 0;
        StringBuilder why = null;
        var srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        for (var e : p.positions().entrySet()) {
            long[] pos = e.getValue();
            String[] types = p.types().get(e.getKey());
            net.minecraft.world.level.block.entity.BlockEntity[] bes = p.bes().get(e.getKey());
            net.minecraft.server.level.ServerLevel lvl = srv == null ? null : srv.getLevel(e.getKey());
            total += pos.length;
            String v = AdmissionLogic.verifyOwnership(pos.length,
                    i -> { try { return (boolean) OWNS.invokeExact(h, e.getKey(), pos[i]); } catch (Throwable t) { return false; } },
                    i -> lvl != null && lvl.getChunkSource().getChunkNow(net.minecraft.core.BlockPos.getX(pos[i]) >> 4, net.minecraft.core.BlockPos.getZ(pos[i]) >> 4) != null,
                    i -> {
                        var ch = lvl.getChunkSource().getChunkNow(net.minecraft.core.BlockPos.getX(pos[i]) >> 4, net.minecraft.core.BlockPos.getZ(pos[i]) >> 4);
                        var be = ch == null ? null : ch.getBlockEntity(net.minecraft.core.BlockPos.of(pos[i]), net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK);
                        if (be == null || be.isRemoved() || (bes != null && bes[i] != null && be != bes[i])) return false;
                        var k = net.minecraft.world.level.block.entity.BlockEntityType.getKey(be.getType());
                        return k != null && k.toString().equals(types[i]);
                    });
            if (v != null) { why = new StringBuilder(e.getKey().location() + " " + v); break; }
        }
        positionsVerified.add(total);
        return why == null ? null : why.toString();
    }

    /** MAIN, before claiming: exclusive positions only; a position the domain already owns without our record ⇒ unknown owner. */
    private static String claimable(Object h, Grid grid, GridOwnership.Participants p) throws Throwable {
        for (var e : p.positions().entrySet()) {
            var m = POS_OWNER.get(e.getKey());
            for (long pos : e.getValue()) {
                Grid other = m == null ? null : m.get(pos);
                if (other != null && other != grid) { sharedPositionRefusals.increment(); return "position shared with another grid at " + net.minecraft.core.BlockPos.of(pos).toShortString(); }
                if (other == null && (boolean) OWNS.invokeExact(h, e.getKey(), pos)) { unknownOwnerRefusals.increment(); return "domain already owns " + net.minecraft.core.BlockPos.of(pos).toShortString() + " without a record (unknown previous owner)"; }
            }
        }
        return null;
    }

    private static void recordClaim(Grid grid, GridOwnership.Participants p, boolean claim) {
        for (var e : p.positions().entrySet()) {
            var m = POS_OWNER.computeIfAbsent(e.getKey(), k -> new java.util.HashMap<>());
            for (long pos : e.getValue()) {
                if (claim) m.put(pos, grid);
                else m.remove(pos, grid);
            }
        }
    }

    /** MAIN: admission refused for a grid (WORKER-GATE): release its claims (applied at the next barrier, where it is demoted). */
    private static void admissionLost(Grid grid, String why) {
        Owned o = OWNED.get(grid);
        if (o == null) return;
        Object h = handle;
        if (o.claimed != null && h != null && RELEASE != null) {
            try { releaseAll(h, o.claimed); } catch (Throwable t) { Ae2Compat.LOG.error("[nestworld-compat-ae2] release on lost admission failed", t); }
            o.claimed = null;
            o.requestedAtEpoch = Long.MAX_VALUE;
        }
        if (o.promoted && !o.demotePending) {
            o.demotePending = true;
            o.demoteReason = "admission lost: " + why;
            WorkerAdmission.lostAdmission.increment();
        }
    }
    private static final Map<Grid, Owned> OWNED = new java.util.HashMap<>();
    /** Any-thread view of promoted (model A) grids — AE2-UNPIN-001 DeferredTickOps. */
    private static final java.util.Set<Grid> PROMOTED = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    static java.util.Set<Grid> promotedGrids() { return PROMOTED; }

    public static boolean isOwned(Grid g) {
        return g != null && PROMOTED.contains(g);
    }
    static final Map<String, LongAdder> DEMOTION_REASONS = new java.util.concurrent.ConcurrentHashMap<>();
    private static int lastSweepTick;

    /**
     * MAIN. True when the grid's current participant set is owned by the domain in the PUBLISHED snapshot (claim requested
     * and a later barrier epoch observed). Otherwise (re)requests claims and returns false ⇒ this phase runs model B.
     */
    private static boolean ownedNow(Object h, Grid grid) throws Throwable {
        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        int tick = server == null ? 0 : server.getTickCount();
        sweep(h, tick);
        OwnedBlockCallbacks.drainIfNotOwned(grid);      // BLOCK-CB-QUEUE: a demoted grid never leaves callbacks behind
        String late = LateNeighbours.recheck(grid);   // AE2-UNPIN-001 LATE-STORAGE-BUS: a target chunk is FULL again
        if (late != null) GridOwnership.invalidate(grid);
        GridOwnership.Participants p = GridOwnership.participants(grid, tick);
        Owned o = OWNED.computeIfAbsent(grid, g -> new Owned());
        if (late != null && p.refusal() == null) {
            // this phase runs B; the recomputed set (target now classified) is claimed afresh below on the next call
            if (o.claimed != null) { releaseAll(h, o.claimed); o.claimed = null; o.requestedAtEpoch = Long.MAX_VALUE; }
            if (o.promoted) { o.demotePending = true; o.demoteReason = "refusal nodes=" + grid.size() + ": " + late; }
            return false;
        }
        if (p.refusal() != null) {
            if (o.claimed != null) { releaseAll(h, o.claimed); o.claimed = null; o.requestedAtEpoch = Long.MAX_VALUE; }
            if (o.promoted) { o.demotePending = true; o.demoteReason = "refusal nodes=" + grid.size() + ": " + p.refusal(); }
            return false;
        }
        long epoch = (long) EPOCH.invokeExact(h);
        if (o.claimed != null && o.claimed != p && o.claimed.sameAs(p)) {   // recomputed, unchanged: keep the claim (ledger follows the new object)
            recordClaim(grid, o.claimed, false);
            o.claimed = p;
            recordClaim(grid, p, true);
        }
        if (o.claimed != p) {
            if (o.claimed != null) releaseAll(h, o.claimed);
            if (o.promoted) {                              // new participant set: back to B until the next barrier settles
                o.demotePending = true;
                o.demoteReason = "participant set changed nodes=" + grid.size() + " positions " + (o.claimed == null ? -1 : o.claimed.size()) + "→" + p.size();
            }
            o.claimed = null;
            o.requestedAtEpoch = Long.MAX_VALUE;
            if (tick < o.retryAfterTick) return false;      // 0.10.10: back-off after a partial / refused claim set
            String nc = claimable(h, grid, p);              // 0.10.10: exclusive positions, no unknown previous owner
            if (nc != null) {
                o.retryAfterTick = tick + GridOwnership.RECHECK_TICKS;
                WorkerAdmission.REASONS.computeIfAbsent("B: no claim: " + (nc.length() > 120 ? nc.substring(0, 120) : nc), k -> new LongAdder()).increment();
                return false;
            }
            boolean dropOne = TEST_OWNERSHIP_DROP;
            for (var e : p.positions().entrySet()) {
                CLAIMED_LEVELS_EVER.add(e.getKey());   // APPFLUX-COALESCE (before the claim can be published)
                long[] pos = e.getValue();
                String[] ty = p.types().get(e.getKey());
                if (dropOne && pos.length > 1) {         // TEST-ONLY: one position never requested (as if Core refused it)
                    dropOne = false;
                    pos = java.util.Arrays.copyOfRange(pos, 1, pos.length);
                    ty = java.util.Arrays.copyOfRange(ty, 1, ty.length);
                }
                CLAIM.invokeExact(h, e.getKey(), pos, ty);
                claimRequests.increment();
            }
            o.claimed = p;
            recordClaim(grid, p, true);
            o.requestedAtEpoch = epoch;
            return false;
        }
        return o.promoted && !o.demotePending && epoch > o.requestedAtEpoch;
    }

    private static void releaseAll(Object h, GridOwnership.Participants p) throws Throwable {
        Grid g = null;
        for (var oe : OWNED.entrySet()) if (oe.getValue().claimed == p) { g = oe.getKey(); break; }
        if (g != null) recordClaim(g, p, false);
        for (var e : p.positions().entrySet()) {
            RELEASE.invokeExact(h, e.getKey(), e.getValue());
            releaseRequests.increment();
        }
    }

    /** Grids that lost all nodes give their participants back (no claim outlives its grid). */
    private static void sweep(Object h, int tick) throws Throwable {
        if (tick - lastSweepTick < GridOwnership.RECHECK_TICKS) return;
        lastSweepTick = tick;
        var it = OWNED.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            if (e.getKey().size() == 0 || e.getKey().getPivot() == null) {
                if (e.getValue().claimed != null) releaseAll(h, e.getValue().claimed);
                if (e.getValue().promoted) BusTransit.setWorkerOwned(e.getKey(), false);   // dead grid: nothing runs
                it.remove();
            }
        }
    }

    private static Set<ResourceKey<Level>> levelsOf(Grid grid) {
        long n = ((NwGrid) grid).nw$topoGen();       // 0.10.10: topology generation, not node count
        Object[] c = LEVELS.get(grid);
        if (c != null && (long) c[0] == n) {
            @SuppressWarnings("unchecked") Set<ResourceKey<Level>> s = (Set<ResourceKey<Level>>) c[1];
            return s;
        }
        Set<ResourceKey<Level>> s = new HashSet<>();
        for (IGridNode node : grid.getNodes()) {
            if (node.getLevel() != null) s.add(node.getLevel().dimension());
        }
        Set<ResourceKey<Level>> frozen = Set.copyOf(s);
        LEVELS.put(grid, new Object[] { n, frozen });
        return frozen;
    }

    /** `gridcensus allowlist` (MAIN): every grid's machine classes with role / verdict, and its last admission decision. */
    public static String allowlistCensus() {
        StringBuilder sb = new StringBuilder(GridWorkerEligibility.census());
        sb.append("\ndecisions:");
        for (Grid g : appeng.hooks.ticking.TickHandler.instance().getGridList())
            sb.append("\n grid nodes=").append(g.size()).append(" ").append(WorkerAdmission.decisionOf(g)).append(isOwned(g) ? " [promoted]" : "");
        return sb.append("\n").append(WorkerAdmission.status()).toString();
    }

    public static String status() {
        String core = "core domain: " + (handle == null ? "not opened" : "?");
        Object h = handle;
        if (h != null && STATS != null) {
            try { core = (String) STATS.invokeExact(h); } catch (Throwable ignored) {}
        }
        return "gridWorker enabled=" + ENABLED + " ownership=" + OWNERSHIP + " api=" + (SUBMIT != null) + "/" + (SUBMIT_OWNED != null)
                + " submitted=" + submitted.sum() + " owned=" + submittedOwned.sum() + " claimReq=" + claimRequests.sum() + " releaseReq="
                + releaseRequests.sum() + " ownedGrids=" + OWNED.size() + " promotions=" + promotions.sum() + " demotions=" + demotions.sum()
                + " demotionRequests=" + demotionRequests.sum() + " inline="
                + inline.sum() + " awaits=" + awaits.sum() + " ingressLocked=" + ingressLocked.sum() + " ingressContended="
                + ingressContended.sum() + " mainHops=" + mainHops.sum() + " overlapStart=" + OVERLAP_START + " startSubmitted=" + startSubmitted.sum() + " endBarriers=" + endBarriers.sum() + "\n" + DistBatch.status() + " heldFlushes=" + heldFlushes.sum() + " heldInline=" + heldInline.sum() + "\n" + TerminalSnapshot.status() + " " + craftGuardStatus() + "\n" + core + "\n" + coreDomains() + "\n" + GridWorkerEligibility.status() + "\n" + GridOwnership.status() + "\n" + HostEscape.status() + "\n" + MainService.status() + "\n" + AsyncMainDevices.status() + "\n" + CraftCalcCensus.summary() + "\n" + CraftCalcDedupe.status() + " " + IfaceFlowCensus.status() + "\n" + OwnedBlockCallbacks.status() + "\n" + BusTransit.ledger() + "\n" + (IfaceLedger.ON ? IfaceLedger.status() + "\n" : "") + (ENABLED ? LeafLocks.status() + "\n" : "") + (WriteDetector.ON ? WriteDetector.status() + "\n" : "") + (MekInterplay.ON || LockWaits.ON ? MekInterplay.status() + "\n" : "") + (PinnedEntryCensus.ON || SophLedger.ON ? PinnedEntryCensus.status() + " " + SophLedger.status() + "\n" : "") + (IfaceLedger.ON ? CraftLedger.status() + " " + CraftLoad.status() + "\n" : "") + P2PLane.status() + "\n" + CraftCalcOffMain.status() + "\n" + awaitSites() + "\n" + DeferredTickOps.status() + " transitCrafting{planned=" + BusTransit.C.craftingPlanned.sum() + " requests=" + BusTransit.craftRequests.sum() + " accepted=" + BusTransit.craftRequestsAccepted.sum() + "} inlineUnowned=" + inlineUnowned.sum() + " " + ChestGuard.waitsByClass() + " localDelegated=" + ChestGuard.localDelegated.sum() + " localServiced=" + ChestGuard.localServiced.sum() + " localLocked=" + ChestGuard.localLocked.sum() + " localScoped=" + ChestGuard.localScoped.sum() + " batchLocks=" + ChestGuard.batches.sum() + "\n" + ChestGuard.status() + "\n" + PLocks.status() + "\n" + GridPhaseGate.yieldStatus()
                + "\n" + WorkerAdmission.status() + "\nownershipVerify{verified=" + ownershipVerified.sum() + " partial=" + ownershipPartial.sum()
                + " reverifyFailed=" + ownershipReverifyFailed.sum() + " sharedPositionRefusals=" + sharedPositionRefusals.sum() + " unknownOwnerRefusals="
                + unknownOwnerRefusals.sum() + " positionsChecked=" + positionsVerified.sum() + " ledgerPositions=" + POS_OWNER.values().stream().mapToInt(java.util.Map::size).sum()
                + (TEST_OWNERSHIP_DROP ? " TEST testOwnershipDrop" : "") + " last=" + lastPartial + "}\n" + AdvCpu.status()
                + "\ndemotion reasons: " + DEMOTION_REASONS.entrySet().stream().map(e -> e.getValue().sum() + "× " + e.getKey()).toList();
    }

    private static String coreDomains() {
        try {
            return String.valueOf(Class.forName("net.nestworld.region.ExecutionDomains", true, GridWorker.class.getClassLoader())
                    .getMethod("status").invoke(null));
        } catch (Throwable t) {
            return "core ExecutionDomains: unavailable";
        }
    }
}
