package net.nestworld.compat.ae2.glue;

import appeng.api.config.Actionable;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.security.IActionSource;
import appeng.api.parts.PartHelper;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.util.AEColor;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.blockentity.storage.DriveBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
import appeng.core.definitions.AEParts;
import appeng.parts.automation.IOBusPart;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.items.IItemHandler;

/**
 * AE2 runtime e2e STOCK BASELINE (owner TZ 11-15: crusher R1 → ME cell → furnace MAIN; continuous import, background coal
 * export, one smelt order). Fixtures flag only (-Dnestworld.compatAe2.fixtures=true), test copies only.
 * Per lane: Mekanism crusher (REGION; fed stone + energy by the fixture in its own domain) ← real AE2 import bus;
 * vanilla furnace (position-pinned → MAIN) ← real AE2 export bus (coal) + real pattern provider (processing pattern
 * cobblestone → stone) on top + real import bus below (smelted stone back). Network: creative energy cell, drive with
 * one 256k item cell, 1k crafting storage CPU. Everything else is stock AE2.
 */
public final class E2eFixture {
    static final AEItemKey STONE = AEItemKey.of(Items.STONE), COBBLE = AEItemKey.of(Items.COBBLESTONE), COAL = AEItemKey.of(Items.COAL);

    static final class Lane {
        BlockPos crusher, crusherHost, furnace, furnaceHost, provider, providerHost, outHost, outLink;
        volatile String crusherSide = "unprobed";
    }

    static ServerLevel level;
    static BlockPos base;
    static final List<Lane> LANES = new ArrayList<>();
    static volatile boolean gen;
    static final AtomicLong fedStone = new AtomicLong(), fedEnergy = new AtomicLong(), feedTicks = new AtomicLong(), feedErrors = new AtomicLong();
    static Future<ICraftingPlan> pending;
    static long pendingAmount;
    static String orderState = "none";
    static volatile String lastError = "";

    private E2eFixture() { }

    static Lane lane(BlockPos b, int i) {
        Lane l = new Lane();
        int dx = 2 + 6 * i;
        l.crusherHost = b.east(dx);
        l.crusher = l.crusherHost.south();
        l.furnaceHost = b.east(dx + 4);
        l.furnace = l.furnaceHost.south();
        l.providerHost = l.furnaceHost.above();
        l.provider = l.furnace.above();
        l.outLink = l.furnaceHost.below();
        l.outHost = l.furnace.below();
        return l;
    }

