package net.nestworld.compat.ae2.glue;

import appeng.api.config.Actionable;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.IInWorldGridNodeHost;
import appeng.api.networking.GridHelper;
import appeng.api.networking.security.IActionSource;
import appeng.api.parts.IPart;
import appeng.api.parts.IPartItem;
import appeng.api.parts.PartHelper;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.upgrades.IUpgradeableObject;
import appeng.blockentity.AEBaseInvBlockEntity;
import appeng.helpers.InterfaceLogicHost;
import appeng.helpers.patternprovider.PatternProviderLogicHost;
import appeng.parts.automation.IOBusPart;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * AE2-CUBEWARPER-MODEL-A-001 — TEST-ONLY rig base builder (needs {@code -Dnestworld.compatAe2.rigTools=true}). Builds a
 * small synthetic AE2 base out of the Cube Warper pack's blocks with AE2's own API (PartHelper, pattern encoding,
 * drives / cells), so that every model A classification of the pack census occurs at least once. Deterministic: the
 * same command at the same position builds the same base. Positions of every built station are appended to
 * {@code <world>/nestworld-rigbase.txt} (used by {@code rigbase count} and documented in
 * docs/compat/AE2-CUBEWARPER-MODEL-A.md). Missing blocks / items of an absent mod are skipped and listed.
 *
 * <pre>
 *   nwcompatae2 rigbase build main    &lt;x y z&gt;   — grid A (expected CLAIMABLE): controller, drives, loops, providers, …
 *   nwcompatae2 rigbase build refused &lt;x y z&gt;   — one small grid per deliberate refusal / inline class
 *   nwcompatae2 rigbase build hex     &lt;x y z&gt;   — small grid for a non-region-managed dimension (run with execute in …)
 *   nwcompatae2 rigbase link                   — (re)set the aewireless slave frequency after the master registered
 *   nwcompatae2 rigbase fill                   — put the conservation tracer stock into every built grid
 *   nwcompatae2 rigbase freeze | thaw          — clear / restore export-bus configs (quiesce the loops for an exact count)
 *   nwcompatae2 rigbase count                  — tracer count: network + every container of the built stations
 * </pre>
 */
public final class RigBase {
    private RigBase() {}

    static final String FILE = "nestworld-rigbase.txt";
    /** Conservation tracer: never used by a pattern, only moved by the loops. */
    static final Item TRACER = Items.IRON_INGOT;
    static final long TRACER_STOCK = 50_000;
    static final String FREQ = "nwrig";

    private static final List<String> log = new ArrayList<>();
    private static final List<String> missing = new ArrayList<>();
    private static FakePlayer fake;

    // ------------------------------------------------------------------ helpers

