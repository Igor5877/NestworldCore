package net.nestworld.compat.dimpockets;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * DIMPOCKETS-ROOMS-DIM-001. Dimensional Pockets II keeps pocket rooms loaded by calling, every level tick,
 * {@code level.getChunk(x, z)} + {@code level.tickChunk(...)} for every registered room. Rooms exist only in
 * {@code dimensionalpocketsii:pocket}, but {@code ChunkLoadingManager.tickLoadedRooms} runs for EVERY ticking level
 * (its sibling {@code tickLoadedBlocks} does compare the dimension). In all other dimensions this force-loads and
 * random-ticks an unrelated chunk at the room coordinates each tick: live 2026-11-27..30 — hundreds of MAIN stalls of
 * 1–12 s per day ("getChunk([0, 0], minecraft:biomes) waited N ms") and the chunk churn behind the 2026-11-29 heap leak.
 * The addon restores the dimension check; behaviour inside the pocket dimension is untouched.
 */
@Mod(NestworldCompatDimPockets.MODID)
public final class NestworldCompatDimPockets {
    public static final String MODID = "nestworld_compat_dimpockets";
    public static final ResourceLocation POCKET_DIMENSION = new ResourceLocation("dimensionalpocketsii", "pocket");
    /** false = the mod's original behaviour (negative control). */
    public static final boolean ROOMS_ONLY_IN_POCKET_DIM =
            !"false".equals(System.getProperty("nestworld.compatDimPockets.roomsOnlyInPocketDim", "true"));

    public static final LongAdder pocketDimCalls = new LongAdder(), skippedCalls = new LongAdder();
    public static final Map<String, LongAdder> SKIPPED_BY_DIM = new ConcurrentHashMap<>();

    public NestworldCompatDimPockets() {
        MinecraftForge.EVENT_BUS.addListener(this::onCommands);
    }

    /** Called from the mixin: true = let the mod tick its rooms in this level. */
    public static boolean allow(ResourceLocation dimension) {
        if (!ROOMS_ONLY_IN_POCKET_DIM || POCKET_DIMENSION.equals(dimension)) {
            pocketDimCalls.increment();
            return true;
        }
        skippedCalls.increment();
        SKIPPED_BY_DIM.computeIfAbsent(dimension.toString(), k -> new LongAdder()).increment();
        return false;
    }

    private void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("nwcompatdp").requires(s -> s.hasPermission(2))
                .then(Commands.literal("status").executes(c -> {
                    c.getSource().sendSuccess(() -> Component.literal(status()), false);
                    return 1;
                })));
    }

    static String status() {
        StringBuilder sb = new StringBuilder("nestworld-compat-dimpockets 0.1.0 | gate: " + GateState.gate + " | roomsOnlyInPocketDim="
                + ROOMS_ONLY_IN_POCKET_DIM + " allowedCalls=" + pocketDimCalls.sum() + " skippedCalls=" + skippedCalls.sum());
        SKIPPED_BY_DIM.forEach((k, v) -> sb.append("\n  skipped ").append(k).append(" = ").append(v.sum()));
        return sb.toString();
    }
}
