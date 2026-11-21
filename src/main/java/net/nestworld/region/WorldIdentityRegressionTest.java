package net.nestworld.region;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/** Explicit test-copy fixture. No mod dependencies: discovers a private simulation collector by its API. */
public final class WorldIdentityRegressionTest {
    private static final boolean ENABLED = Boolean.getBoolean("nestworld.worldIdentityFixtures");
    private static boolean installed;
    private static Run running;
    private static final AtomicInteger checks = new AtomicInteger();
    private static volatile String last = "WORLDIDENTITY not run";
    private static final class Run {
        ServerLevel level; ItemEntity real; boolean forced; int started, completed = -1;
        boolean regionThread; final AtomicInteger joins = new AtomicInteger();
        final CompletableFuture<Void> dispatched = new CompletableFuture<>();
    }
    static LiteralArgumentBuilder<CommandSourceStack> buildNode() {
        return Commands.literal("worldidentity").requires(s -> ENABLED && s.hasPermission(4))
                .executes(c -> start(c.getSource(), false))
                .then(Commands.literal("legacy").executes(c -> start(c.getSource(), true)))
                .then(Commands.literal("status").executes(c -> reply(c.getSource(), last)));
    }
    private static int reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false); return 1;
    }
    private static void check(boolean value, String message) {
        checks.incrementAndGet();
        if (!value) throw new IllegalStateException(message);
    }
    @SuppressWarnings("unchecked")
    private static Collection<Entity> collector(ServerLevel level) throws Exception {
        for (Field field : ServerLevel.class.getDeclaredFields()) {
            if (!PersistentEntitySectionManager.class.isAssignableFrom(field.getType())) continue;
            field.setAccessible(true); Object manager = field.get(level);
            try {
                Object result = manager.getClass().getMethod("getEntityList").invoke(manager);
                if (result instanceof Collection<?>) return (Collection<Entity>) result;
            } catch (NoSuchMethodException unsupported) { return null; }
        }
        return null;
    }
    private static int start(CommandSourceStack source, boolean legacy) {
        if (running != null) return reply(source, "WORLDIDENTITY already running");
        checks.set(0);
        var server = source.getServer(); var sys = NestworldRegionSystem.get();
        ServerLevel canonical = server.overworld(), simulation = null;
        Field keyField = null; ResourceKey<Level> originalKey = null;
        Collection<Entity> captured = null; ItemEntity simulated = null;
        try {
            check(server.isSameThread(), "fixture must start on MAIN");
            check(sys.isManagedLevel(canonical), "canonical world must be managed");
            for (ServerLevel candidate : server.getAllLevels()) {
                if (candidate != canonical && !sys.isManagedLevel(candidate) && collector(candidate) != null) {
                    simulation = candidate; break;
                }
            }
            check(simulation != null, "no private simulation collector installed");
            captured = collector(simulation); originalKey = simulation.dimension();
            for (Field field : Level.class.getDeclaredFields()) {
                if (field.getType() != ResourceKey.class || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                if (field.get(simulation) == originalKey) {
                    check(keyField == null, "ambiguous dimension field"); keyField = field;
                }
            }
            check(keyField != null, "dimension field missing");
            keyField.set(simulation, canonical.dimension());
            check(simulation.dimension() == canonical.dimension(), "alias was not installed");
            boolean managed = legacy ? sys.getDimensionRegionByKey(simulation.dimension()) != null : sys.isManagedLevel(simulation);
            check(!managed, "simulation alias admitted as canonical (legacy bug)");
            check(sys.getDimensionRegion(simulation) == null, "alias resolved to canonical region");
            simulated = new ItemEntity(simulation, .5, 200, .5, new ItemStack(Items.CHICKEN, 3));
            check(!sys.queueEntitySpawn(simulated), "public queue accepted simulation alias");
            check(!sys.getDimensionRegion(canonical).queueEntitySpawn(simulated), "destination queue accepted foreign world");
            int before = captured.size(); simulation.addFreshEntity(simulated);
            ItemEntity target = simulated;
            check(captured.size() == before + 1 && captured.stream().filter(e -> e == target).count() == 1,
                    "native private collector did not capture exactly once");
            check(simulated.getItem().getCount() == 3, "simulated payload changed");
            check(canonical.getEntity(simulated.getUUID()) == null, "simulated item leaked into canonical world");
        } catch (Throwable failure) {
            last = "WORLDIDENTITY FAIL legacy=" + legacy + " " + failure; return reply(source, last);
        } finally {
            if (captured != null && simulated != null) { ItemEntity target = simulated; captured.removeIf(e -> e == target); }
            if (keyField != null && originalKey != null && simulation != null) {
                try { keyField.set(simulation, originalKey); }
                catch (Exception failure) { throw new IllegalStateException("Cannot restore simulation dimension", failure); }
            }
        }
        try {
            check(!sys.isManagedLevel(simulation), "simulation still managed after restoration");
            if (!installed) {
                MinecraftForge.EVENT_BUS.addListener(WorldIdentityRegressionTest::tick);
                MinecraftForge.EVENT_BUS.addListener(WorldIdentityRegressionTest::joined); installed = true;
            }
            Run run = new Run(); run.level = canonical; run.started = server.getTickCount(); 
            run.forced = canonical.getForcedChunks().contains(ChunkPos.asLong(0, 0));
            if (!run.forced) canonical.setChunkForced(0, 0, true);
            canonical.getChunk(0, 0);
            run.real = new ItemEntity(canonical, 8.5, 200, 8.5, new ItemStack(Items.DIAMOND, 7));
            run.real.getItem().getOrCreateTag().putString("world_identity_fixture", run.real.getUUID().toString());
            running = run;
            var region = sys.getDimensionRegion(canonical).getGrid().getAllRegions().iterator().next();
            sys.getDimensionRegion(canonical).getPool().runWorkRound(Map.of(region, List.of(() -> {
                try {
                    run.regionThread = Thread.currentThread() instanceof RegionThread;
                    check(run.regionThread, "ordinary spawn not executed on region worker");
                    check(canonical.addFreshEntity(run.real), "canonical regional spawn refused");
                    run.dispatched.complete(null);
                } catch (Throwable failure) { run.dispatched.completeExceptionally(failure); }
            })), RegionPhase.SCHEDULED_TICK);
            last = "WORLDIDENTITY RUNNING privateCapture=3 aliasRejected=true";
        } catch (Throwable failure) { last = "WORLDIDENTITY FAIL " + failure; cleanup(); }
        return reply(source, last);
    }
    private static void joined(EntityJoinLevelEvent event) {
        Run run = running;
        if (run != null && event.getEntity() == run.real && event.getLevel() == run.level) run.joins.incrementAndGet();
    }
    private static void tick(TickEvent.ServerTickEvent event) {
        Run run = running;
        if (run == null || event.phase != TickEvent.Phase.END) return;
        try {
            if (event.getServer().getTickCount() - run.started > 600) throw new IllegalStateException("regional spawn timed out");
            if (!run.dispatched.isDone()) return;
            run.dispatched.join(); // completed future only; never waits on MAIN
            if (run.completed < 0) { run.completed = event.getServer().getTickCount(); return; }
            if (event.getServer().getTickCount() - run.completed < 10) return;
            check(run.level.getEntity(run.real.getUUID()) == run.real, "canonical entity missing after queue drain");
            check(run.real.level() == run.level, "ordinary spawn changed world");
            check(run.real.getItem().getCount() == 7, "ordinary spawn lost payload");
            check(run.joins.get() == 1, "ordinary spawn registered more than once");
            last = "WORLDIDENTITY PASS checks=" + checks.get() + " privateCapture=3 realRegistered=7 regionThread=true spawnEvents=1";
            org.apache.logging.log4j.LogManager.getLogger("NestWorld/DIAG").info(last); cleanup();
        } catch (Throwable failure) {
            last = "WORLDIDENTITY FAIL " + failure;
            org.apache.logging.log4j.LogManager.getLogger("NestWorld/DIAG").error(last); cleanup();
        }
    }
    private static void cleanup() {
        Run run = running; running = null;
        if (run != null) {
            if (run.real != null) run.real.discard();
            if (!run.forced) run.level.setChunkForced(0, 0, false);
        }
    }
    private WorldIdentityRegressionTest() {}
}
