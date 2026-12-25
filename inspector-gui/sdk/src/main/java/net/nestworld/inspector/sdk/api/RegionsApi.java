package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/** Simulation regions. A region border is never an ownership boundary. */
public final class RegionsApi {
    private final Inspector in;

    public RegionsApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<Page<RegionSummary>>> list(RegionQuery query) { return in.request(new Request.RegionList(query)); }

    public CompletableFuture<Result<RegionDetails>> getDetails(RegionId regionId) { return in.request(new Request.RegionDetailsOf(regionId)); }

    /** Pushes about every 2 s while open (filtered/sorted/paged per query). */
    public Subscription subscribe(RegionQuery query, Consumer<Result<Page<RegionSummary>>> callback) {
        return in.subscribe(new Request.RegionList(query), callback);
    }

    /** SDK 0.3.0: executed / not executed work of one region by reason. */
    public CompletableFuture<Result<RoundsReport>> rounds(RegionId regionId, int windowSeconds) {
        return in.request(new Request.Rounds(regionId.dimension(), regionId.id(), windowSeconds));
    }
}
