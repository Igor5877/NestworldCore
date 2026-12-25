package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.Result;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;
import net.nestworld.inspector.sdk.world.MapPage;
import net.nestworld.inspector.sdk.world.MapQuery;
import net.nestworld.inspector.sdk.world.WorldObject;
import net.nestworld.inspector.sdk.world.WorldObjectRef;

/**
 * Load map over terrain (INS-024) and world objects for highlighting (INS-025). The terrain itself is NOT served:
 * the GUI draws terrain from what the client already has (or a map-mod adapter) and overlays these cells. Mouse moves
 * are answered from the GUI's own cache of pages; request a new page only when the view, zoom, layer or interval
 * changes (cancel the previous future).
 */
public final class WorldApi {
    private final Inspector in;

    public WorldApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<MapPage>> map(MapQuery query) { return in.request(new Request.MapArea(query)); }

    /** Re-delivered on each data revision (about every 2 s); pass a query with sinceRevision for deltas. */
    public Subscription subscribeMap(MapQuery query, Consumer<Result<MapPage>> callback) { return in.subscribe(new Request.MapArea(query), callback); }

    public CompletableFuture<Result<WorldObject>> object(WorldObjectRef ref, int maxBlocks) { return in.request(new Request.ObjectOf(ref, maxBlocks)); }

    /** Objects (machine, its group, its network) at a block — the entry point for "click a block". */
    public CompletableFuture<Result<List<WorldObject>>> objectsAt(String dimension, int x, int y, int z) {
        return in.request(new Request.ObjectsAt(dimension, x, y, z));
    }
}
