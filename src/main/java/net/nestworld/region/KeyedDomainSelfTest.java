package net.nestworld.region;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.nestworld.modapi.domain.DomainKey;
import net.nestworld.modapi.domain.KeyedDomainHandle;
import net.nestworld.modapi.domain.NestWorldDomains;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * CORE-KEYED-DOMAINS-001 K1 server self-test, {@code -Dnestworld.keyedDomainTest=true} (TEST ONLY — it places two
 * furnaces near the overworld spawn and removes them again). Runs on MAIN after start:
 * <ol>
 *   <li>the engine suite {@link KeyedDomainTests} incl. its negative controls;</li>
 *   <li>two keys of one level on the real backend: claims at the barrier, two jobs concurrently (pool ≥ 2), identity
 *       ({@code currentKey}/{@code isDomainThread}), I3: a job reading the other key's block entity gets null and
 *       {@code keyedForeignBeAccess} grows by exactly 1 (negative test), its own block entity is visible;</li>
 *   <li>40 ticks later: both furnaces were ticked by their keys (diverted ticks), BE conservation holds; claims are
 *       released and the blocks removed.</li>
 * </ol>
 * Log lines: {@code [KEYED-DOMAIN SELF-TEST] ... PASS|FAIL}.
 */
public final class KeyedDomainSelfTest {
    private static final Logger LOGGER = LogManager.getLogger("NestWorld/KeyedDomainTest");
    public static final boolean ENABLED = Boolean.getBoolean("nestworld.keyedDomainTest");

    private KeyedDomainSelfTest() {}

    public static void run(MinecraftServer server) {
        try {
            boolean ok = true;
            for (KeyedDomainTests.Result r : KeyedDomainTests.runNegativeControls()) {
                LOGGER.info("[KEYED-DOMAIN SELF-TEST] engine {}", r);
                ok &= r.pass();
            }
            for (KeyedDomainTests.Result r : KeyedDomainTests.runAll()) {
                LOGGER.info("[KEYED-DOMAIN SELF-TEST] engine {}", r);
                ok &= r.pass();
            }
            LOGGER.info("[KEYED-DOMAIN SELF-TEST] engine suite {}", ok ? "PASS" : "FAIL");
            serverPart(server);
        } catch (Throwable t) {
            LOGGER.error("[KEYED-DOMAIN SELF-TEST] FAIL (exception)", t);
        }
    }

