package net.nestworld.compat.ae2.glue;

import appeng.api.implementations.blockentities.IChestOrDrive;
import appeng.api.networking.IGridNode;
import appeng.api.networking.IInWorldGridNodeHost;
import appeng.api.networking.security.IActionHost;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.IStorageProvider;
import appeng.api.storage.MEStorage;
import appeng.api.storage.cells.StorageCell;
import appeng.blockentity.storage.ChestBlockEntity;
import appeng.blockentity.storage.DriveBlockEntity;
import appeng.me.Grid;
import appeng.me.cells.BasicCellInventory;
import appeng.me.service.StorageService;
import appeng.menu.AEBaseMenu;
import appeng.parts.AEBasePart;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.fml.ModList;
import net.nestworld.compat.ae2.diag.mixin.ChestDiagAccessor;
import net.nestworld.compat.ae2.diag.mixin.DriveDiagAccessor;
import net.nestworld.compat.ae2.diag.mixin.EnergyServiceDiagAccessor;
import net.nestworld.compat.ae2.diag.mixin.NetworkStorageDiagAccessor;
import net.nestworld.compat.ae2.diag.mixin.ProviderStateDiagAccessor;
import net.nestworld.compat.ae2.diag.mixin.StorageServiceDiagAccessor;

/**
 * AE2-NETDIAG-001: read-only snapshot of the AE2 network around a player or a position, for the player bug report
 * (Core section {@code report.ae2.netdiag}, bound reflectively) and {@code /nwcompatae2 netdiag}.
 *
 * <p>Thread-safety scheme (MAIN only; never an unbounded wait):
 * <ul>
 *   <li>always (no lock): addon state, counters, target identification, thread names;</li>
 *   <li>grid structure, power flags, StorageService provider states, NetworkStorage mounts, cached inventory, drive/chest
 *       slots: only while holding the grid's P(G) (the addon's phase/topology/staging gate), taken with a 30 ms deadline
 *       (tryLock only when this thread is inside a kernel section or holds another P); a grid phase active on another
 *       thread in a yield gap counts as busy. Busy ⇒ {@code error=grid_busy} with the holder;</li>
 *   <li>NetworkStorage.priorityInventory is read only when its mount queue is empty: every producer of queued mount
 *       operations holds P(G), so with P(G) held and no queue no flush can mutate it;</li>
 *   <li>cell contents (top item ids) only when every NetworkStorage insert/extract is serialised by P(G) (grid-worker
 *       ingress active); otherwise {@code cellContents=no_safe_exclusion} and only the cell's primitive counters.</li>
 * </ul>
 * Energy getters are kernel-guarded entries (they may block on domain locks), so stored power is read from fields.
 *
 * <p>Output: binding NBT schema 1 agreed with the Integrity report page ({@code schema, error, errorDetail, verdict,
 * threads, addon, target, grid, storage{mounts, hosts, cached, providers}, counters}); keys that cannot be filled are
 * omitted. Extra diagnostic keys (exclusion, tookUs, mountsInUse, queuedMountOps, wasOnline, ...) are additive.
 */
public final class NetDiag {
    private NetDiag() {}

    public static final String SECTION_ID = "report.ae2.netdiag";
    static final long LOCK_BUDGET_NS = TimeUnit.MILLISECONDS.toNanos(30);
    static final int MAX_HOSTS = 64, MAX_MOUNTS = 64, MAX_PROVIDERS = 64;
    static volatile boolean sectionRegistered;

    // ------------------------------------------------------------------ registration (reflective, optional)

    @SuppressWarnings("unchecked")
    public static void registerSection() {
        try {
            Class<?> c = Class.forName("net.nestworld.inspect.InspectorSections", true, NetDiag.class.getClassLoader());
            c.getMethod("register", String.class, int.class, BiFunction.class)
                    .invoke(null, SECTION_ID, 2, (BiFunction<MinecraftServer, CompoundTag, CompoundTag>) NetDiag::snapshot);
            sectionRegistered = true;
            Ae2Compat.LOG.info("[nestworld-compat-ae2] report section {} registered", SECTION_ID);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError absent) {
            Ae2Compat.LOG.info("[nestworld-compat-ae2] Core has no InspectorSections registry: report section {} disabled", SECTION_ID);
        } catch (Throwable t) {
            Ae2Compat.LOG.info("[nestworld-compat-ae2] report section {} not registered: {}", SECTION_ID, t.toString());
        }
    }

    // ------------------------------------------------------------------ journal helper (called under P(G) / in phase)

