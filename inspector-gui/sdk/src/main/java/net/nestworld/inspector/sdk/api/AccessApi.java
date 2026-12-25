package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/** The user's profile and permissions as the SERVER sees them. A GUI mode switch grants nothing. */
public final class AccessApi {
    private final Inspector in;

    public AccessApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<AccessProfile>> getProfile() { return in.request(new Request.Access()); }

    /** Fires on every permission change (e.g. de-op): drop what the user may no longer see. */
    public Subscription subscribeProfile(Consumer<Result<AccessProfile>> callback) { return in.subscribe(new Request.Access(), callback); }
}
