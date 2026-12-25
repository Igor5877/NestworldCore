package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/** Server settings (Core settings API). All-or-nothing batches with optimistic concurrency (revision). */
public final class SettingsApi {
    private final Inspector in;

    public SettingsApi(Inspector in) { this.in = in; }

    /** @param section null = all */
    public CompletableFuture<Result<SettingsSnapshot>> list(String section) { return in.request(new Request.SettingsList(section)); }

    /** Dry run: nothing changes. */
    public CompletableFuture<Result<SettingsResult>> validate(String scope, long expectedRevision, List<SettingChange> changes) {
        return in.request(new Request.SettingsWrite("validate", scope, expectedRevision, changes, ActionsApi.newRequestId()));
    }

    /** @param scope session (live now, lost at restart) or persistent (stored; restart-only keys become pending) */
    public CompletableFuture<Result<SettingsResult>> apply(String scope, long expectedRevision, List<SettingChange> changes) {
        return in.request(new Request.SettingsWrite("apply", scope, expectedRevision, changes, ActionsApi.newRequestId()));
    }

    public CompletableFuture<Result<SettingsResult>> reset(String scope, long expectedRevision, List<SettingChange> keys) {
        return in.request(new Request.SettingsWrite("reset", scope, expectedRevision, keys, ActionsApi.newRequestId()));
    }

    /** Last applied changes, newest first (SDK 0.2.0, protocol v3). */
    public CompletableFuture<Result<List<SettingHistoryEntry>>> history(int max) { return in.request(new Request.SettingsHistory(max)); }
}
