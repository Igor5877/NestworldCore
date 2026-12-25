package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.world.*;
import org.junit.jupiter.api.Test;

class WorldMapTest {
    @Test
    void coordinatesUseFloorIncludingNegatives() {
        assertEquals(-1, MapCoordinates.blockToChunk(-1));
        assertEquals(-1, MapCoordinates.blockToChunk(-16));
        assertEquals(-2, MapCoordinates.blockToChunk(-17));
        assertEquals(0, MapCoordinates.blockToChunk(15));
        assertEquals(-1, MapCoordinates.chunkToCell(-1, 3));
        assertEquals(-1, MapCoordinates.chunkToCell(-8, 3));
        assertEquals(-2, MapCoordinates.chunkToCell(-9, 3));
        assertEquals(-16, MapCoordinates.chunkMinBlock(-1));
        assertEquals(-1, MapCoordinates.pixelToBlock(-0.5, 0, 1));
        // a point exactly on the chunk border belongs to the chunk on its positive side
        assertEquals(1, MapCoordinates.blockToChunk(16));
    }

    @Test
    void mapCellsOutlinesDeltasSplitAndHiddenTerrain() {
        DemoProvider p = new DemoProvider();
        Inspector in = Inspector.create(p, Runnable::run);
        p.controls().scenario(DemoScenario.REGION_OVERLOADED);
        MapQuery q = MapQuery.of("minecraft:overworld", -1024, -768, 1023, 255, 0, MapLayer.CPU_TIME);
        MapPage first = T.get(in.world().map(q)).value();
        assertFalse(first.complete(), "paged");
        assertNotNull(first.nextCursor());
        assertFalse(first.regions().isEmpty());
        MapCell hot = null;
        MapPage page = first;
        int cells = 0;
        while (true) {
            for (MapCell c : page.cells()) {
                cells++;
                if (c.cellX() == 42 && c.cellZ() == -2) hot = c;
                if (c.status() == MapCell.Status.NOT_LOADED) assertFalse(c.value().isKnown(), "not loaded = unknown, never 0");
            }
            if (page.nextCursor() == null) break;
            page = T.get(in.world().map(q.next(page))).value();
        }
        assertEquals(128 * 64, cells);
        assertNotNull(hot);
        assertTrue(hot.value().value() > 1, "hot spot");
        assertEquals(7, hot.regionId());
        // zoom: aggregates
        MapPage z3 = T.get(in.world().map(MapQuery.of("minecraft:overworld", -1024, -768, 1023, 255, 3, MapLayer.MACHINES))).value();
        assertEquals(16 * 8, z3.cells().size());
        // deltas + split invalidate outlines
        long rev = first.revision();
        p.controls().splitRegion(true);
        p.controls().advance(4000);
        MapPage delta = T.get(in.world().map(q.since(rev))).value();
        assertTrue(delta.delta());
        assertEquals(List.of(7), delta.removedRegions());
        assertTrue(delta.regions().stream().anyMatch(r -> r.regionId() == 16));
        // a player sees only own claims: the rest is HIDDEN, without values or objects
        p.controls().profile(Profile.PLAYER);
        MapPage pl = T.get(in.world().map(MapQuery.of("minecraft:overworld", -256, -400, 255, -200, 0, MapLayer.MACHINES))).value();
        assertTrue(pl.regions().isEmpty(), "no region infrastructure for players");
        for (MapCell c : pl.cells()) {
            if (c.status() == MapCell.Status.HIDDEN) {
                assertFalse(c.value().isKnown());
                assertEquals(-1, c.machines());
                assertTrue(c.objects().isEmpty());
            }
        }
        assertTrue(pl.cells().stream().anyMatch(c -> c.status() == MapCell.Status.LOADED), "own claim visible");
        // the network answers UNAVAILABLE (P1), never demo cells
        assertEquals(Availability.ERROR, T.get(in.world().map(new MapQuery("minecraft:overworld", 0, 0, 100000, 100000, 0, MapLayer.CPU_TIME, 10, -1, null, 10)))
                .availability(), "too large area refused instead of loading");
    }

    @Test
    void objectsMigrationParallelSleepQuarantineAndJumps() {
        DemoProvider p = new DemoProvider();
        Inspector in = Inspector.create(p, Runnable::run);
        WorldObject miner = T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, "minecraft:overworld@100,64,-330"), 16)).value();
        assertEquals(3, miner.migrations().size());
        assertNotEquals(miner.lastFinishedRun().executor().id(), miner.currentExecutor().id(), "current executor differs from the last finished run");
        assertEquals(2, miner.distribution().size());
        WorldObject net = T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.NETWORK, "net:ae2:alpha"), 10)).value();
        assertEquals("PARALLEL", net.mode());
        assertNull(net.currentExecutor(), "a parallel network is not pinned to one thread");
        assertEquals(3, net.distribution().size());
        assertTrue(net.truncated());
        assertEquals(10, net.blocks().size());
        WorldObject sleep = T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, "minecraft:overworld@110,64,-332"), 1)).value();
        assertEquals("SLEEP", sleep.state());
        assertNull(sleep.currentExecutor());
        WorldObject q = T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, "minecraft:overworld@-200,40,50"), 1)).value();
        assertEquals("QUARANTINE", q.state());
        // jump block → group → network → task manager
        List<WorldObject> at = T.get(in.world().objectsAt("minecraft:overworld", 301, 70, -100)).value();
        assertTrue(at.stream().anyMatch(o -> "group:12".equals(o.ref().id())));
        Page<TaskInfo> tasks = T.get(in.tasks().tasks(new TaskQuery(TaskQuery.View.NETWORKS, "alpha", TaskQuery.Sort.DURATION, PageRequest.first(50)))).value();
        assertTrue(tasks.total() >= 3);
        assertTrue(tasks.items().stream().allMatch(t -> t.owner().id().equals("net:ae2:alpha")));
        assertTrue(T.get(in.tasks().executors()).value().stream().anyMatch(e -> e.ref().id().equals("exec:region-8")));
        assertTrue(T.get(in.tasks().tasks(TaskQuery.all())).value().items().stream().noneMatch(TaskInfo::cancellable), "nothing cancellable in P0");
        // moderators/players: task manager is a separate admin right
        p.controls().profile(Profile.MODERATOR);
        assertEquals(Availability.DENIED, T.get(in.tasks().executors()).availability());
        p.controls().profile(Profile.PLAYER);
        assertEquals(Availability.ERROR, T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.NETWORK, "net:ae2:alpha"), 10)).availability());
        assertEquals("RUNNING", T.get(in.world().object(new WorldObjectRef(WorldObjectRef.Kind.MACHINE, "minecraft:overworld@100,64,-330"), 1)).value().state(),
                "own machine visible to its owner");
    }
}
