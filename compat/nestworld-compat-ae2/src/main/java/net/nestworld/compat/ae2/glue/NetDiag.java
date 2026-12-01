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
 */
public final class NetDiag {
    private NetDiag() {}

    public static final String SECTION_ID = "report.ae2.netdiag";
    static final long LOCK_BUDGET_NS = TimeUnit.MILLISECONDS.toNanos(30);
    static final int MAX_HOSTS = 64, MAX_MOUNTS = 64, MAX_NEARBY = 32, MAX_PROVIDERS = 64;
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

    // ------------------------------------------------------------------ snapshot

    public static CompoundTag snapshot(MinecraftServer server, CompoundTag args) {
        CompoundTag out = new CompoundTag();
        long t0 = System.nanoTime();
        ListTag verdict = new ListTag();
        try {
            out.put("addon", addon());
            out.put("counters", counters());
            CompoundTag thread = new CompoundTag();
            thread.putString("snapshot", Thread.currentThread().getName());
            out.put("thread", thread);
            if (server == null || Thread.currentThread() != server.getRunningThread()) {
                out.putString("error", "not_main_thread");
                return out;
            }
            body(server, args == null ? new CompoundTag() : args, out, thread, verdict);
        } catch (Throwable t) {
            out.putString("error", "exception");
            out.putString("message", String.valueOf(t));
        } finally {
            out.put("verdict", verdict);
            out.putLong("tookUs", (System.nanoTime() - t0) / 1000);
        }
        return out;
    }

