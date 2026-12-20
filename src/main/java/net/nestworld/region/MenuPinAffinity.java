package net.nestworld.region;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import javax.annotation.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.IModFileInfo;
import net.minecraftforge.items.SlotItemHandler;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * MENU-PIN-AFFINITY-001 (docs/MENU-PIN-AFFINITY-001.md): a player's open menu that belongs to a mod pinned to the
 * server main thread (any pin origin: world, config, session — incl. session pins requested by addons) is never
 * ticked on a region thread. Generic: the core only knows "namespace N is pinned", never why.
 *
 * <p>Owners of a menu (any one pinned ⇒ the menu is pinned):
 * <ol>
 *   <li>the registry namespace of {@code menu.getType()} ({@code BuiltInRegistries.MENU});</li>
 *   <li>the mod that defines the menu class (most-derived class first, vanilla/Forge/Core classes skipped) — covers a mod
 *       menu that reuses a vanilla {@link MenuType};</li>
 *   <li>the mods that define the menu's slot classes and the containers / item handlers those slots read — covers a
 *       vanilla menu class + vanilla type over a mod's inventory.</li>
 * </ol>
 * A menu whose type is null (other than the player's own {@link InventoryMenu}) or not registered has no provable
 * owner and is treated conservatively as pinned ({@link #NS_NULL_TYPE} / {@link #NS_UNREGISTERED}).
 *
 * <p>Kill switch {@code -Dnestworld.menuPinAffinity=false}: previous behaviour; the counters still record pinned
 * menus ticked off the main thread (negative control).
 */
public final class MenuPinAffinity {
    private static final Logger LOGGER = LogManager.getLogger("NestWorld/MenuPinAffinity");

    public static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("nestworld.menuPinAffinity", "true"));

    /** Conservative owner of a menu whose {@code getType()} is null and that is not the player's inventory menu. */
    public static final String NS_NULL_TYPE = "?null-type";
    /** Conservative owner of a menu whose type is not in {@code BuiltInRegistries.MENU}. */
    public static final String NS_UNREGISTERED = "?unregistered-type";

    // ---- counters (/nestworld menuaffinity, /nestworld status, /nestworld playertickexperiment status) ----
    /** Menu units MAIN ran because the menu is pinned and the player's tick runs (or may run) off the main thread. */
    static final Map<String, LongAdder> UNITS_ON_MAIN = new ConcurrentHashMap<>();
    /** Region-thread call sites that skipped the unit (MAIN ran it / runs it). */
    static final Map<String, LongAdder> REGION_SKIPS = new ConcurrentHashMap<>();
    /** Kill switch off: pinned menu units that ran off the main thread (negative control). */
    static final Map<String, LongAdder> PINNED_OFF_MAIN = new ConcurrentHashMap<>();
    /** Units of NOT pinned menus that ran on a region thread (by design), by menu class. */
    static final Map<String, LongAdder> UNPINNED_OFF_MAIN = new ConcurrentHashMap<>();
    /** Other broadcastChanges() calls of a pinned menu reached off the main thread, queued for MAIN. */
    static final Map<String, LongAdder> DEFERRED_BROADCASTS = new ConcurrentHashMap<>();
    /** Routed interactions (#31.4 experiments) kept on MAIN because the target / item / open menu is pinned. */
    static final Map<String, LongAdder> INTERACTIONS_ON_MAIN = new ConcurrentHashMap<>();
    static final LongAdder MAIN_DUPLICATE_SKIPS = new LongAdder();
    static volatile String lastMainUnitThread = "-", lastRegionSkipThread = "-", lastPinnedOffMainThread = "-",
            lastUnpinnedOffMainThread = "-";

    private static final ConcurrentHashMap<MenuType<?>, String> TYPE_NS = new ConcurrentHashMap<>();
    private static volatile Map<String, String> moduleToModId;

    private MenuPinAffinity() {}

    static void count(Map<String, LongAdder> m, String key) {
        if (m.size() < 256 || m.containsKey(key)) m.computeIfAbsent(key, k -> new LongAdder()).increment();
    }

    // ------------------------------------------------------------------------------------------------------------
    // Owner resolution
    // ------------------------------------------------------------------------------------------------------------

    /** The mod id that owns {@code c} (first non-vanilla/Forge class up the hierarchy), or null. Cached per class. */
    private static final ClassValue<String> CLASS_MOD = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> type) {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                String mod = modOfModule(c.getModule().getName());
                if (mod != null) return mod;
            }
            return "";
        }
    };

    @Nullable
    static String modOfClass(Class<?> c) {
        String m = CLASS_MOD.get(c);
        return m.isEmpty() ? null : m;
    }

    @Nullable
    private static String modOfModule(@Nullable String moduleName) {
        if (moduleName == null) return null;
        Map<String, String> map = moduleToModId;
        if (map == null) {
            map = buildModuleMap();
            if (map == null) return null;   // ModList not ready yet: do not cache a wrong answer
            moduleToModId = map;
        }
        String mod = map.get(moduleName);
        if (mod == null || "minecraft".equals(mod) || "forge".equals(mod)) return null;
        return mod;
    }

    @Nullable
    private static Map<String, String> buildModuleMap() {
        try {
            ModList ml = ModList.get();
            if (ml == null) return null;
            Map<String, String> m = new HashMap<>();
            for (IModFileInfo f : ml.getModFiles()) {
                if (f.getMods().isEmpty()) continue;
                try {
                    m.putIfAbsent(f.getFile().getSecureJar().name(), f.getMods().get(0).getModId());
                } catch (Throwable ignored) {
                    // one odd mod file must not disable the rest
                }
            }
            LOGGER.info("[MENU-PIN-AFFINITY] module->mod map built: {} mod files", m.size());
            return m;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Registry namespace of a menu's type; conservative markers for null / unregistered types. */
    static String typeNamespace(AbstractContainerMenu menu, @Nullable Player player) {
        MenuType<?> type;
        try {
            type = menu.getType();
        } catch (UnsupportedOperationException e) {
            type = null;
        }
        if (type == null) {
            if ((player != null && menu == player.inventoryMenu) || menu.getClass() == InventoryMenu.class) {
                return "minecraft";
            }
            return NS_NULL_TYPE;
        }
        return TYPE_NS.computeIfAbsent(type, t -> {
            ResourceLocation k = BuiltInRegistries.MENU.getKey(t);
            return k == null ? NS_UNREGISTERED : k.getNamespace();
        });
    }

    private static boolean pinned(@Nullable String ns) {
        return ns != null && NestworldPins.isModPinnedAnyOrigin(ns);
    }

    /**
     * The owner namespace that pins {@code menu} to MAIN, or null when no owner is pinned. Never throws (any failure
     * while inspecting the menu answers conservatively with the type namespace marker).
     */
    @Nullable
    public static String pinnedOwner(@Nullable AbstractContainerMenu menu, @Nullable Player player) {
        if (menu == null) return null;
        String typeNs;
        try {
            typeNs = typeNamespace(menu, player);
        } catch (Throwable t) {
            return NS_UNREGISTERED;
        }
        if (typeNs.startsWith("?")) return typeNs;
        if (pinned(typeNs)) return typeNs;
        try {
            String cls = modOfClass(menu.getClass());
            if (pinned(cls)) return cls;
            List<Slot> slots = menu.slots;
            for (int i = 0, n = slots.size(); i < n; i++) {
                Slot s = slots.get(i);
                if (s == null) continue;
                String m = modOfClass(s.getClass());
                if (pinned(m)) return m;
                if (s.container != null) {
                    m = modOfClass(s.container.getClass());
                    if (pinned(m)) return m;
                }
                if (s instanceof SlotItemHandler sih && sih.getItemHandler() != null) {
                    m = modOfClass(sih.getItemHandler().getClass());
                    if (pinned(m)) return m;
                }
            }
        } catch (Throwable t) {
            // a slot list changing under us (another thread) — answer from what is known: type not pinned
            return null;
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Routed interactions (#31.4 experiments): keep the call on MAIN when it touches a pinned mod
    // ------------------------------------------------------------------------------------------------------------

    /**
     * True = the routed-interaction dispatcher must not route this call to a region thread (the caller then runs the
     * vanilla call on MAIN, its normal fallback). Pinned = the player's open menu is pinned, or the item's / block's /
     * block entity's / entity type's mod is pinned, or the block entity type / position is pinned. Called on MAIN.
     */
    public static boolean keepInteractionOnMain(String kind, ServerPlayer player, @Nullable ServerLevel level,
                                                @Nullable BlockPos pos, @Nullable ItemStack item, @Nullable Entity target) {
        if (!ENABLED) return false;
        try {
            String owner = pinnedOwner(player.containerMenu, player);
            if (owner == null && item != null && !item.isEmpty()) {
                ResourceLocation k = BuiltInRegistries.ITEM.getKey(item.getItem());
                if (k != null && pinned(k.getNamespace())) owner = k.getNamespace();
            }
            if (owner == null && level != null && pos != null) {
                ResourceLocation k = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock());
                if (k != null && pinned(k.getNamespace())) owner = k.getNamespace();
                if (owner == null && NestworldRegionSystem.isInitialised()) {
                    NestworldPins pins = NestworldRegionSystem.get().getPins();
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be != null) {
                        ResourceLocation bk = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
                        if (bk != null && pins.isBePinned(bk.toString())) owner = bk.toString();
                    }
                    if (owner == null && !pins.isBePositionPinEmpty()
                            && pins.isBePositionPinned(level.dimension(), pos.asLong())) {
                        owner = "position:" + pos.toShortString();
                    }
                }
            }
            if (owner == null && target != null && NestworldRegionSystem.isInitialised()
                    && NestworldRegionSystem.get().getPins().isPinned(target.getType())) {
                ResourceLocation k = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType());
                owner = k == null ? "?entity" : k.toString();
            }
            if (owner == null) return false;
            count(INTERACTIONS_ON_MAIN, kind + " " + owner);
            return true;
        } catch (Throwable t) {
            return false;   // the dispatcher's own checks decide
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Status
    // ------------------------------------------------------------------------------------------------------------

    static long sum(Map<String, LongAdder> m) {
        long s = 0;
        for (LongAdder a : m.values()) s += a.sum();
        return s;
    }

    static String top(Map<String, LongAdder> m, int n) {
        List<Map.Entry<String, LongAdder>> l = new ArrayList<>(m.entrySet());
        l.sort((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(l.get(i).getKey()).append('=').append(l.get(i).getValue().sum());
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    /** One line for the compact {@code /nestworld status}; null when there is nothing to report. */
    @Nullable
    public static String compactSummary() {
        long onMain = sum(UNITS_ON_MAIN), offMain = sum(PINNED_OFF_MAIN), inter = sum(INTERACTIONS_ON_MAIN);
        if (ENABLED && onMain == 0 && offMain == 0 && inter == 0) return null;
        return (ENABLED ? "" : "OFF (kill switch) ") + "→MAIN " + onMain + " [" + top(UNITS_ON_MAIN, 3) + "]"
                + (offMain > 0 ? " pinned-off-main " + offMain : "") + (inter > 0 ? " interactions→MAIN " + inter : "");
    }

    public static List<String> statusLines() {
        List<String> out = new ArrayList<>();
        out.add("MENU-PIN-AFFINITY-001 menuPinAffinity=" + ENABLED
                + " menuUnitsOnMain=" + sum(UNITS_ON_MAIN)
                + " regionSkips=" + sum(REGION_SKIPS)
                + " mainDuplicateSkips=" + MAIN_DUPLICATE_SKIPS.sum()
                + " pinnedMenuUnitsOffMain(must be 0 when on)=" + sum(PINNED_OFF_MAIN)
                + " unpinnedMenuUnitsOffMain=" + sum(UNPINNED_OFF_MAIN)
                + " deferredBroadcasts=" + sum(DEFERRED_BROADCASTS)
                + " interactionsKeptOnMain=" + sum(INTERACTIONS_ON_MAIN));
        out.add("  threads: lastMainUnit=" + lastMainUnitThread + " lastRegionSkip=" + lastRegionSkipThread
                + " lastPinnedOffMain=" + lastPinnedOffMainThread + " lastUnpinnedOffMain=" + lastUnpinnedOffMainThread);
        out.add("  menu units on MAIN by owner: " + top(UNITS_ON_MAIN, 10));
        out.add("  region skips by owner: " + top(REGION_SKIPS, 10));
        out.add("  pinned menu units OFF main by owner: " + top(PINNED_OFF_MAIN, 10));
        out.add("  unpinned menu units off main by class: " + top(UNPINNED_OFF_MAIN, 10));
        out.add("  deferred broadcasts by owner: " + top(DEFERRED_BROADCASTS, 10));
        out.add("  interactions kept on MAIN: " + top(INTERACTIONS_ON_MAIN, 10));
        return out;
    }

    /** Startup self-test of the conservative owner rules (no world needed). */
    public static boolean selfTest() {
        boolean ok = true;
        StringBuilder fail = new StringBuilder();
        try {
            AbstractContainerMenu nullType = new AbstractContainerMenu(null, 0) {
                @Override public ItemStack quickMoveStack(Player p, int i) { return ItemStack.EMPTY; }
                @Override public boolean stillValid(Player p) { return true; }
            };
            if (!NS_NULL_TYPE.equals(pinnedOwner(nullType, null))) { ok = false; fail.append(" nullType"); }
            MenuType<AbstractContainerMenu> unregistered =
                    new MenuType<AbstractContainerMenu>((id, inv) -> null, net.minecraft.world.flag.FeatureFlags.VANILLA_SET);
            AbstractContainerMenu unreg = new AbstractContainerMenu(unregistered, 0) {
                @Override public ItemStack quickMoveStack(Player p, int i) { return ItemStack.EMPTY; }
                @Override public boolean stillValid(Player p) { return true; }
            };
            if (!NS_UNREGISTERED.equals(pinnedOwner(unreg, null))) { ok = false; fail.append(" unregistered"); }
            if (pinnedOwner(null, null) != null) { ok = false; fail.append(" null"); }
            if (modOfClass(MenuPinAffinity.class) != null || modOfClass(InventoryMenu.class) != null) {
                ok = false; fail.append(" coreClassOwned");
            }
        } catch (Throwable t) {
            ok = false;
            fail.append(" threw ").append(t);
        }
        LOGGER.info("[MENU-PIN-AFFINITY SELF-TEST] {}{} (flag menuPinAffinity={})", ok ? "PASS" : "FAIL",
                ok ? "" : fail.toString(), ENABLED);
        return ok;
    }
}
