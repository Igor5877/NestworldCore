package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/** Active findings. Diagnostics never change anything. */
public final class DiagnosticsApi {
    private final Inspector in;

    public DiagnosticsApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<List<Issue>>> getActiveIssues() { return in.request(new Request.ActiveIssues()); }

    public Subscription subscribeActiveIssues(Consumer<Result<List<Issue>>> callback) { return in.subscribe(new Request.ActiveIssues(), callback); }

    // ---- SDK 0.3.0 (INS-012 / INS-026)

    /** "Explain the current state": every rule's verdict over the last {@code windowSeconds} (10..300). */
    public CompletableFuture<Result<StateExplanation>> explain(int windowSeconds) { return in.request(new Request.ExplainState(windowSeconds)); }

    /** Incident records, newest first (open ones included). A manual record = action "core.incident.record". */
    public CompletableFuture<Result<IncidentList>> incidents() { return in.request(new Request.Incidents()); }

    public Subscription subscribeIncidents(Consumer<Result<IncidentList>> callback) { return in.subscribe(new Request.Incidents(), callback); }

    /** One part of a record: summary, triggers, before, after, rounds, machines, gcSaveGeneration, diagnostics, raw. */
    public CompletableFuture<Result<IncidentPart>> incident(String id, String part) { return in.request(new Request.IncidentPartOf(id, part)); }
}
