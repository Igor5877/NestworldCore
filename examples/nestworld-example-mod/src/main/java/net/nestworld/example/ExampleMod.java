package net.nestworld.example;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import net.nestworld.example.antipattern.AntiBinBlockEntity;
import net.nestworld.example.antipattern.StaticNetworkRegistry;
import net.nestworld.modapi.NestWorldApiVersion;
import net.nestworld.modapi.diagnostics.NestWorldReports;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * NestWorld example mod (docs/MOD_AUTHOR_GUIDE.md). Blocks: {@code nwexample:bin} (right way), {@code nwexample:anti_bin}
 * (antipattern), {@code nwexample:cable}. Test commands (op 2): {@code /nwexample setup <right|anti> <pos> <count>} builds
 * bin–3 cables–bin along +X at pos, both bins pushing (items go back and forth), the first seeded with {@code count} cobblestone;
 * {@code /nwexample ledger} prints item totals per setup (must equal the seed) and the write-race detector.
 */
@Mod(ExampleMod.MODID)
public class ExampleMod {
    public static final String MODID = "nwexample";
    static final Logger LOG = LoggerFactory.getLogger("nwexample");

    static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, MODID);
    static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MODID);
    static final DeferredRegister<BlockEntityType<?>> BES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MODID);

    public static final RegistryObject<Block> BIN = BLOCKS.register("bin", () -> new BinBlock(BlockBehaviour.Properties.of().strength(1.5f), false));
    public static final RegistryObject<Block> ANTI_BIN = BLOCKS.register("anti_bin", () -> new BinBlock(BlockBehaviour.Properties.of().strength(1.5f), true));
    public static final RegistryObject<Block> CABLE = BLOCKS.register("cable", () -> new Block(BlockBehaviour.Properties.of().strength(0.5f)));
    public static final RegistryObject<BlockEntityType<BinBlockEntity>> BIN_BE = BES.register("bin",
            () -> BlockEntityType.Builder.of(BinBlockEntity::new, BIN.get()).build(null));
    public static final RegistryObject<BlockEntityType<AntiBinBlockEntity>> ANTI_BIN_BE = BES.register("anti_bin",
            () -> BlockEntityType.Builder.of(AntiBinBlockEntity::new, ANTI_BIN.get()).build(null));

    static {
        ITEMS.register("bin", () -> new BlockItem(BIN.get(), new Item.Properties()));
        ITEMS.register("anti_bin", () -> new BlockItem(ANTI_BIN.get(), new Item.Properties()));
        ITEMS.register("cable", () -> new BlockItem(CABLE.get(), new Item.Properties()));
    }

    /** Test harness bookkeeping only (positions created by /nwexample setup; MAIN thread only). */
    private static final List<Object[]> SETUPS = new ArrayList<>();

    public ExampleMod() {
        var bus = FMLJavaModLoadingContext.get().getModEventBus();
        BLOCKS.register(bus);
        ITEMS.register(bus);
        BES.register(bus);
        bus.addListener(this::commonSetup);
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.register(StaticNetworkRegistry.class);          // the antipattern's global tick
    }

    private void commonSetup(FMLCommonSetupEvent e) {
        LOG.info("[nwexample] Mod API {} on {} (core '{}'); report section {}", NestWorldApiVersion.API_VERSION,
                NestWorldApiVersion.platform(), NestWorldApiVersion.coreVersion(),
                NestWorldReports.registerSection(MODID, "bins", (server, args) -> {
                    CompoundTag t = new CompoundTag();
                    t.putLong("moved", BinBlockEntity.MOVED.sum());
                    t.putLong("writes", WriteDetector.WRITES.sum());
                    t.putLong("concurrentWritesRight", WriteDetector.CONCURRENT_RIGHT.sum());
                    t.putLong("concurrentWritesAnti", WriteDetector.CONCURRENT_ANTI.sum());
                    return t;
                }));
    }

    private void commands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal(MODID).requires(s -> s.hasPermission(2))
                .then(Commands.literal("setup")
                        .then(Commands.argument("variant", StringArgumentType.word())
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 576))
                                                .executes(c -> setup(c.getSource().getLevel(), StringArgumentType.getString(c, "variant"),
                                                        BlockPosArgument.getLoadedBlockPos(c, "pos"), IntegerArgumentType.getInteger(c, "count"),
                                                        c.getSource()))))))
                .then(Commands.literal("ledger").executes(c -> ledger(c.getSource()))));
    }

    private static int setup(ServerLevel level, String variant, BlockPos at, int count, net.minecraft.commands.CommandSourceStack src) {
        boolean anti = variant.equals("anti");
        Block bin = anti ? ANTI_BIN.get() : BIN.get();
        BlockPos a = at, b = at.east(4);
        level.setBlock(a, bin.defaultBlockState(), 3);
        for (int i = 1; i <= 3; i++) level.setBlock(at.east(i), CABLE.get().defaultBlockState(), 3);
        level.setBlock(b, bin.defaultBlockState(), 3);
        int left = count;
        var be = level.getBlockEntity(a);
        net.minecraftforge.items.ItemStackHandler inv = be instanceof BinBlockEntity r ? r.inventory()
                : ((AntiBinBlockEntity) be).inventory();
        for (int slot = 0; slot < inv.getSlots() && left > 0; slot++) {
            int n = Math.min(64, left);
            inv.setStackInSlot(slot, new ItemStack(Items.COBBLESTONE, n));
            left -= n;
        }
        // both ends push: items move back and forth for as long as the test runs
        for (BlockPos p : new BlockPos[] {a, b}) {
            var e = level.getBlockEntity(p);
            if (e instanceof BinBlockEntity r) r.setPush(true); else if (e instanceof AntiBinBlockEntity r) r.setPush(true);
        }
        SETUPS.add(new Object[] {level, a, b, count - left, variant});
        int seeded = count - left;
        src.sendSuccess(() -> Component.literal("nwexample setup " + variant + " at " + a.toShortString() + " seeded " + seeded), true);
        return 1;
    }

    private static int ledger(net.minecraft.commands.CommandSourceStack src) {
        long rightExpected = 0, rightNow = 0, antiExpected = 0, antiNow = 0;
        StringBuilder sb = new StringBuilder();
        for (Object[] s : SETUPS) {
            ServerLevel level = (ServerLevel) s[0];
            int now = 0;
            long moved = 0;
            for (BlockPos p : new BlockPos[] {(BlockPos) s[1], (BlockPos) s[2]}) {
                var be = level.getBlockEntity(p);
                if (be instanceof BinBlockEntity r) { now += r.count(); moved += r.moved(); }
                else if (be instanceof AntiBinBlockEntity r) { now += r.count(); moved += r.moved(); }
            }
            int expected = (int) s[3];
            if (s[4].equals("anti")) { antiExpected += expected; antiNow += now; } else { rightExpected += expected; rightNow += now; }
            sb.append(String.format("%n  %s %s: items=%d expected=%d moved=%d %s", s[4], ((BlockPos) s[1]).toShortString(), now, expected, moved,
                    now == expected ? "OK" : "MISMATCH"));
        }
        String line = String.format("nwexample ledger: right items=%d/%d anti items=%d/%d writes=%d concurrentWritesRight=%d concurrentWritesAnti=%d platform=%s%s",
                rightNow, rightExpected, antiNow, antiExpected, WriteDetector.WRITES.sum(), WriteDetector.CONCURRENT_RIGHT.sum(),
                WriteDetector.CONCURRENT_ANTI.sum(),
                NestWorldApiVersion.platform(), sb);
        LOG.info(line);
        src.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }
}
