package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/** Machines (block entities): top lists by cost, context query for the block under the crosshair. */
public final class MachinesApi {
    private final Inspector in;

    public MachinesApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<Page<MachineSummary>>> getTop(MachineQuery query) { return in.request(new Request.MachineTop(query)); }

    /** @param dimension null = the source traces the player's view ray itself */
    public CompletableFuture<Result<BlockInspection>> lookAt(String dimension, int x, int y, int z) {
        return in.request(new Request.LookAt(dimension, x, y, z, 20));
    }

    // ---- SDK 0.3.0 (INS-010)

    /** Server-validated context of the block under the crosshair ({@code dimension} null = server ray trace). */
    public CompletableFuture<Result<BlockContext>> blockContext(String dimension, int x, int y, int z) {
        return in.request(new Request.BlockContextOf(dimension, x, y, z, 20));
    }

    /** Logical sleep (shadow): per contracted type; UNAVAILABLE when the server's Core has no sleep layer. */
    public CompletableFuture<Result<SleepReport>> sleep() { return in.request(new Request.SleepState()); }

    /** Quarantine state, history and the allowed actions (preview them with actions().preview). */
    public CompletableFuture<Result<QuarantineReport>> quarantine() { return in.request(new Request.QuarantineState()); }

    public Subscription subscribeQuarantine(Consumer<Result<QuarantineReport>> callback) { return in.subscribe(new Request.QuarantineState(), callback); }
}