    public static String build(ServerLevel lv, BlockPos b, int lanes) {
        if (!BusTransitFixtures.ENABLED) return "e2e requires -Dnestworld.compatAe2.fixtures=true";
        if (lv.getServer().getPlayerCount() != 0) return "e2e build refuses with players online";
        Block crusherBlock = BuiltInRegistries.BLOCK.get(new ResourceLocation("mekanism", "crusher"));
        if (crusherBlock == Blocks.AIR) return "e2e requires mekanism:crusher";
        level = lv; base = b; LANES.clear();
        lv.setBlockAndUpdate(b, AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        lv.setBlockAndUpdate(b.west(), AEBlocks.CRAFTING_STORAGE_1K.block().defaultBlockState());
        lv.setBlockAndUpdate(b.east(), AEBlocks.DRIVE.block().defaultBlockState());
        if (lv.getBlockEntity(b.east()) instanceof DriveBlockEntity d) d.getInternalInventory().setItemDirect(0, AEItems.ITEM_CELL_256K.stack());
        else return "drive not placed";
        int end = 2 + 6 * lanes - 2;
        for (int x = 2; x <= end; x++) PartHelper.setPart(lv, b.east(x), null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
        ItemStack pattern = PatternDetailsHelper.encodeProcessingPattern(new GenericStack[]{new GenericStack(COBBLE, 1)},
                new GenericStack[]{new GenericStack(STONE, 1)});
        StringBuilder r = new StringBuilder("e2e built base=" + b.toShortString() + " lanes=" + lanes);
        for (int i = 0; i < lanes; i++) {
            Lane l = lane(b, i);
            // crusher (REGION) + import bus
            lv.setBlockAndUpdate(l.crusher, crusherBlock.defaultBlockState());
            IOBusPart in = PartHelper.setPart(lv, l.crusherHost, Direction.SOUTH, null, AEParts.IMPORT_BUS.asItem());
            if (in == null) return "crusher import bus not placed";
            // furnace (MAIN by position pin) + export bus (coal, side face = fuel slot)
            if (!NeighborAffinity.pinRaw(lv, new long[]{l.furnace.asLong()})) return "furnace pin failed";
            lv.setBlockAndUpdate(l.furnace, Blocks.FURNACE.defaultBlockState());
            IOBusPart ex = PartHelper.setPart(lv, l.furnaceHost, Direction.SOUTH, null, AEParts.EXPORT_BUS.asItem());
            if (ex == null) return "coal export bus not placed";
            ex.getConfig().setStack(0, new GenericStack(COAL, 1));
            // pattern provider above the furnace (pushes into its UP face = input slot), linked by a cable
            PartHelper.setPart(lv, l.providerHost, null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
            lv.setBlockAndUpdate(l.provider, AEBlocks.PATTERN_PROVIDER.block().defaultBlockState());
            if (lv.getBlockEntity(l.provider) instanceof PatternProviderBlockEntity pp) {
                pp.getLogic().getPatternInv().addItems(pattern.copy());
                pp.getLogic().updatePatterns();
            } else return "pattern provider not placed";
            // import bus below the furnace (DOWN face = output slot)
            PartHelper.setPart(lv, l.outLink, null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
            PartHelper.setPart(lv, l.outHost, null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
            IOBusPart out = PartHelper.setPart(lv, l.outHost, Direction.UP, null, AEParts.IMPORT_BUS.asItem());
            if (out == null) return "furnace import bus not placed";
            LANES.add(l);
            r.append(" | lane").append(i).append(" crusher=").append(l.crusher.toShortString()).append(':')
                    .append(BeDomainReady.domainName(lv, l.crusher, "mekanism:crusher"))
                    .append(" furnace=").append(l.furnace.toShortString()).append(':')
                    .append(BeDomainReady.domainName(lv, l.furnace, "minecraft:furnace"))
                    .append(" bus=").append(BeDomainReady.domainName(lv, l.crusherHost, "ae2:cable_bus"));
            probe(l);
        }
        return r.toString();
    }

    /** Re-register after a restart (blocks exist; pins are persisted by Core). */
    public static String attach(ServerLevel lv, BlockPos b, int lanes) {
        if (!BusTransitFixtures.ENABLED) return "e2e requires -Dnestworld.compatAe2.fixtures=true";
        level = lv; base = b; LANES.clear();
        for (int i = 0; i < lanes; i++) {
            Lane l = lane(b, i); l.crusherSide = "attached"; LANES.add(l);
            if (!"MAIN".equals(BeDomainReady.domainName(lv, l.furnace, "minecraft:furnace"))) NeighborAffinity.pinRaw(lv, new long[]{l.furnace.asLong()});
        }
        return "e2e attached base=" + b.toShortString() + " lanes=" + lanes + " furnace0=" + BeDomainReady.domainName(lv, LANES.get(0).furnace, "minecraft:furnace")
                + " crusher0=" + BeDomainReady.domainName(lv, LANES.get(0).crusher, "mekanism:crusher");
    }

    /** In the crusher's domain: choose the facing whose NORTH face (towards the bus) exposes only a non-insertable slot. */
    static void probe(Lane l) {
        run(l.crusher, () -> {
            BlockState s0 = level.getBlockState(l.crusher);
            DirectionProperty facing = null;
            for (Property<?> p : s0.getProperties()) if (p instanceof DirectionProperty dp && p.getName().equals("facing")) facing = dp;
            if (facing == null) { l.crusherSide = "no facing property"; return; }
            for (Direction f : Direction.Plane.HORIZONTAL) {
                if (!facing.getPossibleValues().contains(f)) continue;
                level.setBlock(l.crusher, s0.setValue(facing, f), 3);
                BlockEntity be = level.getBlockEntity(l.crusher);
                if (be == null) continue;
                IItemHandler h = be.getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.NORTH).orElse(null);
                if (h == null || h.getSlots() == 0) continue;
                boolean outputOnly = true;
                for (int i = 0; i < h.getSlots(); i++)
                    if (h.insertItem(i, new ItemStack(Items.STONE, 1), true).isEmpty()) outputOnly = false;
                if (outputOnly) { l.crusherSide = "facing=" + f + " northSlots=" + h.getSlots(); return; }
            }
            l.crusherSide = "NO facing with an output-only bus face";
        });
    }

    static void run(BlockPos pos, Runnable r) {
        try {
            if (BusTransit.domainIsMain(level, pos, "mekanism:crusher")) r.run();
            else BeDomainReady.enqueueTo(level, pos, "mekanism:crusher", r, k -> { });
        } catch (Throwable t) {
            feedErrors.incrementAndGet();
            lastError = t.toString();
        }
    }

    /** MAIN tick end: feed every crusher (in its own domain) with stone and energy; poll the order calculation. */
    public static void onServerTickEnd() {
        if (level == null) return;
        if (gen) for (Lane l : LANES) run(l.crusher, () -> feed(l));
        if (wantOrder > 0 && pending == null) startOrder();
        if (pending != null && pending.isDone()) {
            try {
                ICraftingPlan plan = pending.get();
                IGrid g = grid();
                var res = g.getCraftingService().submitJob(plan, null, null, true, IActionSource.empty());
                orderState = "submitted amount=" + pendingAmount + " missing=" + plan.missingItems().size() + " result=" + res.successful()
                        + (res.successful() ? "" : " error=" + res.errorCode()) + " at=" + level.getServer().getTickCount();
            } catch (Throwable t) {
                orderState = "order failed " + t;
            }
            pending = null;
        }
    }

    static void feed(Lane l) {
        BlockEntity be = level.getBlockEntity(l.crusher);
        if (be == null) return;
        feedTicks.incrementAndGet();
        IItemHandler h = be.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (h == null) for (Direction d : Direction.values()) if (d != Direction.NORTH && (h = be.getCapability(ForgeCapabilities.ITEM_HANDLER, d).orElse(null)) != null) break;
        if (h != null) for (int i = 0; i < h.getSlots(); i++) {
            ItemStack rem = h.insertItem(i, new ItemStack(Items.STONE, 64), true);
            if (rem.getCount() < 64) {
                ItemStack left = h.insertItem(i, new ItemStack(Items.STONE, 64 - rem.getCount()), false);
                fedStone.addAndGet(64 - rem.getCount() - left.getCount());
                break;
            }
        }
        IEnergyStorage e = be.getCapability(ForgeCapabilities.ENERGY, null).orElse(null);
        if (e == null) for (Direction d : Direction.values()) if ((e = be.getCapability(ForgeCapabilities.ENERGY, d).orElse(null)) != null) break;
        if (e != null) fedEnergy.addAndGet(e.receiveEnergy(Integer.MAX_VALUE, false));
    }

    static IGrid grid() {
        if (!(level.getBlockEntity(base.east()) instanceof DriveBlockEntity d) || d.getMainNode().getGrid() == null)
            throw new IllegalStateException("no grid at drive");
        return d.getMainNode().getGrid();
    }

    public static String prefill(long coal) {
        if (!BusTransitFixtures.ENABLED || level == null) return "e2e unavailable";
        long done = grid().getStorageService().getInventory().insert(COAL, coal, Actionable.MODULATE, IActionSource.empty());
        return "e2e prefill coal=" + done;
    }

    public static String order(long amount) {
        if (!BusTransitFixtures.ENABLED || level == null) return "e2e unavailable";
        if (pending != null || wantOrder > 0) return "e2e order already requested";
        wantOrder = amount;
        orderState = "requested amount=" + amount + " (starts when the grid is up)";
        return "e2e order " + orderState;
    }

    static long wantOrder;

    static void startOrder() {
        IGrid g;
        try { g = grid(); } catch (IllegalStateException notYet) { return; }
        pending = g.getCraftingService().beginCraftingCalculation(level, () -> IActionSource.empty(), STONE, wantOrder,
                CalculationStrategy.REPORT_MISSING_ITEMS);
        pendingAmount = wantOrder;
        wantOrder = 0;
        orderState = "calculating amount=" + pendingAmount + " at=" + level.getServer().getTickCount();
    }

    public static String gen(boolean on) { if (!BusTransitFixtures.ENABLED) return "e2e unavailable"; gen = on; return "e2e gen=" + on; }

    /** MAIN read-only ledger (network = cached stock inventory). */
    public static String ledger() {
        if (level == null) return "e2e not built/attached";
        StringBuilder b = new StringBuilder("e2e ledger tick=" + level.getServer().getTickCount());
        try {
            IGrid g = grid();
            var inv = g.getStorageService().getCachedInventory();
            b.append(" net.cobble=").append(inv.get(COBBLE)).append(" net.stone=").append(inv.get(STONE)).append(" net.coal=").append(inv.get(COAL));
            b.append(" crafting=").append(g.getCraftingService().isRequestingAny()).append(" nodes=").append(g.size());
        } catch (Throwable t) {
            b.append(" grid=").append(t);
        }
        for (int i = 0; i < LANES.size(); i++) {
            Lane l = LANES.get(i);
            b.append(" | lane").append(i).append(' ').append(l.crusherSide);
            if (level.getBlockEntity(l.furnace) instanceof AbstractFurnaceBlockEntity f)
                b.append(" furnace[in=").append(f.getItem(0).getCount()).append(" fuel=").append(f.getItem(1).getCount())
                        .append(" out=").append(f.getItem(2).getCount()).append(']');
        }
        b.append(" fedStone=").append(fedStone.get()).append(" fedEnergy=").append(fedEnergy.get()).append(" feedTicks=").append(feedTicks.get())
                .append(" feedErrors=").append(feedErrors.get()).append(" gen=").append(gen).append(" order=").append(orderState);
        if (!lastError.isEmpty()) b.append(" lastError=").append(lastError);
        return b.toString();
    }
}
