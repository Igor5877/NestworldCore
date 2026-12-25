package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/** Typed operations (never arbitrary command strings). Preview first; dangerous ones need the preview's confirmation. */
public final class ActionsApi {
    private final Inspector in;

    public ActionsApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<List<ActionDescriptor>>> list() { return in.request(new Request.Actions()); }

    public CompletableFuture<Result<ActionPreview>> preview(String actionId, Map<String, String> parameters) {
        return in.request(new Request.ActionPreviewOf(actionId, parameters));
    }

    /** A fresh request id per user action; reuse it only to retry the SAME action (it is then not applied twice). */
    public CompletableFuture<Result<ActionResult>> execute(String actionId, Map<String, String> parameters, Confirmation confirmation) {
        return in.request(new Request.ActionRun(actionId, parameters, confirmation, newRequestId()));
    }

    public CompletableFuture<Result<ActionResult>> execute(String actionId, Map<String, String> parameters, Confirmation confirmation,
                                                           String requestId) {
        return in.request(new Request.ActionRun(actionId, parameters, confirmation, requestId));
    }

    public static String newRequestId() { return "sdk-" + java.util.UUID.randomUUID(); }
}
