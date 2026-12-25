package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/** Server overview, history and pins. All futures complete on the client thread. */
public final class ServerApi {
    private final Inspector in;

    public ServerApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<ServerOverview>> getOverview() { return in.request(new Request.Overview()); }

    /** Pushes about once per second while open. */
    public Subscription subscribeOverview(Consumer<Result<ServerOverview>> callback) { return in.subscribe(new Request.Overview(), callback); }

    /** @param tier 0 = 1 s × 600, 1 = 10 s × 720, 2 = 60 s × 1440 */
    public CompletableFuture<Result<MetricHistory>> getHistory(int tier) { return in.request(new Request.History(tier)); }

    public CompletableFuture<Result<MachinePinState>> getPins() { return in.request(new Request.Pins()); }

    // ---- SDK 0.2.0 (protocol v3)

    /** Metric registry: definitions, current values, NORMAL/WARNING/CRITICAL/UNKNOWN with spike vs sustained. */
    public CompletableFuture<Result<List<MetricInfo>>> getMetrics() { return in.request(new Request.Metrics()); }

    public Subscription subscribeMetrics(Consumer<Result<List<MetricInfo>>> callback) { return in.subscribe(new Request.Metrics(), callback); }

    /** Limits the server announced (request rate, cost, streams, frame sizes, timeouts). */
    public CompletableFuture<Result<ProtocolLimits>> getLimits() { return in.request(new Request.Limits()); }

    /** Sections this user may read now (server-filtered). */
    public CompletableFuture<Result<List<SectionInfo>>> getSections() { return in.request(new Request.Sections()); }

    /** Raw section by id (for server sections newer than this SDK). */
    public CompletableFuture<Result<SectionData>> getSection(String id, Map<String, Object> args) { return in.request(new Request.Section(id, args)); }

    public Subscription subscribeSection(String id, Map<String, Object> args, Consumer<Result<SectionData>> callback) {
        return in.subscribe(new Request.Section(id, args), callback);
    }

    // ---- SDK 0.3.0 (INS-009 / INS-013): server telemetry

    /** Versions, tick percentiles (1 s / 10 s / 60 s), CPU, memory, GC, subsystems, queues, errors (VIEW_SERVER). */
    public CompletableFuture<Result<ServerDetails>> getDetails() { return in.request(new Request.ServerDetailsOf()); }

    public Subscription subscribeDetails(Consumer<Result<ServerDetails>> callback) { return in.subscribe(new Request.ServerDetailsOf(), callback); }

    /** Executed / not executed work by reason ({@code dimension}/{@code region} null = all). */
    public CompletableFuture<Result<RoundsReport>> getRounds(String dimension, Integer region, int windowSeconds) {
        return in.request(new Request.Rounds(dimension, region, windowSeconds));
    }

    /** Telemetry history: tier 0 = every tick (60 s), 1 = 1 s × 300, 2 = 10 s × 360, 3 = 60 s × 1440; series empty = all. */
    public CompletableFuture<Result<MetricHistory>> getTelemetry(int tier, List<String> series, int maxPoints) {
        return in.request(new Request.TelemetryHistory(tier, series, maxPoints));
    }

    /** Compares two intervals (epoch seconds) of one history series. */
    public CompletableFuture<Result<IntervalComparison>> compare(String series, long aFrom, long aTo, long bFrom, long bTo) {
        return in.request(new Request.HistoryCompare(series, aFrom, aTo, bFrom, bTo));
    }

    /** Events (GC, SAVE, GENERATION, QUARANTINE, LOAD_PEAK, FAULT, HANG, INCIDENT, SPLIT, MERGE); kind null = all. */
    public CompletableFuture<Result<List<TelemetryEvent>>> getEvents(long sinceMillis, String kind, int max) {
        return in.request(new Request.TelemetryEvents(sinceMillis, kind, max));
    }

    // ---- SDK 0.4.0

    /** TPS, MSPT, own ping, players visible to this player; each value can be switched off by the server owner. */
    public CompletableFuture<Result<PublicStatus>> getPublicStatus() { return in.request(new Request.PublicStatusOf()); }

    public Subscription subscribePublicStatus(Consumer<Result<PublicStatus>> callback) { return in.subscribe(new Request.PublicStatusOf(), callback); }
}