    private static void body(MinecraftServer server, CompoundTag args, CompoundTag out, CompoundTag thread, ListTag verdict) {
        CompoundTag addon = out.getCompound("addon");
        if ("DEGRADED".equals(addon.getString("kernelMode")) && !addon.getBoolean("ae2Pinned")) verdict.add(v("KERNEL_DEGRADED_AND_AE2_NOT_PINNED"));
        if (!addon.getBoolean("manifestEligible")) verdict.add(v("MANIFEST_NOT_ELIGIBLE " + addon.getList("manifestProblems", Tag.TAG_STRING).size() + " problem(s)"));
        long stDropped = Ae2Compat.COUNTERS.stDropped.sum(), stStale = Ae2Compat.COUNTERS.stStale.sum();
        if (stDropped + stStale > 0) verdict.add(v("STATE_CALLBACKS_NOT_DELIVERED dropped=" + stDropped + " stale=" + stStale
                + " (node state callbacks to drives/chests may be missing)"));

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

        // ---- target: open AE2 menu, else the node at / nearest to the position
        CompoundTag target = new CompoundTag();
        out.put("target", target);
        IGridNode node = null;
        if (player != null && !explicitPos && player.containerMenu instanceof AEBaseMenu menu) {
            target.putString("kind", "menu");
            target.putString("menu", menu.getClass().getName());
            Object host = menu.getTarget();
            if (host instanceof AEBasePart part) {
                target.putString("part", part.getClass().getName());
                target.putString("side", String.valueOf(part.getSide()));
                BlockEntity be = part.getBlockEntity();
                if (be != null) putPos(target, "pos", be.getBlockPos());
            } else if (host instanceof BlockEntity be) {
                target.putString("host", be.getClass().getName());
                putPos(target, "pos", be.getBlockPos());
            } else if (host != null) {
                target.putString("host", host.getClass().getName());
            }
            if (host instanceof IActionHost ah) node = ah.getActionableNode();
        }
        String[] lastMenu = player == null ? null : DiagJournal.LAST_MENU.get(player.getUUID());
        if (lastMenu != null) {
            thread.putString("lastMenuOpenThread", lastMenu[1]);
            thread.putString("lastMenu", lastMenu[0]);
            thread.putLong("lastMenuAgoMs", System.currentTimeMillis() - Long.parseLong(lastMenu[2]));
        }
        if (node == null && level != null && pos != null) {
            node = nearest(level, pos, radius, target);
        }
        if (pos != null) putPos(target, "around", pos);
        if (level != null) target.putString("dim", level.dimension().location().toString());
        if (node == null) {
            target.putString("kind", target.contains("kind") ? target.getString("kind") : "none");
            out.putString("error", "no_ae2_node");
            return;
        }
        if (!(node.getGrid() instanceof Grid grid)) {
            out.putString("error", "node_without_grid");
            return;
        }
        String gid = DiagJournal.gridId(grid);
        target.putString("grid", gid);

        // ---- thread facts (thread-safe: volatile fields / concurrent map)
        NwGrid nw = (NwGrid) grid;
        if (nw.nw$lastPhaseThread() != null) {
            thread.putString("lastPhaseThread", nw.nw$lastPhaseThread());
            thread.putLong("lastPhaseAgoMs", System.currentTimeMillis() - nw.nw$lastPhaseMillis());
        }
        Thread owner = GridPhaseGate.phaseOwner(grid);
        if (owner != null) thread.putString("phaseOwnerNow", owner.getName());
        if (lastMenu != null && nw.nw$lastPhaseThread() != null && !lastMenu[1].equals(nw.nw$lastPhaseThread())) {
            verdict.add(v("GRID_THREAD_DIFFERS_FROM_MENU_THREAD grid=" + nw.nw$lastPhaseThread() + " menu=" + lastMenu[1]));
        }

        // ---- exclusion
        boolean ingress = GridWorker.ingressActive();
        CompoundTag excl = new CompoundTag();
        out.put("exclusion", excl);
        excl.putString("scheme", ingress ? "P(G)+workerIngress" : "P(G)-structural");
        excl.putString("mode", "kernel=" + Ae2Compat.KERNEL.mode() + " ae2Pinned=" + addon.getBoolean("ae2Pinned")
                + " gridWorker=" + GridWorker.ENABLED + " ingressSerialized=" + ingress);
        if (!(grid.getStorageService() instanceof StorageServiceDiagAccessor)) {
            out.putString("error", "diag_mixins_absent");
            return;
        }
        ReentrantLock p = nw.nw$p();
        long lockStart = System.nanoTime();
        String busy = acquire(grid, p, lockStart + LOCK_BUDGET_NS);
        excl.putLong("waitUs", (System.nanoTime() - lockStart) / 1000);
        if (busy != null) {
            out.putString("error", "grid_busy");
            Thread o = GridPhaseGate.phaseOwner(grid);
            excl.putString("blockedBy", busy + (o != null ? " phaseOwner=" + o.getName() : " holder=topology/ingress/staging")
                    + " queued=" + p.getQueueLength());
            return;
        }
        try {
            readGrid(grid, pos, ingress, out, verdict);
        } catch (Throwable t) {
            out.putString("error", "read_failed");
            out.putString("message", String.valueOf(t));
        } finally {
            PLocks.released();
            p.unlock();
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
        g.putInt("nodes", grid.size());
        var energy = grid.getEnergyService();
        boolean powered = energy.isNetworkPowered();
        g.putBoolean("powered", powered);
        if (energy instanceof EnergyServiceDiagAccessor ea) {
            double last = ea.nw$diagLastStoredPower();
            if (last >= 0) g.putDouble("lastStoredPower", last);              // -1 until AE2 publishes a value
            g.putDouble("availablePower", ea.nw$diagGlobalAvailablePower());
            g.putDouble("providerPowerSum", ea.nw$diagProviderPowerSum());
        }
        g.putDouble("idleDraw", energy.getIdlePowerUsage());
        var pathing = grid.getPathingService();
        boolean booting = pathing.isNetworkBooting();
        g.putBoolean("booting", booting);
        g.putString("controller", String.valueOf(pathing.getControllerState()));
        g.putString("channelMode", String.valueOf(pathing.getChannelMode()));
        if (!powered) verdict.add(v("GRID_UNPOWERED"));
        if (booting) verdict.add(v("GRID_BOOTING"));

        StorageService svc = (StorageService) grid.getStorageService();
        StorageServiceDiagAccessor sa = (StorageServiceDiagAccessor) svc;
        NetworkStorageDiagAccessor ns = (NetworkStorageDiagAccessor) (Object) sa.nw$diagStorage();
        CompoundTag storage = new CompoundTag();
        out.put("storage", storage);

        // (0) the network storage itself: what is actually mounted
        List<Object> queue = ns.nw$diagQueuedOperations();
        boolean inUse = ns.nw$diagMountsInUse();
        storage.putBoolean("mountsInUse", inUse);
        storage.putInt("queuedMountOps", queue == null ? 0 : queue.size());
        IdentityHashMap<MEStorage, Integer> mounted = null;
        if (queue != null) {
            storage.putString("networkMountsError", "mount_queue_pending");
            verdict.add(v("NETWORK_STORAGE_QUEUE_PENDING " + queue.size() + " mount op(s) queued, mountsInUse=" + inUse
                    + " (mounts applied only when the in-flight insert/extract finishes)"));
        } else {
            mounted = new IdentityHashMap<>();
            for (var e : ns.nw$diagPriorityInventory().entrySet()) {
                for (MEStorage m : e.getValue()) mounted.put(m, e.getKey());
            }
            storage.putInt("networkMounts", mounted.size());
        }
        if (inUse) verdict.add(v("NETWORK_STORAGE_IN_USE_DURING_SNAPSHOT (an insert/extract is running on another thread now, or the flag is stuck)"));

        // (1) provider states: what each provider believes it has mounted
        ListTag providers = new ListTag();
        IdentityHashMap<MEStorage, Boolean> claimed = new IdentityHashMap<>();
        List<Object> states = new ArrayList<>(sa.nw$diagNodeProviders().values());
        states.addAll(sa.nw$diagGlobalProviders());
        int missingTotal = 0;
        for (Object o : states) {
            if (!(o instanceof ProviderStateDiagAccessor ps)) continue;
            IStorageProvider prov = ps.nw$diagProvider();
            int missing = 0;
            ListTag invs = new ListTag();
            for (MEStorage inv : ps.nw$diagInventories()) {
                claimed.put(inv, Boolean.TRUE);
                boolean in = mounted != null && mounted.containsKey(inv);
                if (mounted != null && !in) missing++;
                if (invs.size() < 8) {
                    CompoundTag it = new CompoundTag();
                    it.putString("class", cls(inv));
                    String h = DiagJournal.hostOf(inv);
                    if (h != null) it.putString("host", h);
                    if (mounted != null) it.putBoolean("inNetwork", in);
                    if (in) it.putInt("priority", mounted.get(inv));
                    invs.add(it);
                }
            }
            missingTotal += missing;
            if (providers.size() < MAX_PROVIDERS) {
                CompoundTag pt = new CompoundTag();
                pt.putString("class", prov == null ? "?" : prov.getClass().getName());
                BlockEntity be = hostBe(prov);
                if (be != null) putPos(pt, "pos", be.getBlockPos());
                if (prov instanceof AEBasePart part) pt.putString("side", String.valueOf(part.getSide()));
                pt.putBoolean("mounted", ps.nw$diagMounted());
                pt.putInt("inventories", ps.nw$diagInventories().size());
                if (missing > 0) pt.putInt("missingFromNetwork", missing);
                pt.put("mounts", invs);
                providers.add(pt);
            }
            if (missing > 0) {
                BlockEntity be = hostBe(prov);
                verdict.add(v("MOUNT_LOST " + (prov == null ? "?" : prov.getClass().getSimpleName()) + " " + posStr(be)
                        + ": provider state holds " + missing + " inventory(ies) that are not in the network storage"));
            }
        }
        storage.put("providers", providers);
        storage.putInt("providerCount", states.size());
        if (mounted != null) {
            int orphans = 0;
            ListTag mlist = new ListTag();
            for (var e : mounted.entrySet()) {
                if (!claimed.containsKey(e.getKey())) orphans++;
                if (mlist.size() < MAX_MOUNTS) {
                    CompoundTag m = new CompoundTag();
                    m.putString("class", cls(e.getKey()));
                    m.putInt("priority", e.getValue());
                    String h = DiagJournal.hostOf(e.getKey());
                    if (h != null) m.putString("host", h);
                    mlist.add(m);
                }
            }
            storage.put("networkMountList", mlist);
            if (orphans > 0) verdict.add(v("ORPHAN_MOUNTS " + orphans + " mount(s) in the network storage owned by no provider state"));
        }

        // (3) cached inventory (written only by the storage phase, under P(G))
        KeyCounter cached = svc.getCachedInventory();
        CompoundTag ci = new CompoundTag();
        long total = 0;
        for (var e : cached) total += e.getLongValue();
        ci.putInt("types", cached.size());
        ci.putLong("total", total);
        storage.put("cachedInventory", ci);

        // (2) storage hosts and (4) other storage providers on the grid
        List<Object[]> hosts = new ArrayList<>();      // {distance, IChestOrDrive, BlockEntity}
        ListTag others = new ListTag();
        int planes = 0;
        for (IGridNode n : grid.getNodes()) {
            Object ow = n.getOwner();
            if (ow instanceof IChestOrDrive cd && ow instanceof BlockEntity be) {
                hosts.add(new Object[] { around == null ? 0d : be.getBlockPos().distSqr(around), cd, be, n });
            } else if (ow instanceof IStorageProvider sp) {
                if (ow.getClass().getName().contains("FormationPlane")) planes++;
                if (others.size() < MAX_MOUNTS) {
                    CompoundTag o = new CompoundTag();
                    o.putString("class", ow.getClass().getName());
                    BlockEntity be = hostBe(ow);
                    if (be != null) putPos(o, "pos", be.getBlockPos());
                    if (ow instanceof AEBasePart part) o.putString("side", String.valueOf(part.getSide()));
                    if (ow instanceof appeng.helpers.IPriorityHost ph) o.putInt("priority", ph.getPriority());
                    o.putBoolean("active", n.isActive());
                    others.add(o);
                }
            }
        }
        hosts.sort((a, b) -> Double.compare((double) a[0], (double) b[0]));
        storage.putInt("storageHostCount", hosts.size());
        ListTag hostList = new ListTag();
        long cellItemsTotal = 0;
        int cellsMountedWithItems = 0;
        for (int i = 0; i < hosts.size() && i < MAX_HOSTS; i++) {
            IChestOrDrive cd = (IChestOrDrive) hosts.get(i)[1];
            BlockEntity be = (BlockEntity) hosts.get(i)[2];
            IGridNode n = (IGridNode) hosts.get(i)[3];
            CompoundTag h = new CompoundTag();
            h.putString("class", be.getClass().getSimpleName());
            putPos(h, "pos", be.getBlockPos());
            boolean active = n.isActive(), nodePowered = n.isPowered(), channel = n.meetsChannelRequirements();
            h.putBoolean("active", active);
            h.putBoolean("powered", nodePowered);
            h.putBoolean("channel", channel);
            Boolean wasOnline = be instanceof DriveDiagAccessor d ? (Boolean) d.nw$diagWasOnline()
                    : be instanceof ChestDiagAccessor c ? (Boolean) c.nw$diagWasOnline() : null;
            if (wasOnline != null) h.putBoolean("hostWasOnline", wasOnline);
            if (be instanceof appeng.helpers.IPriorityHost ph) h.putInt("priority", ph.getPriority());
            if (!active) verdict.add(v("DRIVE_NODE_INACTIVE " + posStr(be) + ": " + (!nodePowered ? "no power" : !channel ? "no channel" : "inactive")));
            boolean online = n.isOnline();
            h.putBoolean("online", online);
            if (wasOnline != null && wasOnline != online) {
                verdict.add(v("HOST_STATE_STALE " + posStr(be) + ": node online=" + online + " but host wasOnline=" + wasOnline
                        + " (state callback not applied; mounts follow wasOnline)"));
            }
            ListTag slots = new ListTag();
            int cells = cd.getCellCount();
            for (int s = 0; s < cells; s++) {
                ItemStack stack = cellStack(be, s);
                if (stack == null || stack.isEmpty()) continue;
                CompoundTag st = new CompoundTag();
                st.putInt("slot", s);
                st.putString("cell", String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem())));
                MEStorage watcher = cd.getCellInventory(s);
                StorageCell cell = cd.getOriginalCellInventory(s);
                long count = -1;
                if (cell instanceof BasicCellInventory bc) {
                    count = bc.getStoredItemCount();
                    st.putLong("types", bc.getStoredItemTypes());
                    st.putLong("amount", count);
                    st.putString("status", String.valueOf(bc.getStatus()));
                } else if (cell != null) {
                    st.putString("cellClass", cell.getClass().getName());
                    if (ingress) st.putString("status", String.valueOf(cell.getStatus()));
                }
                if (cell != null) {
                    if (ingress) st.put("top", top5(cell));
                    else st.putString("cellContents", "no_safe_exclusion");
                }
                if (mounted != null) {
                    boolean in = watcher != null && mounted.containsKey(watcher);
                    st.putBoolean("mounted", in);
                    if (!in && online) {
                        verdict.add(v("CELL_NOT_MOUNTED " + be.getClass().getSimpleName() + " " + posStr(be) + " slot " + s + ": "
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
        storage.put("otherProviders", others);
        storage.putInt("formationPlanes", planes);
        if (planes > 0 && mounted != null && cellsMountedWithItems == 0 && onlyPlanes(mounted.keySet())) {
            verdict.add(v("ONLY_STORAGE_IS_FORMATION_PLANE: the network storage has only formation plane mounts; inserts go into the world"));
        }
        if (cellItemsTotal > 0 && total == 0) {
            verdict.add(v("CACHED_INVENTORY_EMPTY_BUT_CELLS_HOLD " + cellItemsTotal + " items"));
        }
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

    private static ListTag top5(StorageCell cell) {
        ListTag l = new ListTag();
        KeyCounter kc = new KeyCounter();
        cell.getAvailableStacks(kc);
        List<Map.Entry<AEKey, Long>> all = new ArrayList<>();
        for (var e : kc) all.add(Map.entry(e.getKey(), e.getLongValue()));
        all.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        for (int i = 0; i < all.size() && i < 5; i++) l.add(StringTag.valueOf(all.get(i).getKey().getId() + "=" + all.get(i).getValue()));
        return l;
    }

    private static BlockEntity hostBe(Object owner) {
        if (owner instanceof BlockEntity be) return be;
        if (owner instanceof AEBasePart part) return part.getBlockEntity();
        return null;
    }

    // ------------------------------------------------------------------ nearest node (no grid state read)

    private static IGridNode nearest(ServerLevel level, BlockPos pos, int radius, CompoundTag target) {
        IGridNode best = null;
        BlockEntity bestBe = null;
        double bestD = Double.MAX_VALUE;
        ListTag nearby = new ListTag();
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
                    if (d > r2) continue;
                    IGridNode n = h.getGridNode(null);
                    if (n == null) for (Direction dir : Direction.values()) if ((n = h.getGridNode(dir)) != null) break;
                    if (n == null) continue;
                    if (nearby.size() < MAX_NEARBY) {
                        CompoundTag t = new CompoundTag();
                        t.putString("class", be.getClass().getSimpleName());
                        putPos(t, "pos", be.getBlockPos());
                        t.putString("grid", DiagJournal.gridId(n.getGrid()));
                        nearby.add(t);
                    }
                    if (d < bestD) { bestD = d; best = n; bestBe = be; }
                }
            }
        }
        if (best != null) {
            target.putString("kind", "nearestNode");
            target.putString("host", bestBe.getClass().getName());
            putPos(target, "pos", bestBe.getBlockPos());
        }
        target.put("nearby", nearby);
        return best;
    }

    // ------------------------------------------------------------------ thread-safe parts

    private static CompoundTag addon() {
        CompoundTag a = new CompoundTag();
        a.putString("version", modVersion("nestworld_compat_ae2"));
        a.putString("coreVersion", modVersion("forge"));
        a.putString("ae2Version", modVersion("ae2"));
        a.putBoolean("startupGateActive", Ae2CompatMixinPlugin.isActive());
        a.putBoolean("manifestEligible", Ae2Compat.manifestEligible);
        ListTag mp = new ListTag();
        for (String s : Ae2Compat.manifestProblems) if (mp.size() < 32) mp.add(StringTag.valueOf(s.length() > 300 ? s.substring(0, 300) : s));
        a.put("manifestProblems", mp);
        a.putString("kernelMode", String.valueOf(Ae2Compat.KERNEL.mode()));
        String reason = Ae2Compat.KERNEL.modeReason;
        if (reason != null) a.putString("kernelModeReason", reason.length() > 300 ? reason.substring(0, 300) : reason);
        if (Ae2Compat.KERNEL.modeSinceMillis != 0) {
            a.putLong("kernelModeSinceMs", Ae2Compat.KERNEL.modeSinceMillis);
            a.putLong("kernelModeAgoMs", System.currentTimeMillis() - Ae2Compat.KERNEL.modeSinceMillis);
            a.putString("kernelModeThread", String.valueOf(Ae2Compat.KERNEL.modeThread));
        }
        CompoundTag props = new CompoundTag(), core = new CompoundTag();
        for (String k : new TreeMap<>(System.getProperties()).keySet().stream().map(String::valueOf).toList()) {
            if (k.startsWith("nestworld.compatAe2.")) props.putString(k.substring("nestworld.compatAe2.".length()), System.getProperty(k));
            else if (k.startsWith("nestworld.") && !k.startsWith("nestworld.config.") && core.size() < 40) core.putString(k.substring("nestworld.".length()), System.getProperty(k));
        }
        a.put("compatAe2Properties", props);
        a.put("coreProperties", core);
        a.putBoolean("gridWorker", GridWorker.ENABLED);
        a.putBoolean("gridWorkerIngress", GridWorker.ingressActive());
        a.putBoolean("journal", DiagJournal.AVAILABLE);
        a.putBoolean("reportSection", sectionRegistered);
        pins(a);
        return a;
    }

    private static void pins(CompoundTag a) {
        try {
            ClassLoader cl = NetDiag.class.getClassLoader();
            Class<?> sys = Class.forName("net.nestworld.region.NestworldRegionSystem", true, cl);
            Object pins = sys.getMethod("getPins").invoke(sys.getMethod("get").invoke(null));
            @SuppressWarnings("unchecked") List<String> mods = (List<String>) pins.getClass().getMethod("modList").invoke(pins);
            var isBe = pins.getClass().getMethod("isBePinned", String.class);
            ListTag l = new ListTag();
            for (String m : mods) if (l.size() < 32) l.add(StringTag.valueOf(m));
            a.put("pinnedMods", l);
            boolean drive = (boolean) isBe.invoke(pins, "ae2:drive"), bus = (boolean) isBe.invoke(pins, "ae2:cable_bus"),
                    chest = (boolean) isBe.invoke(pins, "ae2:chest");
            a.putBoolean("ae2NamespacePinned", mods.contains("ae2"));
            a.putString("ae2BePinned", "drive=" + drive + " cable_bus=" + bus + " chest=" + chest);
            a.putBoolean("ae2Pinned", mods.contains("ae2") || (drive && bus));
        } catch (Throwable t) {
            a.putString("ae2Pinned_error", "pin API unavailable: " + t.getClass().getSimpleName());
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
        c.putString("note", "non-zero counters only");
        return c;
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

    private static String cls(Object o) {
        String s = o.getClass().getSimpleName();
        return s.isEmpty() ? o.getClass().getName() : s;
    }

    private static StringTag v(String s) {
        return StringTag.valueOf(s);
    }

    private static void putPos(CompoundTag t, String k, BlockPos p) {
        t.putIntArray(k, new int[] { p.getX(), p.getY(), p.getZ() });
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