    private static void serverPart(MinecraftServer server) throws Exception {
        if (ExecutionDomains.keyedEngine() == null) {
            LOGGER.info("[KEYED-DOMAIN SELF-TEST] server part SKIPPED (keyed domains disabled)");
            return;
        }
        ServerLevel ow = server.overworld();
        ResourceKey<Level> dim = ow.dimension();
        BlockPos spawn = ow.getSharedSpawnPos();
        int y = ow.getMaxBuildHeight() - 3;
        BlockPos a = new BlockPos(spawn.getX(), y, spawn.getZ()), b = a.east(3);
        ow.setBlock(a, Blocks.FURNACE.defaultBlockState(), 3);
        ow.setBlock(b, Blocks.FURNACE.defaultBlockState(), 3);
        String type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(BlockEntityType.FURNACE).toString();
        KeyedDomainHandle h = NestWorldDomains.openKeyed("nw-selftest");
        DomainKey ka = h.key(new Object[] {"A"}), kb = h.key(new Object[] {"B"});
        Object idA = ka.identity(), idB = kb.identity();
        h.claim(ka, dim, new long[] {a.asLong()}, new String[] {type});
        h.claim(kb, dim, new long[] {b.asLong()}, new String[] {type});
        h.awaitAll();                                                     // barrier
        StringBuilder fail = new StringBuilder();
        if (!h.owns(ka, dim, a.asLong()) || !h.owns(kb, dim, b.asLong()) || h.owns(ka, dim, b.asLong())) fail.append(" claims");

        int pool = ExecutionDomains.keyedEngine().poolSize();
        long foreign0 = ExecutionDomains.keyedForeignBeAccess.sum();
        CountDownLatch both = new CountDownLatch(2);
        AtomicBoolean overlap = new AtomicBoolean(), identity = new AtomicBoolean(true), ownVisible = new AtomicBoolean(),
                foreignRefused = new AtomicBoolean();
        AtomicReference<String> threads = new AtomicReference<>("");
        h.submit(ka, Set.of(dim), () -> {
            both.countDown();
            threads.updateAndGet(s -> s + Thread.currentThread().getName() + " ");
            if (h.currentKey() != ka || !h.isDomainThread()) identity.set(false);
            ownVisible.set(ow.getBlockEntity(a) != null);
            foreignRefused.set(ow.getBlockEntity(b) == null);             // negative test: kb's block entity
            try { overlap.compareAndSet(false, both.await(2, TimeUnit.SECONDS)); } catch (InterruptedException ignored) { }
        });
        h.submit(kb, Set.of(dim), () -> {
            both.countDown();
            threads.updateAndGet(s -> s + Thread.currentThread().getName() + " ");
            if (h.currentKey() != kb) identity.set(false);
            try { both.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        });
        h.awaitAll();
        long foreign = ExecutionDomains.keyedForeignBeAccess.sum() - foreign0;
        if (!identity.get()) fail.append(" identity");
        if (!ownVisible.get()) fail.append(" ownBeNotVisible");
        if (!foreignRefused.get() || foreign != 1) fail.append(" I3(foreignRefused=").append(foreignRefused.get()).append(" counted=").append(foreign).append(")");
        String concurrency = pool >= 2 ? (overlap.get() ? "concurrent" : "NOT concurrent") : "SKIPPED(pool=1)";
        if (pool >= 2 && !overlap.get()) fail.append(" concurrency");
        LOGGER.info("[KEYED-DOMAIN SELF-TEST] two keys one level: pool={} threads=[{}] {} I3 keyedForeignBeAccess+{} ownBe={} -> {}",
                pool, threads.get().trim(), concurrency, foreign, ownVisible.get(), fail.length() == 0 ? "PASS" : "FAIL" + fail);

        long diverted0 = ExecutionDomains.keyedDiverted.sum(), ticked0 = ExecutionDomains.keyedTicked.sum();
        int due = server.getTickCount() + 40;
        Object[] keep = {idA, idB};                                       // identities stay strongly reachable
        @SuppressWarnings("unchecked")
        java.util.function.Consumer<TickEvent.ServerTickEvent>[] self = new java.util.function.Consumer[1];
        self[0] = ev -> {
            if (ev.phase != TickEvent.Phase.END || server.getTickCount() < due) return;
            MinecraftForge.EVENT_BUS.unregister(self[0]);
            try {
                h.awaitAll();
                long d = ExecutionDomains.keyedDiverted.sum() - diverted0, t = ExecutionDomains.keyedTicked.sum() - ticked0;
                long conservation = ExecutionDomains.keyedDiverted.sum() - ExecutionDomains.keyedTicked.sum()
                        - ExecutionDomains.keyedRemovedSkipped.sum() - ExecutionDomains.keyedTickFailures.sum()
                        - ExecutionDomains.keyedInFlight.sum();
                boolean pass = d > 0 && t > 0 && conservation == 0 && keep.length == 2;
                h.release(ka, dim, new long[] {a.asLong()});
                h.release(kb, dim, new long[] {b.asLong()});
                h.awaitAll();
                boolean released = !h.owns(ka, dim, a.asLong()) && !h.owns(kb, dim, b.asLong());
                ow.setBlock(a, Blocks.AIR.defaultBlockState(), 3);
                ow.setBlock(b, Blocks.AIR.defaultBlockState(), 3);
                LOGGER.info("[KEYED-DOMAIN SELF-TEST] diverted ticks over 40 ticks: diverted={} tickedByKeys={} conservation={} released={} -> {}",
                        d, t, conservation, released, pass && released ? "PASS" : "FAIL");
                LOGGER.info("[KEYED-DOMAIN SELF-TEST] stats: {}", h.stats());
            } catch (Throwable x) {
                LOGGER.error("[KEYED-DOMAIN SELF-TEST] FAIL (exception in tick phase)", x);
            }
        };
        MinecraftForge.EVENT_BUS.addListener(net.minecraftforge.eventbus.api.EventPriority.NORMAL, false,
                TickEvent.ServerTickEvent.class, self[0]);
    }
}
