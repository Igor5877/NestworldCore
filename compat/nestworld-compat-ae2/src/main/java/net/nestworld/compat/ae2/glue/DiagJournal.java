package net.nestworld.compat.ae2.glue;

import appeng.api.config.Actionable;
import appeng.api.networking.IGridNode;
import appeng.api.networking.security.IActionHost;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.menu.AEBaseMenu;
import appeng.parts.AEBasePart;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * AE2-NETDIAG-001: observation-only journal events through Core's {@code ExternalJournal} facade, bound reflectively
 * once (the addon keeps loading on Cores without it). Every method is non-blocking, never throws and builds strings only
 * after {@link #active()}; every detail starts with {@code thread=<name>}. Nothing here changes AE2 behaviour.
 */
public final class DiagJournal {
    private DiagJournal() {}

    public static final String SOURCE = "ae2";
    private static final MethodHandle ACTIVE, OFFER;
    public static final boolean AVAILABLE;
    static final LongAdder emitted = new LongAdder(), failed = new LongAdder();

    static {
        MethodHandle a = null, o = null;
        try {
            Class<?> c = Class.forName("net.nestworld.diagnostics.journal.ExternalJournal", true, DiagJournal.class.getClassLoader());
            var l = MethodHandles.publicLookup();
            a = l.findStatic(c, "active", MethodType.methodType(boolean.class));
            o = l.findStatic(c, "offer", MethodType.methodType(void.class, String.class, String.class, UUID.class, String.class,
                    long.class, long.class, String.class, long.class, String.class, String.class));
        } catch (Throwable absent) {
            a = o = null;
            Ae2Compat.LOG.info("[nestworld-compat-ae2] Core has no ExternalJournal facade: AE2 journal events disabled");
        }
        ACTIVE = a;
        OFFER = o;
        AVAILABLE = a != null && o != null;
    }

    /** One volatile read in Core when bound; false when the facade is absent. */
    public static boolean active() {
        if (ACTIVE == null) return false;
        try {
            return (boolean) ACTIVE.invokeExact();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Emit one event (caller already checked {@link #active()}); {@code detail} without the thread prefix. */
    public static void offer(String kind, UUID player, String item, long requested, long accepted, Level level, BlockPos pos,
                             String target, String detail) {
        if (OFFER == null) return;
        try {
            String dim = level == null ? null : level.dimension().location().toString();
            long p = pos == null ? Long.MIN_VALUE : pos.asLong();
            String d = "thread=" + Thread.currentThread().getName() + (detail == null || detail.isEmpty() ? "" : ";" + detail);
            if (d.length() > 1000) d = d.substring(0, 1000);
            OFFER.invokeExact(SOURCE, kind, player, item, requested, accepted, dim, p, target, d);
            emitted.increment();
        } catch (Throwable t) {
            failed.increment();
        }
    }

    // ------------------------------------------------------------------ host map (mounted inventory -> host description)

    /** Cell watcher / chest handler -> "drive@x,y,z#slot" / "chest@x,y,z"; filled when AE2 (re)builds them. */
    private static final Map<Object, String> HOSTS = Collections.synchronizedMap(new WeakHashMap<>());

    public static void host(Object mount, String kind, BlockEntity be, int slot) {
        if (mount == null || be == null) return;
        try {
            BlockPos p = be.getBlockPos();
            HOSTS.put(mount, kind + "@" + p.getX() + "," + p.getY() + "," + p.getZ() + (slot >= 0 ? "#" + slot : ""));
        } catch (Throwable ignored) {
            // observation only
        }
    }

    static String hostOf(Object mount) {
        return mount == null ? null : HOSTS.get(mount);
    }

    // ------------------------------------------------------------------ player terminal insert/extract

    /** Per thread: the player terminal operation in progress (set only while the journal is active). */
    private static final ThreadLocal<Op> OP = new ThreadLocal<>();

    private static final class Op {
        final Player player;
        final StringBuilder targets = new StringBuilder();
        String cause;
        Probe probe;
        Op(Player player) { this.player = player; }
    }

    private static Player terminalPlayer(IActionSource src) {
        if (src == null) return null;
        Player p = src.player().orElse(null);
        if (p == null || p.level().isClientSide) return null;
        AbstractContainerMenu m = p.containerMenu;
        return m instanceof appeng.menu.me.common.MEStorageMenu ? p : null;
    }

    public static void terminalHead(IActionSource src, Actionable mode) {
        try {
            if (mode != Actionable.MODULATE || !active()) return;
            Player p = terminalPlayer(src);
            Op op = p == null ? null : new Op(p);
            OP.set(op);
            if (op != null) {
                op.cause = causePeek();
                op.probe = arm();
            }
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void terminalReturn(boolean insert, AEKey what, long amount, IActionSource src, Actionable mode, long result) {
        Op op = OP.get();
        if (op == null) return;
        OP.remove();
        try {
            if (mode != Actionable.MODULATE || !active()) {
                disarm(op.probe);
                return;
            }
            Player p = op.player;
            String target = op.targets.length() == 0 ? "network" : op.targets.toString();
            String menu = p.containerMenu == null ? "?" : p.containerMenu.getClass().getName();
            String grid = gridOfMenu(p.containerMenu);
            Probe pr = op.probe;
            disarm(pr);
            StringBuilder d = new StringBuilder("menu=").append(menu).append(";grid=").append(grid)
                    .append(";cause=").append(op.cause == null ? "other" : op.cause).append(";nbtHash=").append(nbtHash(what));
            stockKeys(d, pr, what);
            String c = contents(what);
            if (c != null) d.append(";contents=").append(c);
            offer(insert ? "ME_INSERT" : "ME_EXTRACT", p.getUUID(), what == null ? null : what.getId().toString(), amount, result,
                    p.level(), p.blockPosition(), target, d.toString());
        } catch (Throwable ignored) {
            // observation only
        }
    }

    /** A mounted cell inventory / formation plane accepted {@code accepted} during the current player operation. */
    public static void accepted(Object mount, long accepted) {
        Op op = OP.get();
        if (op == null || accepted <= 0) return;
        try {
            String h = hostOf(mount);
            if (op.targets.length() > 0) op.targets.append(',');
            if (op.targets.length() < 400) op.targets.append(h != null ? h : mount.getClass().getSimpleName()).append('=').append(accepted);
        } catch (Throwable ignored) {
            // observation only
        }
    }

    // ------------------------------------------------------------------ menus

    /** Per player: the last AE2 menu opened (for netdiag GRID_THREAD_DIFFERS_FROM_MENU_THREAD). */
    static final Map<UUID, String[]> LAST_MENU = new ConcurrentHashMap<>();

    public static void menuOpened(Player player, AbstractContainerMenu menu) {
        try {
            if (!(menu instanceof AEBaseMenu ae) || player == null || player.level().isClientSide) return;
            String thread = Thread.currentThread().getName();
            if (LAST_MENU.size() > 512) LAST_MENU.clear();
            LAST_MENU.put(player.getUUID(), new String[] { menu.getClass().getName(), thread, Long.toString(System.currentTimeMillis()) });
            if (!active()) return;
            Object target = ae.getTarget();
            BlockPos pos = null;
            Level level = null;
            StringBuilder d = new StringBuilder("menu=").append(menu.getClass().getName());
            if (target instanceof AEBasePart part) {
                BlockEntity be = part.getBlockEntity();
                if (be != null) { pos = be.getBlockPos(); level = be.getLevel(); }
                d.append(";part=").append(part.getClass().getName()).append(";side=").append(part.getSide());
            } else if (target instanceof BlockEntity be) {
                pos = be.getBlockPos();
                level = be.getLevel();
                d.append(";host=").append(be.getClass().getName());
            } else if (target != null) {
                d.append(";host=").append(target.getClass().getName());
            }
            d.append(";grid=").append(gridOfMenu(menu));
            offer("PART_MENU", player.getUUID(), null, 0, 0, level != null ? level : player.level(), pos, null, d.toString());
        } catch (Throwable ignored) {
            // observation only
        }
    }

    static String gridOfMenu(AbstractContainerMenu menu) {
        try {
            if (menu instanceof AEBaseMenu ae && ae.getTarget() instanceof IActionHost h) {
                IGridNode n = h.getActionableNode();
                return n == null || n.getGrid() == null ? "none" : gridId(n.getGrid());
            }
        } catch (Throwable ignored) {
            // observation only
        }
        return "none";
    }

    static String gridId(Object grid) {
        return grid == null ? "none" : "g" + Integer.toHexString(System.identityHashCode(grid));
    }

    // ------------------------------------------------------------------ hosts, formation planes, storage service, mode

    /** FORMATION_ATTEMPT (rate-limited by the caller). Also attributes a successful placement to a player terminal insert. */
    public static void formationAttempt(AEBasePart part, AEKey key, String item, long offered, long placed, String result, String reason,
                                        Level level, BlockPos target, net.minecraft.world.level.block.state.BlockState targetState,
                                        int repeats, boolean blockedBefore) {
        try {
            BlockEntity be = part.getBlockEntity();
            BlockPos pos = be == null ? null : be.getBlockPos();
            Op op = OP.get();
            if (op != null && placed > 0 && op.targets.length() < 400) {
                if (op.targets.length() > 0) op.targets.append(',');
                op.targets.append("formation_plane@").append(pos == null ? "?" : pos.getX() + "," + pos.getY() + "," + pos.getZ())
                        .append('/').append(part.getSide()).append('=').append(placed);
            }
            if (!active()) return;
            IGridNode n = part.getGridNode();
            String r = reason == null ? "" : reason.replace(';', ',');
            String d = "grid=" + (n == null ? "none" : gridId(n.getGrid())) + ";side=" + part.getSide() + ";result=" + result
                    + ";reason=" + r + ";targetLoaded=" + (targetState != null ? 1 : 0)
                    + ";targetBlock=" + (targetState == null ? "" : String.valueOf(
                            net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(targetState.getBlock())))
                    + (target == null ? "" : ";target=" + target.getX() + "," + target.getY() + "," + target.getZ())
                    + (repeats > 0 ? ";repeats=" + repeats : "") + (op != null ? ";byPlayerTerminal=1" : "")
                    + ";blockedBefore=" + (blockedBefore ? 1 : 0) + ";nbtHash=" + nbtHash(key);
            String c = contents(key);
            if (c != null) d += ";contents=" + c;
            offer("FORMATION_ATTEMPT", op == null ? null : op.player.getUUID(), item, offered, placed,
                    level != null ? level : be == null ? null : be.getLevel(), pos,
                    "formation_plane@" + (pos == null ? "?" : pos.getX() + "," + pos.getY() + "," + pos.getZ()) + "/" + part.getSide(), d);
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void hostState(BlockEntity host, boolean wasOnlineBefore, boolean wasOnlineAfter, Object reason, IGridNode node) {
        if (wasOnlineBefore == wasOnlineAfter) return;
        try {
            if (!active()) return;
            String d = "host=" + host.getClass().getName() + ";online=" + wasOnlineBefore + "->" + wasOnlineAfter + ";reason=" + reason
                    + (node == null ? ";node=null;grid=none" : ";powered=" + node.isPowered() + ";channel=" + node.meetsChannelRequirements()
                    + ";active=" + node.isActive() + ";grid=" + gridId(node.getGrid()));
            offer("GRID_NODE_STATE", null, null, 0, 0, host.getLevel(), host.getBlockPos(), host.getClass().getSimpleName(), d);
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void storageRefresh(IGridNode node, int before, int after, Object grid) {
        try {
            if (!active() || node == null) return;
            Object owner = node.getOwner();
            BlockEntity be = owner instanceof BlockEntity b ? b : owner instanceof AEBasePart p ? p.getBlockEntity() : null;
            offer(after > 0 ? "STORAGE_MOUNT" : "STORAGE_UNMOUNT", null, null, before, after, be == null ? null : be.getLevel(),
                    be == null ? null : be.getBlockPos(), owner == null ? null : owner.getClass().getSimpleName(),
                    "provider=" + (owner == null ? "?" : owner.getClass().getName()) + ";mounts=" + before + "->" + after
                            + ";nodeActive=" + node.isActive() + ";grid=" + gridId(grid));
        } catch (Throwable ignored) {
            // observation only
        }
    }

    static void remountDropped(String why, Object grid, Object owner, int count) {
        try {
            if (!active()) return;
            offer("STORAGE_REMOUNT_DROPPED", null, null, count, 0, null, null, owner == null ? null : owner.getClass().getSimpleName(),
                    "why=" + why + ";grid=" + gridId(grid));
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void mode(String from, String to, String reason) {
        try {
            if (!active()) return;
            String r = reason == null ? "" : reason.replace(';', ',');
            offer("GRID_MODE", null, null, 0, 0, null, null, null,
                    "grid=global;from=" + from + ";to=" + to + ";reason=" + (r.length() > 600 ? r.substring(0, 600) : r));
        } catch (Throwable ignored) {
            // observation only
        }
    }

    // ------------------------------------------------------------------ 0.9.10: item identity helpers

    /** Stable short hash of an item key's NBT (CRC32 of its sorted SNBT), "0" when it has none / not an item. */
    static String nbtHash(AEKey key) {
        try {
            if (!(key instanceof appeng.api.stacks.AEItemKey ik)) return "0";
            net.minecraft.nbt.CompoundTag t = ik.getTag();
            if (t == null || t.isEmpty()) return "0";
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(t.getAsString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Long.toHexString(crc.getValue());
        } catch (Throwable t) {
            return "?";
        }
    }

    static String nbtHash(net.minecraft.world.item.ItemStack stack) {
        try {
            return stack == null || stack.isEmpty() ? "0" : nbtHash(appeng.api.stacks.AEItemKey.of(stack));
        } catch (Throwable t) {
            return "?";
        }
    }

    /** Container items (shulker boxes, ...): up to 5 "id*count" of BlockEntityTag.Items joined by "|", "+N" if more; else null. */
    static String contents(AEKey key) {
        try {
            if (!(key instanceof appeng.api.stacks.AEItemKey ik) || ik.getTag() == null) return null;
            return contents(ik.getTag());
        } catch (Throwable t) {
            return null;
        }
    }

    static String contents(net.minecraft.nbt.CompoundTag tag) {
        if (tag == null || !tag.contains("BlockEntityTag", net.minecraft.nbt.Tag.TAG_COMPOUND)) return null;
        net.minecraft.nbt.CompoundTag be = tag.getCompound("BlockEntityTag");
        if (!be.contains("Items", net.minecraft.nbt.Tag.TAG_LIST)) return null;
        net.minecraft.nbt.ListTag items = be.getList("Items", net.minecraft.nbt.Tag.TAG_COMPOUND);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (int i = 0; i < items.size(); i++) {
            net.minecraft.nbt.CompoundTag it = items.getCompound(i);
            if (n < 5) {
                if (n > 0) sb.append('|');
                String id = it.getString("id");
                if (id.startsWith("minecraft:")) id = id.substring(10);
                sb.append(id).append('*').append(it.getByte("Count") & 0xff);
            }
            n++;
        }
        if (n > 5) sb.append("|+").append(n - 5);
        return n == 0 ? "empty" : sb.toString().replace(';', ',');
    }

    // ------------------------------------------------------------------ 0.9.10: cause of a terminal operation

    private static final ThreadLocal<java.util.ArrayDeque<String>> CAUSE = ThreadLocal.withInitial(java.util.ArrayDeque::new);

    public static void causePush(String cause) {
        try {
            java.util.ArrayDeque<String> q = CAUSE.get();
            if (q.size() > 8) q.clear();                   // a HEAD without RETURN (exception) must not pile up
            q.push(cause);
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void causePop() {
        try {
            java.util.ArrayDeque<String> q = CAUSE.get();
            if (!q.isEmpty()) q.pop();
        } catch (Throwable ignored) {
            // observation only
        }
    }

    static String causePeek() {
        java.util.ArrayDeque<String> q = CAUSE.get();
        return q.isEmpty() ? null : q.peek();
    }

    // ------------------------------------------------------------------ 0.9.10: stock of the exact key around an operation

    /**
     * Armed by a player terminal op / annihilation drop; the OUTERMOST MODULATE NetworkStorage insert/extract of the
     * probed key on this thread fills before/after. Values are read only by the thread that runs that operation, and only
     * when it already holds exclusive access to the network storage ({@link #stockSafe}); otherwise they stay unset.
     */
    static final class Probe {
        int depth;
        boolean done;
        Object grid;
        long before = Long.MIN_VALUE, after = Long.MIN_VALUE;
        boolean partial;
        Probe prev;
    }

    private static final ThreadLocal<Probe> PROBE = new ThreadLocal<>();

    static Probe arm() {
        Probe p = new Probe();
        p.prev = PROBE.get();
        PROBE.set(p);
        return p;
    }

    static void disarm(Probe p) {
        if (p == null) return;
        if (PROBE.get() == p) {
            if (p.prev != null) PROBE.set(p.prev);
            else PROBE.remove();
        }
    }

    public static void storageHead(Object networkStorage, AEKey what, IActionSource src) {
        Probe p = PROBE.get();
        if (p == null) return;
        try {
            if (p.depth++ > 0 || p.done) return;
            Object grid = gridOfSource(src);
            p.grid = grid;
            if (!stockSafe(grid)) return;
            long[] s = stock(networkStorage, what);
            if (s != null) {
                p.before = s[0];
                p.partial |= s[1] != 0;
            }
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void storageReturn(Object networkStorage, AEKey what) {
        Probe p = PROBE.get();
        if (p == null) return;
        try {
            if (--p.depth > 0 || p.done) return;
            p.done = true;
            if (p.before == Long.MIN_VALUE || !stockSafe(p.grid)) return;
            long[] s = stock(networkStorage, what);
            if (s != null) {
                p.after = s[0];
                p.partial |= s[1] != 0;
            }
        } catch (Throwable ignored) {
            // observation only
        }
    }

    static void stockKeys(StringBuilder d, Probe p, AEKey what) {
        if (p == null || p.before == Long.MIN_VALUE || p.after == Long.MIN_VALUE) return;
        d.append(";stockBefore=").append(p.before).append(";stockAfter=").append(p.after)
                .append(";stockScope=").append(p.partial ? "basic_cells_partial" : "all_mounts");
    }

    static Object gridOfSource(IActionSource src) {
        try {
            if (src == null) return null;
            IActionHost h = src.machine().orElse(null);
            IGridNode n = h == null ? null : h.getActionableNode();
            return n == null ? null : n.getGrid();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Exclusive access already held by this thread: grid-worker ingress serialises every NetworkStorage insert/extract
     * under P(G) and this thread holds it, or AE2 is pinned to MAIN (all AE2 storage work runs there) and this is MAIN.
     */
    static boolean stockSafe(Object grid) {
        try {
            if (grid instanceof NwGrid nw && GridWorker.ingressActive() && nw.nw$p().isHeldByCurrentThread()) return true;
            net.minecraft.server.MinecraftServer s = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            return s != null && Thread.currentThread() == s.getRunningThread() && ae2PinnedCached();
        } catch (Throwable t) {
            return false;
        }
    }

    private static volatile long pinnedCheckedMs;
    private static volatile boolean pinnedCached;

    static boolean ae2PinnedCached() {
        long now = System.currentTimeMillis();
        if (now - pinnedCheckedMs > 1000) {
            Boolean b = NetDiag.ae2Pinned();
            pinnedCached = b != null && b;
            pinnedCheckedMs = now;
        }
        return pinnedCached;
    }

    /** {amount in loaded basic cells, partial(0/1)} over every mount of the network storage; null on failure. */
    static long[] stock(Object networkStorage, AEKey key) {
        try {
            var ns = (net.nestworld.compat.ae2.diag.mixin.NetworkStorageDiagAccessor) networkStorage;
            long sum = 0;
            boolean partial = false;
            for (java.util.List<appeng.api.storage.MEStorage> l : ns.nw$diagPriorityInventory().values()) {
                for (appeng.api.storage.MEStorage m : l) {
                    appeng.api.storage.MEStorage x = m;
                    for (int i = 0; i < 4 && x instanceof net.nestworld.compat.ae2.diag.mixin.DelegatingMEInventoryDiagAccessor dl; i++) {
                        x = dl.nw$diagDelegate();
                    }
                    if (x instanceof net.nestworld.compat.ae2.diag.mixin.BasicCellInventoryDiagAccessor bc) {
                        var amounts = bc.nw$diagStoredAmounts();
                        if (amounts != null) sum += amounts.getLong(key);
                        else if (((appeng.me.cells.BasicCellInventory) x).getStoredItemCount() > 0) partial = true;
                    } else if (!m.getClass().getName().contains("FormationPlane")) {
                        partial = true;                          // storage bus, other cell types: not read
                    }
                }
            }
            return new long[] { sum, partial ? 1 : 0 };
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 0.9.10: annihilation plane drops

    private static final class Anni {
        final Level level;
        final BlockPos pos;
        final net.minecraft.core.Direction side;
        final String block;
        final java.util.List<net.minecraft.world.item.ItemStack> drops;
        final boolean journal;
        int events;
        net.minecraft.world.item.ItemStack current;
        long requested;
        Probe probe;
        Anni prev;

        Anni(Level level, BlockPos pos, net.minecraft.core.Direction side, String block,
             java.util.List<net.minecraft.world.item.ItemStack> drops, boolean journal) {
            this.level = level;
            this.pos = pos;
            this.side = side;
            this.block = block;
            this.drops = drops;
            this.journal = journal;
        }
    }

    private static final ThreadLocal<Anni> ANNI = new ThreadLocal<>();

    public static void annihilationHead(Level level, BlockPos pos, net.minecraft.core.Direction side,
                                        net.minecraft.world.level.block.state.BlockState state,
                                        java.util.List<net.minecraft.world.item.ItemStack> drops) {
        try {
            boolean j = active();
            String block = j && state != null
                    ? String.valueOf(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock())) : null;
            Anni a = new Anni(level, pos == null ? null : pos.immutable(), side, block, drops, j);
            a.prev = ANNI.get();
            ANNI.set(a);
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void annihilationEnd() {
        try {
            Anni a = ANNI.get();
            if (a == null) return;
            if (a.prev != null) ANNI.set(a.prev);
            else ANNI.remove();
        } catch (Throwable ignored) {
            // observation only
        }
    }

    private static boolean isDrop(Anni a, net.minecraft.world.item.ItemStack item) {
        if (a.drops == null) return false;
        for (Object o : a.drops) if (o == item) return true;
        return false;
    }

    public static void annihilationStoreHead(net.minecraft.world.item.ItemStack item) {
        Anni a = ANNI.get();
        if (a == null || item == null) return;
        try {
            if (!a.journal || a.events >= 8 || !isDrop(a, item) || item.isEmpty()) return;
            a.current = item;
            a.requested = item.getCount();
            a.probe = arm();
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void annihilationStoreReturn(net.minecraft.world.item.ItemStack item, int accepted) {
        Anni a = ANNI.get();
        if (a == null) return;
        try {
            if (accepted > 0 && isDrop(a, item)) DiagWindows.annihilationInserted.add(accepted);
            if (a.current != item || a.current == null) return;
            Probe p = a.probe;
            disarm(p);
            a.current = null;
            a.probe = null;
            a.events++;
            if (!active()) return;
            BlockPos host = a.pos == null || a.side == null ? null : a.pos.relative(a.side.getOpposite());
            String hostStr = host == null ? "?" : host.getX() + "," + host.getY() + "," + host.getZ();
            appeng.api.stacks.AEItemKey key = appeng.api.stacks.AEItemKey.of(item);
            StringBuilder d = new StringBuilder("grid=").append(p == null ? "none" : gridId(p.grid))
                    .append(";pos=").append(a.pos == null ? "?" : a.pos.getX() + "," + a.pos.getY() + "," + a.pos.getZ())
                    .append(";side=").append(a.side).append(";block=").append(a.block).append(";nbtHash=").append(nbtHash(key));
            String c = contents(key);
            if (c != null) d.append(";contents=").append(c);
            stockKeys(d, p, key);
            offer("ANNIHILATION_INSERT", null, String.valueOf(key == null ? null : key.getId()), a.requested, accepted, a.level, host,
                    "annihilation_plane@" + hostStr + "/" + a.side, d.toString());
        } catch (Throwable ignored) {
            // observation only
        }
    }

    // ------------------------------------------------------------------ 0.9.10: host-domain callback delivery outcomes

    /** key(level,pos,outcome,label) -> {lastEmitTick, suppressedRepeats}. */
    private static final Map<String, long[]> CB_RATE = new ConcurrentHashMap<>();

    /**
     * BLOCK_CALLBACK: one host-domain callback outcome (RAN_INLINE / DEFERRED / RAN_DEFERRED / DROPPED / STALE).
     * Always feeds the 5-minute windows (BLOCK channel); the event itself only when the journal is active, rate-limited
     * to one per host position per outcome per 20 ticks (repeats=N carries the suppressed count).
     */
    public static void blockCallback(String channel, String result, String label, BlockEntity host, Object node,
                                     String producerThread, String beType, long delayTicks) {
        try {
            boolean block = "BLOCK".equals(channel);
            if (block) {
                if ("RAN_INLINE".equals(result)) DiagWindows.blockCallbacksInline.add(1);
                else if ("DEFERRED".equals(result)) {
                    DiagWindows.blockCallbacksDeferred.add(1);
                    if (host != null) DiagWindows.hostDeferred(host.getLevel(), host.getBlockPos().asLong());
                }
            }
            if (!block || !active() || host == null) return;
            Level level = host.getLevel();
            BlockPos pos = host.getBlockPos();
            long tick = level == null || level.getServer() == null ? 0 : level.getServer().getTickCount();
            String k = System.identityHashCode(level) + "|" + pos.asLong() + "|" + result;
            if (CB_RATE.size() > 4096) CB_RATE.clear();
            long[] r = CB_RATE.computeIfAbsent(k, x -> new long[] { Long.MIN_VALUE, 0 });
            int repeats;
            synchronized (r) {
                if (r[0] != Long.MIN_VALUE && tick - r[0] < 20) {
                    r[1]++;
                    return;
                }
                repeats = (int) r[1];
                r[0] = tick;
                r[1] = 0;
            }
            Object grid = null;
            if (node instanceof IGridNode n) grid = n.getGrid();
            else if (host instanceof appeng.api.networking.IInWorldGridNodeHost h) {
                IGridNode n = h.getGridNode(null);
                if (n == null) for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) if ((n = h.getGridNode(dir)) != null) break;
                grid = n == null ? null : n.getGrid();
            }
            String l = label == null ? "" : label.replace(';', ',');
            StringBuilder d = new StringBuilder("grid=").append(gridId(grid)).append(";channel=").append(channel)
                    .append(";result=").append(result).append(";label=").append(l)
                    .append(";host=").append(host.getClass().getSimpleName())
                    .append(";producer=").append(producerThread == null ? Thread.currentThread().getName() : producerThread);
            if ("DEFERRED".equals(result) || "DROPPED".equals(result)) {
                String dom = level instanceof net.minecraft.server.level.ServerLevel sl && beType != null
                        ? BeDomainReady.domainName(sl, pos, beType) : "?";
                d.append(";deferredTo=").append(dom);
            } else if ("RAN_DEFERRED".equals(result) || "STALE".equals(result)) {
                d.append(";deferredTo=").append(Thread.currentThread().getName());
            }
            if (delayTicks >= 0) d.append(";delayTicks=").append(delayTicks);
            if (repeats > 0) d.append(";repeats=").append(repeats);
            offer("BLOCK_CALLBACK", null, null, 0, 0, level, pos, l, d.toString());
        } catch (Throwable ignored) {
            // observation only
        }
    }
}