    /** Mount count of a storage host's provider state; -1 when not observed (journal off, not a storage host). */
    public static int mountCount(StorageService svc, IGridNode node) {
        try {
            if (node == null || !(node.getOwner() instanceof IChestOrDrive) || !DiagJournal.active()) return -1;
            if (!((Object) svc instanceof StorageServiceDiagAccessor a)) return -1;
            Object ps = a.nw$diagNodeProviders().get(node);
            return ps instanceof ProviderStateDiagAccessor p ? p.nw$diagInventories().size() : 0;
        } catch (Throwable t) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ snapshot (binding schema 1, see the class doc)

    public static final int SCHEMA = 1;

    public static CompoundTag snapshot(MinecraftServer server, CompoundTag args) {
        CompoundTag out = new CompoundTag();
        out.putInt("schema", SCHEMA);
        long t0 = System.nanoTime();
        ListTag verdict = new ListTag();
        CompoundTag threads = new CompoundTag();
        threads.putString("gridThread", "unknown");
        threads.putString("menuThread", "unknown");
        threads.putString("snapshotThread", Thread.currentThread().getName());
        try {
            out.put("addon", addon());
            out.put("counters", counters());
            out.put("threads", threads);
            if (server == null || Thread.currentThread() != server.getRunningThread()) {
                error(out, "exception", "not on the server main thread");
                return out;
            }
            body(server, args == null ? new CompoundTag() : args, out, threads, verdict);
        } catch (Throwable t) {
            error(out, "exception", String.valueOf(t));
        } finally {
            out.put("verdict", verdict);
            out.putLong("tookUs", (System.nanoTime() - t0) / 1000);
        }
        return out;
    }

    private static void error(CompoundTag out, String code, String detail) {
        if (out.contains("error")) return;                 // first error wins
        out.putString("error", code);
        out.putString("errorDetail", detail == null ? "" : detail.length() > 500 ? detail.substring(0, 500) : detail);
    }

    private static void body(MinecraftServer server, CompoundTag args, CompoundTag out, CompoundTag threads, ListTag verdict) {
        CompoundTag addon = out.getCompound("addon");
        boolean pinned = addon.getByte("ae2Pinned") != 0;
        if (addon.getByte("selfPinned") != 0) {
            int n = addon.getList("selfPinnedNamespaces", Tag.TAG_STRING).size();
            String r = addon.getString("selfPinReason");
            if ("DEGRADED".equals(r)) {
                verdict.add(v("AE2_SELF_PINNED_DEGRADED " + n
                        + " namespaces (manifest not eligible: the addon keeps the AE2 ecosystem on the main thread for this run)"));
            } else if ("GRID_WORKER_FALLBACK".equals(r)) {
                verdict.add(v("AE2_SELF_PINNED_GRID_WORKER_FALLBACK " + n + " namespaces (information: the grid worker runs the AE2"
                        + " networks it owns off the main thread; everything else of AE2 stays on the main thread, as intended)"));
            } else {
                verdict.add(v("AE2_SELF_PINNED_NO_PARALLEL_MODE " + n + " namespaces (information: AE2 runs on the main thread, as"
                        + " intended; the faster parallel AE2 mode is not switched on on this server)"));
            }
        } else if (!pinned && addon.contains("selfPinDisabledBy")) {
            verdict.add(v("AE2_NOT_PINNED_SELF_PIN_DISABLED (" + addon.getString("selfPinDisabledBy") + "): AE2 is off the main thread"
                    + " without the grid worker; known to break formation planes and storage consistency — experiments only"));
        } else if ("DEGRADED".equals(addon.getString("kernelMode")) && !pinned) {
            verdict.add(v("KERNEL_DEGRADED_AND_AE2_NOT_PINNED"));
        }
        if ("NOT_ELIGIBLE".equals(addon.getString("manifest"))) {
            verdict.add(v("MANIFEST_NOT_ELIGIBLE " + addon.getList("mismatches", Tag.TAG_COMPOUND).size() + " mismatch(es)"));
        }
        long stDropped = Ae2Compat.COUNTERS.stDropped.sum(), stStale = Ae2Compat.COUNTERS.stStale.sum();
        if (stDropped + stStale > 0) verdict.add(v("STATE_CALLBACKS_NOT_DELIVERED dropped=" + stDropped + " stale=" + stStale
                + " (node state callbacks to drives/chests may be missing)"));
        long tdUnload = Ae2Compat.COUNTERS.tdDropOnUnloadOrStop.sum();
        if (tdUnload > 0) verdict.add(v("CLUSTER_TEARDOWN_DROPPED_ON_UNLOAD " + tdUnload + " crafting CPU teardown(s) dropped their"
                + " inventory on chunk unload / server stop (stock AE2 never does; possible dupe: see AE2-TEARDOWN-OVERRIDE-001)"));

        // ---- resolve player / position
        ServerPlayer player = args.hasUUID("player") ? server.getPlayerList().getPlayer(args.getUUID("player")) : null;
        ServerLevel level = null;
        if (args.contains("dim", Tag.TAG_STRING)) {
            ResourceLocation rl = ResourceLocation.tryParse(args.getString("dim"));
            if (rl != null) level = server.getLevel(ResourceKey.create(Registries.DIMENSION, rl));
        }
        if (level == null && player != null) level = player.serverLevel();
        BlockPos pos = args.contains("x") ? new BlockPos(args.getInt("x"), args.getInt("y"), args.getInt("z"))
                : player != null ? player.blockPosition() : null;
        int radius = Math.max(1, Math.min(64, args.contains("radius") ? args.getInt("radius") : 32));
        boolean explicitPos = args.getBoolean("explicitPos");

        // ---- target: the open AE2 menu, else the node at / nearest to the position
        CompoundTag target = new CompoundTag();
        out.put("target", target);
        IGridNode node = null;
        if (player != null && !explicitPos && player.containerMenu instanceof AEBaseMenu menu) {
            target.putString("kind", "menu");
            target.putString("menuClass", menu.getClass().getName());
            Object host = menu.getTarget();
            BlockEntity hostBe = null;
            if (host instanceof AEBasePart part) {
                target.putString("partClass", part.getClass().getName());
                target.putString("side", String.valueOf(part.getSide()));
                hostBe = part.getBlockEntity();
            } else if (host instanceof BlockEntity be) {
                hostBe = be;
            }
            if (hostBe != null) {
                xyz(target, hostBe.getBlockPos());
                if (hostBe.getLevel() != null) target.putString("dim", hostBe.getLevel().dimension().location().toString());
            }
            if (host instanceof IActionHost ah) node = ah.getActionableNode();
        }
        String[] lastMenu = player == null ? null : DiagJournal.LAST_MENU.get(player.getUUID());
        if (lastMenu != null) threads.putString("menuThread", lastMenu[1]);
        if (node == null && level != null && pos != null) node = nearest(level, pos, radius, target);
        if (level != null && !target.contains("dim")) target.putString("dim", level.dimension().location().toString());
        if (node == null) {
            error(out, "no_grid", pos == null ? "no player position and no coordinates" : "no AE2 grid node within " + radius + " blocks");
            return;
        }
        if (!(node.getGrid() instanceof Grid grid)) {
            error(out, "no_grid", "the target node has no grid");
            return;
        }

        // ---- thread facts (volatile fields / concurrent map: no lock needed)
        NwGrid nw = (NwGrid) grid;
        Thread owner = GridPhaseGate.phaseOwner(grid);
        String gridThread = owner != null ? owner.getName() : nw.nw$lastPhaseThread();
        if (gridThread != null) threads.putString("gridThread", gridThread);
        if (nw.nw$lastPhaseThread() != null) threads.putLong("gridThreadAgoMs", System.currentTimeMillis() - nw.nw$lastPhaseMillis());
        if (lastMenu != null && gridThread != null && !lastMenu[1].equals(gridThread)) {
            verdict.add(v("GRID_THREAD_DIFFERS_FROM_MENU_THREAD grid=" + gridThread + " menu=" + lastMenu[1]));
        }

        // ---- AE2-UNPIN-001 model A state of the target grid (MAIN reads; no lock needed)
        CompoundTag ma = new CompoundTag();
        out.put("modelA", ma);
        ma.putByte("gridWorker", (byte) (GridWorker.ENABLED ? 1 : 0));
        ma.putByte("ownedByWorker", (byte) (GridWorker.isOwned(grid) ? 1 : 0));
        String gv = GridOwnership.verdictFor(grid);
        if (gv != null) ma.putString("ownershipVerdict", gv);
        ma.putString("lastRefusalAnyGrid", GridOwnership.lastRefusal);
        ma.putInt("mainServicedNeighbours(lastComputation)", GridOwnership.lastMainServiced);
        ma.putInt("guardedInventories(lastComputation)", GridOwnership.lastChestGuarded);
        ma.putString("lateStorageBus", LateNeighbours.status());
        ma.putInt("blockCbQueuePendingThisGrid", OwnedBlockCallbacks.pendingFor(grid));
        ma.putString("blockCbQueue", "on=" + OwnedBlockCallbacks.QUEUE + " queued=" + OwnedBlockCallbacks.queued.sum()
                + " drainedPhaseStart=" + OwnedBlockCallbacks.drainedPhase.sum() + " drainedMain=" + OwnedBlockCallbacks.drainedMain.sum()
                + " stale=" + OwnedBlockCallbacks.queuedStale.sum() + " pending=" + OwnedBlockCallbacks.pendingTotal()
                + " maxLatencyTicks=" + OwnedBlockCallbacks.qMaxLat);
        if (GridWorker.ENABLED && !GridWorker.isOwned(grid))
            verdict.add(v("GRID_NOT_ON_WORKER: " + (gv == null ? "not computed (inline / not eligible: " + GridWorkerEligibility.status() + ")" : gv)));

        // ---- exclusion
        boolean ingress = GridWorker.ingressActive();
        String mode = "kernel=" + Ae2Compat.KERNEL.mode() + " ae2Pinned=" + pinned + " gridWorker=" + GridWorker.ENABLED
                + " ingressSerialized=" + ingress;
        CompoundTag excl = new CompoundTag();
        out.put("exclusion", excl);
        excl.putString("scheme", ingress ? "P(G)+workerIngress" : "P(G)-structural");
        excl.putString("mode", mode);
        if (!(grid.getStorageService() instanceof StorageServiceDiagAccessor)) {
            error(out, "exception", "diagnostics mixins not applied (addon inactive or -Dnestworld.compatAe2.netdiag=false)");
            return;
        }
        ReentrantLock p = nw.nw$p();
        long lockStart = System.nanoTime();
        String busy = acquire(grid, p, lockStart + LOCK_BUDGET_NS);
        excl.putLong("waitUs", (System.nanoTime() - lockStart) / 1000);
        if (busy != null) {
            Thread o = GridPhaseGate.phaseOwner(grid);
            error(out, "grid_busy", busy + (o != null ? "; phase owner " + o.getName() : "; holder: topology/ingress/staging")
                    + "; queued " + p.getQueueLength());
            return;
        }
        try {
            readGrid(grid, pos, ingress, out, verdict);
        } catch (Throwable t) {
            error(out, "exception", "read failed: " + t);
        } finally {
            PLocks.released();
            p.unlock();
        }
        if (out.getCompound("storage").getBoolean("contentsWithheld")) {
            out.getCompound("storage").remove("contentsWithheld");
            error(out, "no_safe_exclusion", "cell contents (status/top items of non-basic cells) withheld: NetworkStorage insert/extract "
                    + "is not serialised by P(G) in this mode (" + mode + "); structural data above was read under P(G)");
        }
    }

    /** null on success (P(G) held, PLocks accounted), else why not. Bounded: at most until {@code deadline}. */
    private static String acquire(Grid g, ReentrantLock p, long deadline) {
        if (p.isHeldByCurrentThread()) {
            p.lock();                                  // reentrant level: never blocks
            PLocks.acquired();
            return null;
        }
        boolean ok;
        if (Ae2Compat.KERNEL.inSection() || PLocks.holdsAny()) {
            ok = p.tryLock();                          // lock order P → T0 → domains / cross-grid rule: never wait here
        } else {
            try {
                long rem = deadline - System.nanoTime();
                ok = rem > 0 && p.tryLock(rem, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "interrupted";
            }
        }
        if (!ok) return "P(G) not available within 30 ms";
        if (GridPhaseGate.phaseActiveElsewhere(g)) {   // a phase yield gap of another thread: not a safe point
            p.unlock();
            return "phase active on another thread (yield gap)";
        }
        PLocks.acquired();
        return null;
    }


    // ------------------------------------------------------------------ under P(G)

    private static void readGrid(Grid grid, BlockPos around, boolean ingress, CompoundTag out, ListTag verdict) {
        CompoundTag g = new CompoundTag();
        out.put("grid", g);
        g.putString("id", DiagJournal.gridId(grid));
        g.putLong("nodes", grid.size());
        var energy = grid.getEnergyService();
        boolean powered = energy.isNetworkPowered();
        g.putByte("powered", (byte) (powered ? 1 : 0));
        if (energy instanceof EnergyServiceDiagAccessor ea) {
            double last = ea.nw$diagLastStoredPower();       // field read: getStoredPower() is a kernel-guarded entry
            if (last >= 0) g.putDouble("storedPower", last);   // -1 until AE2 publishes a value
        }
        g.putDouble("idleDraw", energy.getIdlePowerUsage());
        var pathing = grid.getPathingService();
        boolean booting = pathing.isNetworkBooting();
        g.putByte("booting", (byte) (booting ? 1 : 0));
        g.putString("controller", String.valueOf(pathing.getControllerState()));
        g.putString("channelMode", String.valueOf(pathing.getChannelMode()));
        if (!powered) verdict.add(v("GRID_UNPOWERED"));
        if (booting) verdict.add(v("GRID_BOOTING"));

        StorageService svc = (StorageService) grid.getStorageService();
        StorageServiceDiagAccessor sa = (StorageServiceDiagAccessor) svc;
        NetworkStorageDiagAccessor ns = (NetworkStorageDiagAccessor) (Object) sa.nw$diagStorage();
        CompoundTag storage = new CompoundTag();
        out.put("storage", storage);

        // network storage: what is actually mounted (read only with an empty mount queue, see the class doc)
        List<Object> queue = ns.nw$diagQueuedOperations();
        boolean inUse = ns.nw$diagMountsInUse();
        storage.putByte("mountsInUse", (byte) (inUse ? 1 : 0));
        storage.putLong("queuedMountOps", queue == null ? 0 : queue.size());
        IdentityHashMap<MEStorage, Integer> mounted = null;
        if (queue != null) {
            verdict.add(v("NETWORK_STORAGE_QUEUE_PENDING " + queue.size() + " mount op(s) queued, mountsInUse=" + inUse
                    + " (applied only when the in-flight insert/extract finishes)"));
        } else {
            mounted = new IdentityHashMap<>();
            for (var e : ns.nw$diagPriorityInventory().entrySet()) for (MEStorage m : e.getValue()) mounted.put(m, e.getKey());
        }
        if (inUse) verdict.add(v("NETWORK_STORAGE_IN_USE_DURING_SNAPSHOT (an insert/extract runs on another thread now, or the flag is stuck)"));

        // provider states vs network mounts
        ListTag mounts = new ListTag();
        IdentityHashMap<MEStorage, Boolean> claimed = new IdentityHashMap<>();
        List<Object> states = new ArrayList<>(sa.nw$diagNodeProviders().values());
        states.addAll(sa.nw$diagGlobalProviders());
        for (Object o : states) {
            if (!(o instanceof ProviderStateDiagAccessor ps)) continue;
            IStorageProvider prov = ps.nw$diagProvider();
            BlockEntity pbe = hostBe(prov);
            int missing = 0;
            for (MEStorage inv : ps.nw$diagInventories()) {
                claimed.put(inv, Boolean.TRUE);
                boolean in = mounted != null && mounted.containsKey(inv);
                if (mounted != null && !in) missing++;
                if (in && mounts.size() < MAX_MOUNTS) mounts.add(mount(prov, pbe, inv, mounted.get(inv)));
            }
            if (missing > 0) {
                verdict.add(v("MOUNT_LOST " + (prov == null ? "?" : prov.getClass().getSimpleName()) + " " + posStr(pbe)
                        + ": provider state holds " + missing + " inventory(ies) that are not in the network storage"));
            }
        }
        if (mounted != null) {
            int orphans = 0;
            for (var e : mounted.entrySet()) {
                if (claimed.containsKey(e.getKey())) continue;
                orphans++;
                if (mounts.size() < MAX_MOUNTS) mounts.add(mount(null, null, e.getKey(), e.getValue()));
            }
            if (orphans > 0) verdict.add(v("ORPHAN_MOUNTS " + orphans + " mount(s) in the network storage owned by no provider state"));
            storage.putLong("networkMounts", mounted.size());
        }
        storage.put("mounts", mounts);

        // cached inventory (written only by the storage phase, under P(G))
        KeyCounter cachedInv = svc.getCachedInventory();
        long total = 0;
        for (var e : cachedInv) total += e.getLongValue();
        CompoundTag cached = new CompoundTag();
        cached.putLong("types", cachedInv.size());
        cached.putLong("count", total);
        storage.put("cached", cached);
        // 0.9.10: top-20 of the cached inventory (same P(G) exclusion as the totals above)
        List<Map.Entry<AEKey, Long>> all = new ArrayList<>();
        for (var e : cachedInv) all.add(Map.entry(e.getKey(), e.getLongValue()));
        all.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        ListTag top = new ListTag();
        for (int i = 0; i < all.size() && i < 20; i++) {
            CompoundTag t = new CompoundTag();
            t.putString("item", String.valueOf(all.get(i).getKey().getId()));
            t.putString("nbtHash", DiagJournal.nbtHash(all.get(i).getKey()));
            t.putLong("count", all.get(i).getValue());
            top.add(t);
        }
        storage.put("top", top);

        // 0.9.10: hosts of this grid whose block callbacks were deferred to another domain in the last 5 minutes
        int deferredHosts = 0;
        long lastDeferred = 0;
        java.util.Set<Long> seenHosts = new java.util.HashSet<>();
        for (IGridNode n : grid.getNodes()) {
            BlockEntity be = hostBe(n.getOwner());
            if (be == null || !seenHosts.add(be.getBlockPos().asLong())) continue;
            long t = DiagWindows.deferredWithinWindow(be.getLevel(), be.getBlockPos().asLong());
            if (t > 0) {
                deferredHosts++;
                lastDeferred = Math.max(lastDeferred, t);
            }
        }
        if (deferredHosts > 0) {
            storage.putLong("hostsWithDeferredBlockCallbacks5m", deferredHosts);
            storage.putLong("lastDeferredBlockCallbackAgoMs", System.currentTimeMillis() - lastDeferred);
        }

        // storage hosts (drives / ME chests, nearest first) and other storage providers on the grid
        List<Object[]> hosts = new ArrayList<>();      // {distance, IChestOrDrive, BlockEntity, IGridNode}
        ListTag providers = new ListTag();
        int planes = 0;
        for (IGridNode n : grid.getNodes()) {
            Object ow = n.getOwner();
            if (ow instanceof IChestOrDrive cd && ow instanceof BlockEntity be) {
                hosts.add(new Object[] { around == null ? 0d : be.getBlockPos().distSqr(around), cd, be, n });
            } else if (ow instanceof IStorageProvider) {
                if (ow.getClass().getName().contains("FormationPlane")) planes++;
                if (providers.size() < MAX_PROVIDERS) {
                    CompoundTag o = new CompoundTag();
                    o.putString("provider", ow.getClass().getName());
                    BlockEntity be = hostBe(ow);
                    if (be != null) xyz(o, be.getBlockPos());
                    if (ow instanceof AEBasePart part) o.putString("side", String.valueOf(part.getSide()));
                    if (ow instanceof appeng.helpers.IPriorityHost ph) o.putLong("priority", ph.getPriority());
                    o.putByte("active", (byte) (n.isActive() ? 1 : 0));
                    if (ow instanceof FormationPlaneDiag fd) {
                        o.putString("placeBlock", fd.nw$diagPlaceBlock() ? "PLACE_AS_BLOCK" : "DROP_AS_ITEM");
                        Boolean blocked = fd.nw$diagBlocked();
                        if (blocked != null) o.putByte("blocked", (byte) (blocked ? 1 : 0));
                        if (fd.nw$diagLastResult() != null) {
                            o.putString("lastResult", fd.nw$diagLastResult());
                            o.putString("lastReason", String.valueOf(fd.nw$diagLastReason()));
                            o.putLong("lastResultTick", fd.nw$diagLastResultTick());
                            o.putLong("notPlacedInARow", fd.nw$diagNotPlaced());
                        }
                        String lr = fd.nw$diagLastResult();
                        boolean rejecting = "REJECTED".equals(lr) || "NO_SPACE".equals(lr)
                                || (Boolean.TRUE.equals(blocked) && fd.nw$diagNotPlaced() > 0);   // blocked right after a placement is normal
                        if (rejecting && deferredHosts > 0) {
                            verdict.add(v("FORMATION_PLANE_BLOCKED_CALLBACK_DEFERRED " + posStr(hostBe(ow)) + " " + ((AEBasePart) ow).getSide()
                                    + ": the formation plane " + (Boolean.TRUE.equals(blocked) ? "is marked 'target occupied' (blocked)"
                                    : "last refused to place (" + lr + ")") + ", and the 'neighbour changed' signal that clears this is "
                                    + "being delivered late: " + deferredHosts + " AE2 block(s) of this network had their block update "
                                    + "handed to another thread in the last 5 minutes (last " + (System.currentTimeMillis() - lastDeferred) / 1000
                                    + " s ago). Typical cause: AE2 not pinned to the main thread. Effect: items meant to be placed may go "
                                    + "into other network storage instead, or the plane stops placing"));
                        }
                        if (fd.nw$diagNotPlaced() >= 3) {
                            verdict.add(v("FORMATION_PLANE_NOT_PLACING " + posStr(hostBe(ow)) + " " + ((AEBasePart) ow).getSide()
                                    + ": last result " + fd.nw$diagLastResult() + " (" + fd.nw$diagLastReason() + "), "
                                    + fd.nw$diagNotPlaced() + " attempts in a row placed nothing"));
                        } else if (Boolean.TRUE.equals(blocked) && fd.nw$diagNotPlaced() > 0) {   // blocked right after a placement is normal
                            verdict.add(v("FORMATION_PLANE_BLOCKED " + posStr(hostBe(ow)) + " " + ((AEBasePart) ow).getSide()
                                    + ": placement strategy blocked flag set (cleared only by a neighbour update of the target)"));
                        }
                    }
                    providers.add(o);
                }
            }
        }
        hosts.sort((a, b) -> Double.compare((double) a[0], (double) b[0]));
        ListTag hostList = new ListTag();
        long cellItemsTotal = 0;
        int cellsMountedWithItems = 0;
        boolean withheld = false;
        for (int i = 0; i < hosts.size() && i < MAX_HOSTS; i++) {
            IChestOrDrive cd = (IChestOrDrive) hosts.get(i)[1];
            BlockEntity be = (BlockEntity) hosts.get(i)[2];
            IGridNode n = (IGridNode) hosts.get(i)[3];
            CompoundTag h = new CompoundTag();
            h.putString("block", String.valueOf(BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock())));
            xyz(h, be.getBlockPos());
            boolean active = n.isActive(), nodePowered = n.isPowered(), channel = n.meetsChannelRequirements(), online = n.isOnline();
            h.putByte("active", (byte) (active ? 1 : 0));
            h.putByte("powered", (byte) (nodePowered ? 1 : 0));
            h.putByte("channel", (byte) (channel ? 1 : 0));
            Boolean wasOnline = be instanceof DriveDiagAccessor d ? (Boolean) d.nw$diagWasOnline()
                    : be instanceof ChestDiagAccessor c ? (Boolean) c.nw$diagWasOnline() : null;
            if (wasOnline != null) h.putByte("wasOnline", (byte) (wasOnline ? 1 : 0));
            if (!active) verdict.add(v("DRIVE_NODE_INACTIVE " + posStr(be) + ": " + (!nodePowered ? "no power" : !channel ? "no channel" : "inactive")));
            if (wasOnline != null && wasOnline != online) {
                verdict.add(v("HOST_STATE_STALE " + posStr(be) + ": node online=" + online + " but host wasOnline=" + wasOnline
                        + " (node state callback not applied; mounts follow wasOnline)"));
            }
            ListTag slots = new ListTag();
            for (int s = 0; s < cd.getCellCount(); s++) {
                ItemStack stack = cellStack(be, s);
                if (stack == null || stack.isEmpty()) continue;
                CompoundTag st = new CompoundTag();
                st.putLong("slot", s);
                st.putString("cell", String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem())));
                MEStorage watcher = cd.getCellInventory(s);
                StorageCell cell = cd.getOriginalCellInventory(s);
                long count = -1;
                if (cell instanceof BasicCellInventory bc) {          // primitive counters: plain field reads
                    count = bc.getStoredItemCount();
                    st.putString("status", String.valueOf(bc.getStatus()));
                    st.putLong("types", bc.getStoredItemTypes());
                    st.putLong("count", count);
                } else if (cell != null && ingress) {
                    st.putString("status", String.valueOf(cell.getStatus()));
                }
                if (cell != null) {
                    if (ingress) st.put("top", top5(cell));
                    else withheld = true;
                }
                if (mounted != null) {
                    boolean in = watcher != null && mounted.containsKey(watcher);
                    st.putByte("mounted", (byte) (in ? 1 : 0));
                    if (!in && online) {
                        verdict.add(v("CELL_NOT_MOUNTED " + shortBlock(be) + " " + posStr(be) + " slot " + s + ": "
                                + (count >= 0 ? count + " items in cell" : "cell present") + ", not in network storage"));
                    }
                    if (in && count > 0) cellsMountedWithItems++;
                }
                if (count > 0) cellItemsTotal += count;
                slots.add(st);
            }
            h.put("slots", slots);
            hostList.add(h);
        }
        storage.put("hosts", hostList);
        storage.put("providers", providers);
        if (withheld) storage.putBoolean("contentsWithheld", true);
        if (planes > 0 && mounted != null && cellsMountedWithItems == 0 && onlyPlanes(mounted.keySet())) {
            verdict.add(v("ONLY_STORAGE_IS_FORMATION_PLANE: the network storage has only formation plane mounts; inserts go into the world"));
        }
        if (cellItemsTotal > 0 && total == 0) verdict.add(v("CACHED_INVENTORY_EMPTY_BUT_CELLS_HOLD " + cellItemsTotal + " items"));
    }

    private static CompoundTag mount(IStorageProvider prov, BlockEntity pbe, MEStorage inv, Integer priority) {
        CompoundTag m = new CompoundTag();
        m.putString("provider", prov != null ? prov.getClass().getName() : "?(" + inv.getClass().getName() + ")");
        if (pbe != null) xyz(m, pbe.getBlockPos());
        if (prov instanceof AEBasePart part) m.putString("side", String.valueOf(part.getSide()));
        if (priority != null) m.putLong("priority", priority);
        String host = DiagJournal.hostOf(inv);
        if (host != null) m.putString("host", host);
        if (inv instanceof appeng.me.storage.DriveWatcher dw && dw.getCell() instanceof BasicCellInventory bc) {
            m.putLong("types", bc.getStoredItemTypes());
            m.putLong("count", bc.getStoredItemCount());
        }
        return m;
    }

    private static boolean onlyPlanes(java.util.Set<MEStorage> mounts) {
        if (mounts.isEmpty()) return false;
        for (MEStorage m : mounts) if (!m.getClass().getName().contains("FormationPlane")) return false;
        return true;
    }

    private static ItemStack cellStack(BlockEntity be, int slot) {
        if (be instanceof DriveBlockEntity d) return d.getInternalInventory().getStackInSlot(slot);
        if (be instanceof ChestBlockEntity c) return c.getCell();
        return null;
    }

    /** Top-5 item ids by amount (only with full ingress exclusion). */
    private static ListTag top5(StorageCell cell) {
        ListTag l = new ListTag();
        KeyCounter kc = new KeyCounter();
        cell.getAvailableStacks(kc);
        List<Map.Entry<AEKey, Long>> all = new ArrayList<>();
        for (var e : kc) all.add(Map.entry(e.getKey(), e.getLongValue()));
        all.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        for (int i = 0; i < all.size() && i < 5; i++) l.add(StringTag.valueOf(String.valueOf(all.get(i).getKey().getId())));
        return l;
    }

    private static BlockEntity hostBe(Object owner) {
        if (owner instanceof BlockEntity be) return be;
        if (owner instanceof AEBasePart part) return part.getBlockEntity();
        return null;
    }

    private static String shortBlock(BlockEntity be) {
        String id = String.valueOf(BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()));
        int c = id.indexOf(':');
        return c >= 0 ? id.substring(c + 1) : id;
    }

    // ------------------------------------------------------------------ nearest node (no grid state read)

    private static IGridNode nearest(ServerLevel level, BlockPos pos, int radius, CompoundTag target) {
        IGridNode best = null;
        BlockEntity bestBe = null;
        double bestD = Double.MAX_VALUE;
        int r2 = radius * radius;
        for (int cx = (pos.getX() - radius) >> 4; cx <= (pos.getX() + radius) >> 4; cx++) {
            for (int cz = (pos.getZ() - radius) >> 4; cz <= (pos.getZ() + radius) >> 4; cz++) {
                LevelChunk ch = level.getChunkSource().getChunkNow(cx, cz);
                if (ch == null) continue;
                Object[] bes;
                try {
                    bes = ch.getBlockEntities().values().toArray();
                } catch (RuntimeException concurrent) {
                    continue;
                }
                for (Object o : bes) {
                    if (!(o instanceof IInWorldGridNodeHost h) || !(o instanceof BlockEntity be)) continue;
                    double d = be.getBlockPos().distSqr(pos);
                    if (d > r2 || d >= bestD) continue;
                    IGridNode n = h.getGridNode(null);
                    if (n == null) for (Direction dir : Direction.values()) if ((n = h.getGridNode(dir)) != null) break;
                    if (n == null) continue;
                    bestD = d;
                    best = n;
                    bestBe = be;
                }
            }
        }
        if (best != null) {
            target.putString("kind", "nearest");
            target.putString("hostClass", bestBe.getClass().getName());
            xyz(target, bestBe.getBlockPos());
        }
        return best;
    }

    // ------------------------------------------------------------------ thread-safe parts

    private static final java.util.regex.Pattern MISMATCH =
            java.util.regex.Pattern.compile("mod=(\\S+) version=(\\S+).*?(?:audited=(\\[.*\\]))?$");

    private static CompoundTag addon() {
        CompoundTag a = new CompoundTag();
        a.putString("version", modVersion("nestworld_compat_ae2"));
        a.putString("core", modVersion("forge"));
        a.putString("gate", Ae2CompatMixinPlugin.isActive() ? "PASS" : "FAIL");
        a.putString("manifest", Ae2Compat.manifestEligible ? "ELIGIBLE" : "NOT_ELIGIBLE");
        ListTag mm = new ListTag();
        for (String s : Ae2Compat.manifestProblems) {
            if (mm.size() >= 32) break;
            var m = MISMATCH.matcher(s);
            CompoundTag t = new CompoundTag();
            if (m.find()) {
                t.putString("mod", m.group(1));
                t.putString("actual", m.group(2));
                t.putString("audited", m.group(3) == null ? "" : m.group(3));
            } else {
                t.putString("mod", "?");
                t.putString("actual", s.length() > 200 ? s.substring(0, 200) : s);
                t.putString("audited", "");
            }
            mm.add(t);
        }
        a.put("mismatches", mm);
        a.putString("kernelMode", String.valueOf(Ae2Compat.KERNEL.mode()));
        String reason = Ae2Compat.KERNEL.modeReason;
        if (reason != null) a.putString("kernelReason", reason.length() > 300 ? reason.substring(0, 300) : reason);
        if (Ae2Compat.KERNEL.modeSinceMillis != 0) {
            a.putLong("kernelModeAgoMs", System.currentTimeMillis() - Ae2Compat.KERNEL.modeSinceMillis);
            a.putString("kernelModeThread", String.valueOf(Ae2Compat.KERNEL.modeThread));
        }
        CompoundTag flags = new CompoundTag();
        for (String k : new TreeMap<>(System.getProperties()).keySet().stream().map(String::valueOf).toList()) {
            if (k.startsWith("nestworld.") && !k.startsWith("nestworld.config.") && flags.size() < 48) flags.putString(k, System.getProperty(k));
        }
        a.put("flags", flags);
        a.putByte("gridWorkerIngress", (byte) (GridWorker.ingressActive() ? 1 : 0));
        pins(a);
        // AE2-MAINTHREAD-SELFPIN-001
        a.putByte("selfPinned", (byte) (MainThreadSelfPin.active() ? 1 : 0));
        if (MainThreadSelfPin.reason != null) a.putString("selfPinReason", MainThreadSelfPin.reason.name());
        a.putInt("selfPinAlreadyPinned", MainThreadSelfPin.alreadyPinned.size());
        if (MainThreadSelfPin.active()) {
            ListTag sp = new ListTag();
            for (String ns : MainThreadSelfPin.pinned) if (sp.size() < 64) sp.add(StringTag.valueOf(ns));
            a.put("selfPinnedNamespaces", sp);
            a.putString("selfPinApi", String.valueOf(MainThreadSelfPin.api));
            a.putByte("selfPinPersisted", (byte) (MainThreadSelfPin.persisted ? 1 : 0));
        }
        String off = MainThreadSelfPin.disabledBy();
        if (off != null) a.putString("selfPinDisabledBy", off);
        return a;
    }

    /** True when AE2 is pinned to MAIN (namespace pin, or both drive and cable bus BE pins); null when unknown. */
    static Boolean ae2Pinned() {
        try {
            ClassLoader cl = NetDiag.class.getClassLoader();
            Class<?> sys = Class.forName("net.nestworld.region.NestworldRegionSystem", true, cl);
            Object pins = sys.getMethod("getPins").invoke(sys.getMethod("get").invoke(null));
            @SuppressWarnings("unchecked") List<String> mods = (List<String>) pins.getClass().getMethod("modList").invoke(pins);
            var isBe = pins.getClass().getMethod("isBePinned", String.class);
            return mods.contains("ae2") || ((boolean) isBe.invoke(pins, "ae2:drive") && (boolean) isBe.invoke(pins, "ae2:cable_bus"));
        } catch (Throwable t) {
            return null;
        }
    }

    private static void pins(CompoundTag a) {
        try {
            ClassLoader cl = NetDiag.class.getClassLoader();
            Class<?> sys = Class.forName("net.nestworld.region.NestworldRegionSystem", true, cl);
            Object pins = sys.getMethod("getPins").invoke(sys.getMethod("get").invoke(null));
            @SuppressWarnings("unchecked") List<String> mods = (List<String>) pins.getClass().getMethod("modList").invoke(pins);
            var isBe = pins.getClass().getMethod("isBePinned", String.class);
            ListTag l = new ListTag();
            for (String m : mods) if (l.size() < 64) l.add(StringTag.valueOf(m));
            a.put("pinnedNamespaces", l);
            boolean drive = (boolean) isBe.invoke(pins, "ae2:drive"), bus = (boolean) isBe.invoke(pins, "ae2:cable_bus");
            a.putByte("ae2Pinned", (byte) (mods.contains("ae2") || (drive && bus) ? 1 : 0));
        } catch (Throwable t) {
            // pin API unavailable: omit ae2Pinned rather than invent it
        }
    }

    private static String modVersion(String id) {
        try {
            return ModList.get().getModContainerById(id).map(c -> c.getModInfo().getVersion().toString()).orElse("absent");
        } catch (Throwable t) {
            return "?";
        }
    }

    private static CompoundTag counters() {
        CompoundTag c = new CompoundTag();
        addFields(c, "", Ae2Compat.COUNTERS);
        addFields(c, "kernel.", Ae2Compat.KERNEL.metrics);
        put(c, "gridWorker.submitted", GridWorker.submitted.sum());
        put(c, "gridWorker.inline", GridWorker.inline.sum());
        put(c, "gridWorker.ingressLocked", GridWorker.ingressLocked.sum());
        put(c, "gridWorker.ingressContended", GridWorker.ingressContended.sum());
        put(c, "journal.emitted", DiagJournal.emitted.sum());
        put(c, "journal.failed", DiagJournal.failed.sum());
        // 0.9.10 sliding 5-minute windows (per JVM, always present)
        c.putLong("formationPlaced5m", DiagWindows.formationPlaced.sum());
        c.putLong("formationRejected5m", DiagWindows.formationRejected.sum());
        c.putLong("annihilationInserted5m", DiagWindows.annihilationInserted.sum());
        c.putLong("blockCallbacksDeferred5m", DiagWindows.blockCallbacksDeferred.sum());
        c.putLong("blockCallbacksInline5m", DiagWindows.blockCallbacksInline.sum());
        return c;                                   // other counters: non-zero only
    }

    private static void addFields(CompoundTag c, String prefix, Object holder) {
        for (Field f : holder.getClass().getFields()) {
            try {
                Object v = f.get(holder);
                long n = v instanceof LongAdder la ? la.sum() : v instanceof LongAccumulator acc ? acc.get() : 0;
                put(c, prefix + f.getName(), n);
            } catch (Throwable ignored) {
                // skip
            }
        }
    }

    private static void put(CompoundTag c, String k, long n) {
        if (n != 0) c.putLong(k, n);
    }

    private static void xyz(CompoundTag t, BlockPos p) {
        t.putInt("x", p.getX());
        t.putInt("y", p.getY());
        t.putInt("z", p.getZ());
    }

    private static String cls(Object o) {
        String s = o.getClass().getSimpleName();
        return s.isEmpty() ? o.getClass().getName() : s;
    }

    private static StringTag v(String s) {
        return StringTag.valueOf(s);
    }


    private static String posStr(BlockEntity be) {
        if (be == null) return "(?)";
        BlockPos p = be.getBlockPos();
        return "(" + p.getX() + "," + p.getY() + "," + p.getZ() + ")";
    }

    // ------------------------------------------------------------------ command rendering

    /** Snapshot for a command; runs on MAIN (scheduled when called elsewhere). */
    public static void command(net.minecraft.commands.CommandSourceStack src, UUID player, ServerLevel level, BlockPos pos) {
        MinecraftServer server = src.getServer();
        CompoundTag args = new CompoundTag();
        if (player != null) args.putUUID("player", player);
        if (level != null) args.putString("dim", level.dimension().location().toString());
        if (pos != null) {
            args.putInt("x", pos.getX());
            args.putInt("y", pos.getY());
            args.putInt("z", pos.getZ());
            args.putBoolean("explicitPos", true);
        }
        args.putInt("radius", 32);
        Runnable r = () -> {
            CompoundTag snap = snapshot(server, args);
            StringBuilder sb = new StringBuilder("AE2 netdiag\n");
            render(sb, snap, 0);
            src.sendSuccess(() -> net.minecraft.network.chat.Component.literal(sb.toString()), false);
        };
        if (Thread.currentThread() == server.getRunningThread()) r.run();
        else server.execute(r);
    }

    private static void render(StringBuilder sb, Tag t, int depth) {
        String ind = "  ".repeat(depth);
        if (t instanceof CompoundTag c) {
            List<String> keys = new ArrayList<>(c.getAllKeys());
            Collections.sort(keys);
            // verdict first, then the rest
            if (keys.remove("verdict")) keys.add(0, "verdict");
            for (String k : keys) {
                Tag x = c.get(k);
                if (x instanceof CompoundTag || (x instanceof ListTag l && !l.isEmpty())) {
                    sb.append(ind).append(k).append(":\n");
                    render(sb, x, depth + 1);
                } else {
                    sb.append(ind).append(k).append(": ").append(scalar(x)).append('\n');
                }
            }
        } else if (t instanceof ListTag l) {
            for (Tag x : l) {
                if (x instanceof CompoundTag) {
                    sb.append(ind).append("-\n");
                    render(sb, x, depth + 1);
                } else {
                    sb.append(ind).append("- ").append(scalar(x)).append('\n');
                }
            }
        } else {
            sb.append(ind).append(scalar(t)).append('\n');
        }
    }

    private static String scalar(Tag t) {
        if (t instanceof net.minecraft.nbt.IntArrayTag ia) {
            int[] a = ia.getAsIntArray();
            StringBuilder sb = new StringBuilder("(");
            for (int i = 0; i < a.length; i++) sb.append(i > 0 ? "," : "").append(a[i]);
            return sb.append(')').toString();
        }
        if (t instanceof ListTag l && l.isEmpty()) return "[]";
        return t == null ? "null" : t.getAsString();
    }
}
