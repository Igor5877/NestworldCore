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
            OP.set(p == null ? null : new Op(p));
        } catch (Throwable ignored) {
            // observation only
        }
    }

    public static void terminalReturn(boolean insert, AEKey what, long amount, IActionSource src, Actionable mode, long result) {
        Op op = OP.get();
        if (op == null) return;
        OP.remove();
        try {
            if (mode != Actionable.MODULATE || !active()) return;
            Player p = op.player;
            String target = op.targets.length() == 0 ? "network" : op.targets.toString();
            String menu = p.containerMenu == null ? "?" : p.containerMenu.getClass().getName();
            String grid = gridOfMenu(p.containerMenu);
            offer(insert ? "ME_INSERT" : "ME_EXTRACT", p.getUUID(), what == null ? null : what.getId().toString(), amount, result,
                    p.level(), p.blockPosition(), target, "menu=" + menu + ";grid=" + grid);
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
    public static void formationAttempt(AEBasePart part, String item, long offered, long placed, String result, String reason,
                                        Level level, BlockPos target, net.minecraft.world.level.block.state.BlockState targetState,
                                        int repeats) {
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
                    + (repeats > 0 ? ";repeats=" + repeats : "") + (op != null ? ";byPlayerTerminal=1" : "");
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
}
