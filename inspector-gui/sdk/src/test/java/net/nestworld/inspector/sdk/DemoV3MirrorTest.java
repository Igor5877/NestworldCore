package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Subscription;
import org.junit.jupiter.api.Test;

/** The DemoProvider mirrors the server's protocol v3 behaviours (SDK 0.2.0). */
class DemoV3MirrorTest {
    @Test
    void confirmationsSingleUseAndRevokedByPermissionChange() {
        DemoProvider d = new DemoProvider();
        try (Inspector in = Inspector.create(d, Runnable::run)) {
            Map<String, String> p = Map.of("namespace", "ae2", "op", "add");
            ActionPreview pv = T.get(in.actions().preview("core.pin.mod.session", p)).value();
            assertTrue(T.get(in.actions().execute("core.pin.mod.session", p, Confirmation.of(pv))).value().ok());
            Result<ActionResult> replay = T.get(in.actions().execute("core.pin.mod.session", p, Confirmation.of(pv)));
            assertEquals(ErrorCode.CONFIRMATION_REQUIRED, replay.error().code());
            assertEquals("used", replay.error().detail().get("reason"));
            ActionPreview pv2 = T.get(in.actions().preview("core.pin.mod.session", Map.of("namespace", "mekanism", "op", "add"))).value();
            d.controls().profile(Profile.MODERATOR).profile(Profile.ADMINISTRATOR);   // permissions changed in between
            Result<ActionResult> revoked = T.get(in.actions().execute("core.pin.mod.session", Map.of("namespace", "mekanism", "op", "add"), Confirmation.of(pv2)));
            assertEquals("revoked", revoked.error().detail().get("reason"));
        }
    }

    @Test
    void subscriptionLimitLikeTheServer() {
        DemoProvider d = new DemoProvider();
        try (Inspector in = Inspector.create(d, Runnable::run)) {
            List<Subscription> subs = new ArrayList<>();
            for (int i = 0; i < DemoProvider.MAX_SUBSCRIPTIONS; i++) subs.add(in.server().subscribeOverview(r -> { }));
            List<Result<ServerOverview>> got = new ArrayList<>();
            in.server().subscribeOverview(got::add);
            assertEquals(1, got.size());
            assertEquals(ErrorCode.RATE_LIMITED, got.get(0).error().code());
            assertEquals("too_many_subscriptions", got.get(0).error().detail().get("serverError"));
            d.controls().advance(3000);
            assertEquals(1, got.size(), "a refused subscription never pushes");
            subs.forEach(Subscription::close);
        }
    }

    @Test
    void metricsLimitsSectionsAndSettingsHistory() {
        DemoProvider d = new DemoProvider();
        try (Inspector in = Inspector.create(d, Runnable::run)) {
            List<MetricInfo> m = T.get(in.server().getMetrics()).value();
            MetricInfo mspt = m.stream().filter(x -> x.id().equals("core.tick.mspt")).findFirst().orElseThrow();
            assertEquals(50.0, mspt.thresholds().critical(), 1e-9);
            MetricInfo cpu = m.stream().filter(x -> x.id().equals("core.cpu.process")).findFirst().orElseThrow();
            assertFalse(cpu.value().isKnown());
            assertEquals(8, T.get(in.server().getLimits()).value().get("maxStreams", -1));
            assertTrue(T.get(in.server().getSections()).value().stream().anyMatch(s -> s.id().equals("core.overview")));
            SettingsSnapshot st = T.get(in.settings().list(null)).value();
            SettingInfo k = st.settings().stream().filter(s -> s.live() && s.type().equals("int")).findFirst().orElseThrow();
            Result<SettingsResult> r = T.get(in.settings().apply("session", st.revision(), List.of(new SettingChange(k.key(), k.min(), k.revision()))));
            assertTrue(r.value().ok(), String.valueOf(r.value()));
            List<SettingHistoryEntry> h = T.get(in.settings().history(10)).value();
            assertEquals(k.key(), h.get(0).key());
            d.controls().profile(Profile.PLAYER);
            assertFalse(T.get(in.server().getSections()).value().stream().anyMatch(s -> s.id().equals("core.overview")), "catalog filtered by permission");
            assertEquals(Availability.DENIED, T.get(in.settings().history(10)).availability());
        }
    }
}