    private static Block block(String id) {
        Block b = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(id));
        if (b == null || b == net.minecraft.world.level.block.Blocks.AIR && !id.equals("minecraft:air")) { missing.add(id); return null; }
        return b;
    }

    private static Item item(String id) {
        Item i = ForgeRegistries.ITEMS.getValue(new ResourceLocation(id));
        if (i == null || i == Items.AIR) { missing.add(id); return null; }
        return i;
    }

    private static boolean place(ServerLevel l, BlockPos p, String id) {
        Block b = block(id);
        if (b == null) return false;
        l.setBlock(p, b.defaultBlockState(), 3);
        return true;
    }

    private static <T extends BlockEntity> T be(ServerLevel l, BlockPos p, Class<T> c) {
        BlockEntity b = l.getBlockEntity(p);
        return c.isInstance(b) ? c.cast(b) : null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static IPart part(ServerLevel l, BlockPos p, Direction side, String id) {
        Item i = item(id);
        if (!(i instanceof IPartItem pi)) { if (i != null) missing.add(id + " (not a part)"); return null; }
        IPart part = PartHelper.setPart(l, p, side, fake, pi);
        if (part == null) log.add("part not placed: " + id + " at " + p.toShortString() + " " + side);
        return part;
    }

    private static void cable(ServerLevel l, BlockPos p) {
        part(l, p, null, "ae2:fluix_glass_cable");
    }

    private static void cableLine(ServerLevel l, BlockPos from, Direction dir, int n) {
        for (int i = 0; i < n; i++) cable(l, from.relative(dir, i));
    }

    private static void speed(Object o, int n) {
        Item card = item("ae2:speed_card");
        if (card == null || !(o instanceof IUpgradeableObject u)) return;
        for (int i = 0; i < n; i++) u.getUpgrades().addItems(new ItemStack(card));
    }

    private static void busConfig(IPart part, Item what) {
        if (part instanceof IOBusPart bus && what != null) bus.getConfig().setStack(0, new GenericStack(AEItemKey.of(what), 1));
    }

    /** Use an item on an (empty) position as a sneaking or standing fake player — the player placement path. */
    private static boolean use(ServerLevel l, BlockPos p, String itemId, boolean sneak) {
        Item i = item(itemId);
        if (i == null) return false;
        ItemStack s = new ItemStack(i);
        fake.setItemInHand(InteractionHand.MAIN_HAND, s);
        fake.setShiftKeyDown(sneak);
        try {
            var r = s.useOn(new UseOnContext(fake, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(p), Direction.UP, p, false)));
            if (!r.consumesAction()) log.add("use " + itemId + " at " + p.toShortString() + " -> " + r);
            return r.consumesAction();
        } finally {
            fake.setShiftKeyDown(false);
            fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        }
    }

    private static void drive(ServerLevel l, BlockPos p, String driveId, ItemStack... cells) {
        if (!place(l, p, driveId)) return;
        var d = be(l, p, AEBaseInvBlockEntity.class);
        if (d == null) { log.add("no drive BE at " + p.toShortString()); return; }
        for (int i = 0; i < cells.length && i < d.getInternalInventory().size(); i++) {
            if (!cells[i].isEmpty()) d.getInternalInventory().setItemDirect(i, cells[i]);
        }
        d.setChanged();
    }

    private static ItemStack stack(String id) {
        Item i = item(id);
        return i == null ? ItemStack.EMPTY : new ItemStack(i);
    }

    private static ItemStack creativeCell(Item... items) {
        try {
            return appeng.items.storage.CreativeCellItem.ofItems(items);
        } catch (Throwable t) {
            log.add("creative cell: " + t);
            return ItemStack.EMPTY;
        }
    }

    /** A valid crafting pattern for {@code output} with the given 3x3 inputs (null = empty), decoded by AE2 to prove it. */
    private static ItemStack craftPattern(ServerLevel l, Item output, int count, Item... grid) {
        ItemStack[] in = new ItemStack[9];
        for (int i = 0; i < 9; i++) in[i] = i < grid.length && grid[i] != null ? new ItemStack(grid[i]) : ItemStack.EMPTY;
        for (CraftingRecipe r : l.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            ItemStack res = r.getResultItem(l.registryAccess());
            if (res.getItem() != output) continue;
            try {
                ItemStack pat = PatternDetailsHelper.encodeCraftingPattern(r, in, res.copy(), false, false);
                if (PatternDetailsHelper.decodePattern(pat, l) != null) return pat;
            } catch (Throwable ignored) {
                // not this recipe
            }
        }
        log.add("no valid crafting pattern for " + ForgeRegistries.ITEMS.getKey(output));
        return ItemStack.EMPTY;
    }

    private static ItemStack procPattern(Item in, int nIn, Item out, int nOut) {
        if (in == null || out == null) return ItemStack.EMPTY;
        return PatternDetailsHelper.encodeProcessingPattern(new GenericStack[] { new GenericStack(AEItemKey.of(in), nIn) },
                new GenericStack[] { new GenericStack(AEItemKey.of(out), nOut) });
    }

    private static void patterns(Object host, ItemStack... pats) {
        if (!(host instanceof PatternProviderLogicHost h)) { log.add("not a pattern provider: " + host); return; }
        for (ItemStack p : pats) if (!p.isEmpty()) h.getLogic().getPatternInv().addItems(p);
    }

    private static void ifaceStock(Object host, Item what, int n) {
        if (host instanceof InterfaceLogicHost h && what != null) h.getInterfaceLogic().getConfig().setStack(0, new GenericStack(AEItemKey.of(what), n));
    }

    private static Object call(Object target, String method, Class<?>[] types, Object... args) {
        try {
            var m = target.getClass().getMethod(method, types);
            return m.invoke(target, args);
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.add("reflect " + target.getClass().getSimpleName() + "." + method + ": " + e);
            return null;
        }
    }

    private static void record(ServerLevel l, String kind, BlockPos a, BlockPos b) {
        try {
            Path f = l.getServer().getWorldPath(LevelResource.ROOT).resolve(FILE);
            String line = l.dimension().location() + " " + a.getX() + " " + a.getY() + " " + a.getZ() + " " + b.getX() + " " + b.getY()
                    + " " + b.getZ() + " " + kind + "\n";
            Files.writeString(f, line, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception e) {
            log.add("record failed: " + e);
        }
    }

    private static void forceload(ServerLevel l, BlockPos a, BlockPos b) {
        for (int cx = Math.min(a.getX(), b.getX()) >> 4; cx <= Math.max(a.getX(), b.getX()) >> 4; cx++)
            for (int cz = Math.min(a.getZ(), b.getZ()) >> 4; cz <= Math.max(a.getZ(), b.getZ()) >> 4; cz++) {
                l.setChunkForced(cx, cz, true);
                l.getChunk(cx, cz);                       // load now: a setBlock into a not-yet-loaded chunk is dropped
            }
    }

    private static void clear(ServerLevel l, BlockPos a, BlockPos b) {
        for (BlockPos p : BlockPos.betweenClosed(a, b)) if (!l.getBlockState(p).isAir()) l.setBlock(p, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2 | 16);
    }

    private static void begin(ServerLevel l) {
        log.clear();
        missing.clear();
        fake = FakePlayerFactory.get(l, new com.mojang.authlib.GameProfile(UUID.fromString("6e9a1c2e-0000-4000-8000-00000000aeaa"), "nw_rigbase"));
    }

    private static String end(String what, BlockPos a, BlockPos b) {
        return "rigbase " + what + " built " + a.toShortString() + " .. " + b.toShortString() + (missing.isEmpty() ? "" : " | MISSING " + missing)
                + (log.isEmpty() ? "" : " | NOTES " + log);
    }

    /** Export bus on the backbone side → container at {@code c} → import bus from the cable east of it (loop). */
    private static void loop(ServerLevel l, BlockPos backbone, Direction side, String containerId, boolean useItem, String exportId, String importId) {
        BlockPos c = backbone.relative(side);
        boolean ok = useItem ? use(l, c, containerId, true) : place(l, c, containerId);
        if (!ok) return;
        IPart ex = part(l, backbone, side, exportId);
        busConfig(ex, TRACER);
        speed(ex, 2);
        BlockPos side2 = backbone.east().relative(side);       // cable next to the container, connected to the backbone
        cable(l, side2);
        IPart im = part(l, side2, Direction.WEST, importId);
        speed(im, 2);
    }

    // ------------------------------------------------------------------ stations

    public static String buildMain(ServerLevel l, BlockPos o) {
        begin(l);
        BlockPos a = o.offset(-2, -3, -4), b = o.offset(46, 4, 4);
        forceload(l, a, b);
        clear(l, a, b);
        Direction S = Direction.SOUTH, N = Direction.NORTH;
        cableLine(l, o, Direction.EAST, 43);
        // power, controller, storage
        place(l, o.west(), "ae2:controller");
        place(l, o.north(), "ae2:creative_energy_cell");
        drive(l, o.east(1).north(), "ae2:drive",
                creativeCell(Items.OAK_LOG, Items.COBBLESTONE), stack("ae2:item_storage_cell_64k"), stack("ae2:item_storage_cell_64k"),
                stack("ae2:fluid_storage_cell_64k"), stack("appflux:fe_creative_cell"));
        drive(l, o.east(2).north(), "expatternprovider:ex_drive", stack("ae2:item_storage_cell_64k"));
        // crafting CPUs: none here — the CraftLoad fixture (testCraftLoad, testCraftLoadCpus=8) places 8 two-block CPUs on
        // free cable sides of the largest grid once, as on the WP3B rig
        // circulation 1: export bus → vanilla chest → hopper → interface (pipe ingress) → network
        BlockPos chest = o.east(4).south();
        place(l, chest, "minecraft:chest");
        IPart ex1 = part(l, o.east(4), S, "ae2:export_bus");
        busConfig(ex1, TRACER);
        speed(ex1, 4);
        BlockPos hop = chest.below();
        l.setBlock(hop, net.minecraft.world.level.block.Blocks.HOPPER.defaultBlockState()
                .setValue(net.minecraft.world.level.block.HopperBlock.FACING, N), 3);
        place(l, o.east(4).below(), "ae2:interface");       // under the backbone, fed by the hopper from the south
        // loops (export bus → container → import bus): vanilla chest, Mekanism bin, IE crate, Sophisticated backpack
        loop(l, o.east(6), S, "minecraft:barrel", false, "ae2:export_bus", "ae2:import_bus");
        loop(l, o.east(8), S, "mekanism:basic_bin", false, "ae2:export_bus", "ae2:import_bus");
        loop(l, o.east(10), S, "immersiveengineering:crate", false, "ae2:export_bus", "ae2:import_bus");
        loop(l, o.east(12), S, "sophisticatedbackpacks:backpack", true, "ae2:export_bus", "ae2:import_bus");
        loop(l, o.east(14), S, "minecraft:chest", false, "expatternprovider:ex_export_bus_part", "expatternprovider:ex_import_bus_part");
        // Mekanism logistical transporter between an export bus and a chest (region-ticked transmitter, foreign guard)
        BlockPos tp = o.east(43).south();
        cable(l, o.east(43));
        if (place(l, tp, "mekanism:basic_logistical_transporter")) {
            place(l, tp.south(), "minecraft:chest");
            IPart tex = part(l, o.east(43), S, "ae2:export_bus");
            busConfig(tex, TRACER);
            speed(tex, 2);
            cable(l, o.east(44));
            cable(l, o.east(44).south());
            cable(l, o.east(44).south(2));
            IPart tim = part(l, o.east(44).south(2), Direction.WEST, "ae2:import_bus");
            speed(tim, 2);
        }
        // interfaces: AE2 part + block, ExtendedAE block / oversize block / parts (stock tracer → interface storage)
        ifaceStock(part(l, o.east(16), N, "ae2:cable_interface"), TRACER, 64);
        ifaceStock(placeGet(l, o.east(17).north(), "expatternprovider:ex_interface"), TRACER, 64);
        ifaceStock(placeGet(l, o.east(18).north(), "expatternprovider:oversize_interface"), TRACER, 64);
        ifaceStock(part(l, o.east(16), S, "expatternprovider:ex_interface_part"), TRACER, 64);
        ifaceStock(part(l, o.east(17), S, "expatternprovider:oversize_interface_part"), TRACER, 64);
        // crafting: AE2 provider + assembler, ExtendedAE provider + ex assembler
        Item log_ = Items.OAK_LOG, pl = Items.OAK_PLANKS, st = Items.STICK, co = Items.COBBLESTONE;
        Object pp = placeGet(l, o.east(19).north(), "ae2:pattern_provider");
        place(l, o.east(19).north(2), "ae2:molecular_assembler");
        patterns(pp, craftPattern(l, pl, 4, log_), craftPattern(l, st, 4, pl, null, null, pl),
                craftPattern(l, Items.CRAFTING_TABLE, 1, pl, pl, null, pl, pl), craftPattern(l, Items.CHEST, 1, pl, pl, pl, pl, null, pl, pl, pl, pl),
                craftPattern(l, Items.LEVER, 1, null, st, null, null, co));
        Object xp = placeGet(l, o.east(21).north(), "expatternprovider:ex_pattern_provider");
        place(l, o.east(21).north(2), "expatternprovider:ex_molecular_assembler");
        patterns(xp, craftPattern(l, Items.COBBLESTONE_SLAB, 6, null, null, null, null, null, null, co, co, co),
                craftPattern(l, Items.COBBLESTONE_STAIRS, 4, co, null, null, co, co, null, co, co, co),
                craftPattern(l, Items.COBBLESTONE_WALL, 6, null, null, null, co, co, co, co, co, co),
                craftPattern(l, Items.OAK_SLAB, 6, null, null, null, null, null, null, pl, pl, pl),
                craftPattern(l, Items.STONE_PICKAXE, 1, co, co, co, null, st, null, null, st, null));
        // processing into machines powered by AppliedFlux accessors (FE from the creative FE cell)
        machine(l, o.east(23), "mekanism:crusher", "ae2:cable_pattern_provider", false);
        machine(l, o.east(26), "thermal:machine_pulverizer", "ae2:cable_pattern_provider", true);
        machine(l, o.east(29), "enderio:sag_mill", "expatternprovider:ex_pattern_provider_part", false);
        // NO_TOUCH parts facing typed blocks (ME terminal, crafting terminal, requester terminal, ExtendedAE terminals)
        place(l, o.east(32).south(), "minecraft:barrel");
        part(l, o.east(32), S, "ae2:terminal");
        place(l, o.east(32).north(), "minecraft:barrel");
        part(l, o.east(32), N, "merequester:requester_terminal");
        place(l, o.east(33).south(), "minecraft:barrel");
        part(l, o.east(33), S, "ae2:crafting_terminal");
        place(l, o.east(33).north(), "minecraft:barrel");
        part(l, o.east(33), N, "expatternprovider:ex_crafting_terminal");
        place(l, o.east(34).south(), "minecraft:barrel");
        part(l, o.east(34), S, "expatternprovider:ex_pattern_access_part");
        // MAIN-serviced hosts: ME Requester (requests 64 sticks, crafted on demand), WAP + infinity booster card, charger,
        // ExtendedAE IO port / inscriber / circuit cutter / crystal fixer
        place(l, o.east(35).north(), "merequester:requester");     // request set by `rigbase fill` (needs a formed grid)
        Object wap = placeGet(l, o.east(36).north(), "ae2:wireless_access_point");
        Item card = item("aeinfinitybooster:infinity_card");
        if (wap instanceof AEBaseInvBlockEntity w && card != null) w.getInternalInventory().insertItem(0, new ItemStack(card), false);
        place(l, o.east(37).north(), "ae2:charger");
        place(l, o.east(37).north().above(), "ae2:inscriber");    // connects through the charger below
        place(l, o.east(38).north(), "expatternprovider:ex_io_port");
        place(l, o.east(39).north(), "expatternprovider:ex_inscriber");
        place(l, o.east(40).north(), "expatternprovider:circuit_cutter");
        if (place(l, o.east(41).north(), "expatternprovider:crystal_fixer")) {
            var cf = be(l, o.east(41).north(), AEBaseInvBlockEntity.class);
            ItemStack fuel = stack("ae2:charged_certus_quartz_crystal");
            if (cf != null && !fuel.isEmpty()) { fuel.setCount(64); cf.getInternalInventory().setItemDirect(0, fuel); cf.setChanged(); }
            for (BlockPos q : new BlockPos[] { o.east(41).north(2), o.east(42).north(), o.east(41).north().above(), o.east(41).north().below() })
                place(l, q, "ae2:quartz_block");
        }
        // EnderIO ME conduit as a link: backbone → conduit → cable → drive behind it
        BlockPos cd = o.east(42).south();
        if (use(l, cd, "enderio:me_conduit", false)) {
            cable(l, cd.south());
            place(l, cd.south(2), "ae2:energy_cell");     // connects on every side (a drive's front face does not)
        }
        // aewireless master transceiver (the hex base's slave links to it: one grid across two dimensions)
        Object tr = placeGet(l, o.east(41).south(), "aewireless:wireless_transceiver");
        if (tr != null) {
            call(tr, "setPlacerId", new Class<?>[] { UUID.class, String.class }, null, null);
            call(tr, "setMasterMode", new Class<?>[] { boolean.class }, true);
            call(tr, "setFrequency", new Class<?>[] { String.class }, FREQ);
        }
        // threshold level emitter facing air, part flux accessor facing a Thermal machine
        part(l, o.east(35), S, "expatternprovider:threshold_level_emitter");
        record(l, "main", a, b);
        return end("main", a, b);
    }

    /** cable pattern provider (or ExtendedAE part) facing the machine, accessor next to it, import bus above it. */
    private static void machine(ServerLevel l, BlockPos bb, String machineId, String providerPart, boolean partAccessor) {
        BlockPos m = bb.south();
        if (!place(l, m, machineId)) return;
        IPart pp = part(l, bb, Direction.SOUTH, providerPart);
        patterns(pp, procPattern(Items.COBBLESTONE, 1, Items.GRAVEL, 1));
        if (partAccessor) {
            cable(l, bb.east().south());
            part(l, bb.east().south(), Direction.WEST, "appflux:part_flux_accessor");
        } else {
            place(l, bb.east().south(), "appflux:flux_accessor");
        }
        cable(l, bb.above());
        cable(l, m.above());
        IPart im = part(l, m.above(), Direction.DOWN, "ae2:import_bus");
        speed(im, 2);
    }

    private static Object placeGet(ServerLevel l, BlockPos p, String id) {
        return place(l, p, id) ? l.getBlockEntity(p) : null;
    }

    public static String buildRefused(ServerLevel l, BlockPos o) {
        begin(l);
        BlockPos a = o.offset(-1, -1, -2), b = o.offset(40, 3, 3);
        forceload(l, a, b);
        clear(l, a, b);
        // R1: storage bus on a vanilla chest (uncovered class-2 → B)
        small(l, o, 0);
        place(l, o.south(), "minecraft:chest");
        part(l, o, Direction.SOUTH, "ae2:storage_bus");
        // R2: storage bus on Storage Drawers
        small(l, o.east(5), 0);
        place(l, o.east(5).south(), "storagedrawers:oak_full_drawers_1");
        part(l, o.east(5), Direction.SOUTH, "ae2:storage_bus");
        // R3: Create Stock Bridge + packager + chest (explicit refusal: foreign storage/crafting provider)
        small(l, o.east(10), 0);
        place(l, o.east(10).south(), "createstockbridge:ae_bridge");
        place(l, o.east(10).south(2), "create:packager");
        place(l, o.east(10).south(3), "minecraft:chest");
        // R4: formation plane (GridWorkerEligibility DENY: grid stays inline on MAIN)
        small(l, o.east(15), 0);
        part(l, o.east(15), Direction.SOUTH, "ae2:formation_plane");
        // R5: AE2 hosts outside the audited lists (census only): inscriber, ME chest, IO port, vibration chamber, ex charger
        small(l, o.east(20), 0);
        place(l, o.east(20).south(), "ae2:inscriber");
        place(l, o.east(21).south(), "ae2:chest");
        place(l, o.east(22).south(), "ae2:io_port");
        place(l, o.east(23).south(), "ae2:vibration_chamber");
        place(l, o.east(24).south(), "expatternprovider:ex_charger");
        cable(l, o.east(21));
        cable(l, o.east(22));
        cable(l, o.east(23));
        cable(l, o.east(24));
        // R6: ExtendedAE tag storage bus on a chest
        small(l, o.east(30), 0);
        place(l, o.east(30).south(), "minecraft:chest");
        part(l, o.east(30), Direction.SOUTH, "expatternprovider:tag_storage_bus");
        // R7: dispenser with an AE2 entropy manipulator facing water (AE2-IBLOCKTOOL-USEON-001 check)
        BlockPos disp = o.east(35);
        l.setBlock(disp, net.minecraft.world.level.block.Blocks.DISPENSER.defaultBlockState()
                .setValue(net.minecraft.world.level.block.DispenserBlock.FACING, Direction.SOUTH), 3);
        l.setBlock(disp.south(), net.minecraft.world.level.block.Blocks.WATER.defaultBlockState(), 3);
        var dbe = be(l, disp, net.minecraft.world.level.block.entity.DispenserBlockEntity.class);
        Item em = item("ae2:entropy_manipulator");
        if (dbe != null && em != null) {
            ItemStack s = new ItemStack(em);
            s.getOrCreateTag().putDouble("internalCurrentPower", 200_000d);
            dbe.setItem(0, s);
        }
        record(l, "refused", a, b);
        return end("refused", a, b);
    }

    /** F2 (pinned-mode neighbour affinity): flux accessor fed by a region-ticked Thermal stirling dynamo; ME chest fed by a
     *  region-ticked hopper. Without the affinity both neighbours tick on a region thread and reach the AE2 network / cell. */
    public static String buildAffinity(ServerLevel l, BlockPos o) {
        begin(l);
        BlockPos a = o.offset(-1, -1, -2), b = o.offset(8, 4, 2);
        forceload(l, a, b);
        clear(l, a, b);
        cableLine(l, o, Direction.EAST, 6);
        place(l, o.north(), "ae2:creative_energy_cell");
        drive(l, o.east().north(), "ae2:drive", stack("appflux:fe_creative_cell"), stack("ae2:item_storage_cell_64k"));
        // accessor south of the cable at east(2); dynamo south of the accessor, facing it (north)
        BlockPos acc = o.east(2).south(), dyn = acc.south();
        place(l, acc, "appflux:flux_accessor");
        if (place(l, dyn, "thermal:dynamo_stirling")) {
            var st = l.getBlockState(dyn);
            for (var prop : st.getProperties()) {
                if (prop.getName().equals("facing") && prop instanceof net.minecraft.world.level.block.state.properties.DirectionProperty dp
                        && dp.getPossibleValues().contains(Direction.NORTH)) l.setBlock(dyn, st.setValue(dp, Direction.NORTH), 3);
            }
            var de = l.getBlockEntity(dyn);
            var h = de == null ? null : de.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null);
            if (h != null) for (int i = 0; i < 4; i++) h.insertItem(0, new ItemStack(Items.COAL_BLOCK, 64), false);
            else log.add("dynamo: no item handler");
        }
        // ME chest south of the cable at east(4) with a 64k cell; hopper on top fed by a chest above (cobblestone)
        BlockPos mc = o.east(4).south();
        if (place(l, mc, "ae2:chest")) {
            var ce = be(l, mc, appeng.blockentity.storage.ChestBlockEntity.class);
            if (ce != null) { ce.getInternalInventory().insertItem(1, stack("ae2:item_storage_cell_64k"), false); ce.setChanged(); }
            else log.add("no ME chest BE");
            l.setBlock(mc.above(), net.minecraft.world.level.block.Blocks.HOPPER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.HopperBlock.FACING, Direction.DOWN), 3);
            place(l, mc.above(2), "minecraft:chest");
            var src = l.getBlockEntity(mc.above(2));
            var sh = src == null ? null : src.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null);
            if (sh != null) for (int i = 0; i < sh.getSlots(); i++) sh.insertItem(i, new ItemStack(Items.COBBLESTONE, 64), false);
        }
        record(l, "affinity", a, b);
        return end("affinity", a, b);
    }

    /** Creative energy cell + cable stub: a grid of its own at o. */
    private static void small(ServerLevel l, BlockPos o, int unused) {
        place(l, o.north(), "ae2:creative_energy_cell");
        cable(l, o);
    }

    public static String buildHex(ServerLevel l, BlockPos o) {
        begin(l);
        BlockPos a = o.offset(-2, -3, -3), b = o.offset(14, 3, 3);
        forceload(l, a, b);
        clear(l, a, b);
        place(l, o.north(), "ae2:creative_energy_cell");
        if (!(l.getBlockEntity(o.north()) instanceof IInWorldGridNodeHost)) {
            // first touch of a not-yet-generated chunk of this level: the block did not stick; the chunks are forced now
            record(l, "hex", a, b);
            return "rigbase hex: chunks were not ready (forced now) — run the same command again";
        }
        cableLine(l, o, Direction.EAST, 12);
        place(l, o.north(), "ae2:creative_energy_cell");
        drive(l, o.east(1).north(), "ae2:drive", creativeCell(Items.OAK_LOG, Items.COBBLESTONE), stack("ae2:item_storage_cell_64k"));
        loop(l, o.east(3), Direction.SOUTH, "minecraft:chest", false, "ae2:export_bus", "ae2:import_bus");
        ifaceStock(placeGet(l, o.east(5).north(), "ae2:interface"), TRACER, 64);
        Object pp = placeGet(l, o.east(6).north(), "ae2:pattern_provider");
        place(l, o.east(6).north(2), "ae2:molecular_assembler");
        patterns(pp, craftPattern(l, Items.OAK_PLANKS, 4, Items.OAK_LOG),
                craftPattern(l, Items.STICK, 4, Items.OAK_PLANKS, null, null, Items.OAK_PLANKS));
        machine(l, o.east(8), "mekanism:crusher", "ae2:cable_pattern_provider", false);
        // interface PART written by a MAIN-ticked hopper (this dimension is not region-managed): export bus → chest → hopper
        // → cable-bus side with an interface part (IFACE-PART-GUARD negative control: testNoIfacePartGuard)
        BlockPos hc = o.east(10).south();
        if (place(l, hc, "minecraft:chest")) {
            IPart hex = part(l, o.east(10), Direction.SOUTH, "ae2:export_bus");
            busConfig(hex, TRACER);
            speed(hex, 4);
            cable(l, o.east(10).below());
            part(l, o.east(10).below(), Direction.SOUTH, "ae2:cable_interface");
            l.setBlock(hc.below(), net.minecraft.world.level.block.Blocks.HOPPER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.HopperBlock.FACING, Direction.NORTH), 3);
        }
        // aewireless slave: frequency set by `rigbase link` once the master (main base) has registered
        Object tr = placeGet(l, o.east(11).north(), "aewireless:wireless_transceiver");
        if (tr != null) call(tr, "setPlacerId", new Class<?>[] { UUID.class, String.class }, null, null);
        record(l, "hex", a, b);
        return end("hex", a, b);
    }

    // ------------------------------------------------------------------ operations on built stations

    record Box(ResourceKey<Level> dim, BlockPos a, BlockPos b, String kind) {}

    static List<Box> boxes(MinecraftServer s) {
        java.util.LinkedHashSet<Box> out = new java.util.LinkedHashSet<>();   // a rebuilt station is recorded once
        try {
            Path f = s.getWorldPath(LevelResource.ROOT).resolve(FILE);
            if (!Files.exists(f)) return new ArrayList<>(out);
            for (String line : Files.readAllLines(f)) {
                String[] t = line.trim().split(" ");
                if (t.length < 8) continue;
                out.add(new Box(ResourceKey.create(Registries.DIMENSION, new ResourceLocation(t[0])),
                        new BlockPos(Integer.parseInt(t[1]), Integer.parseInt(t[2]), Integer.parseInt(t[3])),
                        new BlockPos(Integer.parseInt(t[4]), Integer.parseInt(t[5]), Integer.parseInt(t[6])), t[7]));
            }
        } catch (Exception e) {
            log.add("boxes: " + e);
        }
        return new ArrayList<>(out);
    }

    /** Force + load the chunks of every built box again (hexahedron levels do not restore forced chunks at startup). */
    public static String load(MinecraftServer s) {
        int n = 0;
        for (Box bx : boxes(s)) {
            ServerLevel l = s.getLevel(bx.dim);
            if (l == null) continue;
            forceload(l, bx.a, bx.b);
            n++;
        }
        return "rigbase load: boxes " + n;
    }

    public static String link(MinecraftServer s) {
        int n = 0;
        for (Box bx : boxes(s)) {
            ServerLevel l = s.getLevel(bx.dim);
            if (l == null || !bx.kind.equals("hex")) continue;
            for (BlockPos p : BlockPos.betweenClosed(bx.a, bx.b)) {
                BlockEntity e = l.getBlockEntity(p);
                if (e != null && e.getClass().getName().equals("com.aewireless.block.WirelessConnectBlockEntity")) {
                    // aewireless saves placerId only when non-null; the builder's transceivers have none, so after a reload
                    // the slave link's owner uuid is null and it never finds the master (player-placed ones carry a UUID):
                    // set it again, then the frequency (a no-op when unchanged; the BE tick connects every 20 ticks)
                    call(e, "setPlacerId", new Class<?>[] { UUID.class, String.class }, null, null);
                    call(e, "setFrequency", new Class<?>[] { String.class }, FREQ);
                    n++;
                }
            }
        }
        return "rigbase link: slave transceivers set to '" + FREQ + "': " + n + (log.isEmpty() ? "" : " " + log);
    }

    /** Every distinct grid touched by the built boxes (by node host). */
    static Map<IGrid, String> grids(MinecraftServer s) {
        Map<IGrid, String> out = new LinkedHashMap<>();
        for (Box bx : boxes(s)) {
            ServerLevel l = s.getLevel(bx.dim);
            if (l == null) continue;
            for (BlockPos p : BlockPos.betweenClosed(bx.a, bx.b)) {
                IInWorldGridNodeHost h = GridHelper.getNodeHost(l, p);
                if (h == null) continue;
                for (Direction d : Direction.values()) {
                    IGridNode n = h.getGridNode(d);
                    if (n != null && n.getGrid() != null) out.putIfAbsent(n.getGrid(), bx.kind + "@" + l.dimension().location() + " " + p.toShortString());
                }
                IGridNode n = h.getGridNode(null);
                if (n != null && n.getGrid() != null) out.putIfAbsent(n.getGrid(), bx.kind + "@" + l.dimension().location() + " " + p.toShortString());
            }
        }
        return out;
    }

    public static String fill(MinecraftServer s) {
        StringBuilder sb = new StringBuilder("rigbase fill:");
        for (Box bx : boxes(s)) {                                 // ME Requester: keep 64 sticks stocked (crafted on demand)
            ServerLevel l = s.getLevel(bx.dim);
            if (l == null) continue;
            for (BlockPos p : BlockPos.betweenClosed(bx.a, bx.b)) {
                BlockEntity e = l.getBlockEntity(p);
                if (e == null || !e.getClass().getName().equals("com.almostreliable.merequester.requester.RequesterBlockEntity")) continue;
                Object reqs = call(e, "getRequests", new Class<?>[0]);
                if (reqs != null) call(reqs, "insert", new Class<?>[] { int.class, AEKey.class, long.class, Actionable.class },
                        0, AEItemKey.of(Items.STICK), 64L, Actionable.MODULATE);
                sb.append(" requester@").append(p.toShortString());
            }
        }
        for (var e : grids(s).entrySet()) {
            if (!e.getValue().startsWith("main")) continue;
            long got = e.getKey().getStorageService().getInventory().insert(AEItemKey.of(TRACER), TRACER_STOCK, Actionable.MODULATE,
                    IActionSource.empty());
            sb.append(" ").append(e.getValue()).append(" +").append(got).append(" ").append(ForgeRegistries.ITEMS.getKey(TRACER));
        }
        return sb.toString();
    }

    private static final Map<String, GenericStack> FROZEN = new LinkedHashMap<>();

    /** Clear (freeze) or restore (thaw) the first config slot of every export bus in the built boxes. */
    public static String freeze(MinecraftServer s, boolean freeze) {
        int n = 0;
        for (Box bx : boxes(s)) {
            ServerLevel l = s.getLevel(bx.dim);
            if (l == null) continue;
            for (BlockPos p : BlockPos.betweenClosed(bx.a, bx.b)) {
                var host = PartHelper.getPartHost(l, p);
                if (host == null) continue;
                for (Direction d : Direction.values()) {
                    if (!(host.getPart(d) instanceof IOBusPart bus) || bus.getClass().getSimpleName().contains("Import")) continue;
                    String k = l.dimension().location() + " " + p.toShortString() + " " + d;
                    if (freeze) {
                        GenericStack g = bus.getConfig().getStack(0);
                        if (g == null) continue;
                        FROZEN.put(k, g);
                        bus.getConfig().setStack(0, null);
                        n++;
                    } else {
                        GenericStack g = FROZEN.remove(k);
                        if (g != null) { bus.getConfig().setStack(0, g); n++; }
                    }
                }
            }
        }
        return "rigbase " + (freeze ? "freeze" : "thaw") + ": export buses " + n;
    }

    /** Tracer count: AE2 network contents (grids of the boxes) + every Forge item handler in the boxes that is not an AE2
     *  grid node host (chests, bins, crate, backpack, hoppers, machines), + AE2 interface storage. Exact at quiescence. */
    public static String count(MinecraftServer s) {
        AEItemKey key = AEItemKey.of(TRACER);
        long network = 0, containers = 0, interfaces = 0;
        StringBuilder per = new StringBuilder();
        for (var e : grids(s).entrySet()) {
            long n = e.getKey().getStorageService().getInventory().getAvailableStacks().get(key);
            network += n;
            per.append(" grid[").append(e.getValue()).append("]=").append(n);
        }
        for (Box bx : boxes(s)) {
            ServerLevel l = s.getLevel(bx.dim);
            if (l == null) continue;
            for (BlockPos p : BlockPos.betweenClosed(bx.a, bx.b)) {
                BlockEntity e = l.getBlockEntity(p);
                if (e == null) continue;
                if (e instanceof InterfaceLogicHost ih) {
                    for (int i = 0; i < ih.getInterfaceLogic().getStorage().size(); i++) {
                        GenericStack g = ih.getInterfaceLogic().getStorage().getStack(i);
                        if (g != null && key.equals(g.what())) interfaces += g.amount();
                    }
                    continue;
                }
                var host = e instanceof appeng.api.parts.IPartHost ph ? ph : null;
                if (host != null) {
                    for (Direction d : Direction.values()) {
                        if (host.getPart(d) instanceof InterfaceLogicHost ih) {
                            for (int i = 0; i < ih.getInterfaceLogic().getStorage().size(); i++) {
                                GenericStack g = ih.getInterfaceLogic().getStorage().getStack(i);
                                if (g != null && key.equals(g.what())) interfaces += g.amount();
                            }
                        }
                    }
                    continue;
                }
                if (e instanceof IInWorldGridNodeHost) continue;
                var h = e.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null);
                if (h == null) continue;
                for (int i = 0; i < h.getSlots(); i++) {
                    ItemStack st = h.getStackInSlot(i);
                    if (st.getItem() == TRACER) containers += st.getCount();
                }
            }
        }
        long total = network + containers + interfaces;
        return "rigbase count " + ForgeRegistries.ITEMS.getKey(TRACER) + ": total=" + total + " (stock " + TRACER_STOCK
                + ", delta=" + (total - TRACER_STOCK) + ") network=" + network + " containers=" + containers + " interfaces=" + interfaces
                + " | transit " + ("heldNow(all items)=" + BusTransit.heldNow()) + " |" + per;
    }
}
