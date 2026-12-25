package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.network.NetworkProvider;
import net.nestworld.inspector.sdk.spi.InspectorProvider;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The same contract checks on both providers (INS-019 basics). */
class ContractTest {
    static final List<Request<?>> ALL = List.of(new Request.Overview(), new Request.History(0), new Request.Pins(),
            new Request.RegionList(RegionQuery.all()), new Request.RegionDetailsOf(new RegionId("minecraft:overworld", 3)),
            new Request.MachineTop(MachineQuery.topByCost(MachineSummary.Kind.TYPE, 10)), new Request.LookAt(null, 0, 0, 0, 20), new Request.Tree(),
            new Request.CommandSearch("", "en_us", 10), new Request.Suggestions("", 0), new Request.Form(List.of()), new Request.Actions(),
            new Request.SettingsList(null), new Request.ArticleOf("x", "en_us"), new Request.ArticleSearch("", "en_us"), new Request.ActiveIssues(),
            new Request.ArticleOf("core.tps-mspt", "uk_ua"), new Request.ArticleCategories("en_us"),
            new Request.Access(), new Request.MapArea(net.nestworld.inspector.sdk.world.MapQuery.of("minecraft:overworld", 0, 0, 255, 255, 0,
                    net.nestworld.inspector.sdk.world.MapLayer.CPU_TIME)), new Request.Executors(),
            new Request.Tasks(net.nestworld.inspector.sdk.world.TaskQuery.all()),
            // SDK 0.2.0 (protocol v3) — the same contract on every provider
            new Request.Metrics(), new Request.SettingsHistory(10), new Request.Limits(), new Request.Sections(),
            new Request.Section("core.public", java.util.Map.of()), new Request.Section("x.unknown", java.util.Map.of()));

    InspectorProvider provider(String kind, FakeCoreServer srv) {
        if (kind.equals("demo")) return new DemoProvider();
        if (kind.equals("network3")) srv.serverMax = 3;
        NetworkProvider.Options o = new NetworkProvider.Options();
        o.timeoutMillis = 1500;
        NetworkProvider np = new NetworkProvider(srv, o);
        np.onJoin("s", "minecraft:overworld", true);
        return np;
    }

    @ParameterizedTest
    @ValueSource(strings = {"demo", "network", "network3"})
    void everyRequestAnswersWithAValidResult(String kind) {
        FakeCoreServer srv = new FakeCoreServer();
        try (Inspector in = Inspector.create(provider(kind, srv), Runnable::run)) {
            for (Request<?> r : ALL) {
                Result<?> res = T.get(in.request(r));
                assertNotNull(res, r.name());
                if (res.availability().hasValue()) assertNotNull(res.value(), r.name());
                else if (res.availability() != Availability.LOADING) assertNotNull(res.error(), r.name() + " " + res.availability());
                assertEquals(kind.equals("demo"), res.isDemo(), "demo flag only from the demo: " + r.name());
            }
        } finally {
            srv.close();
        }
    }

    /** INS-014: the built-in public help is the same on both providers, offline, and filtered by the profile. */
    @ParameterizedTest
    @ValueSource(strings = {"demo", "network"})
    void builtInHelpIsIdenticalOnBothProviders(String kind) {
        FakeCoreServer srv = new FakeCoreServer();
        try (Inspector in = Inspector.create(provider(kind, srv), Runnable::run)) {
            // a technical article: administrators only, so the server's access answer is needed first
            T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY");
            Result<Article> a = T.get(in.knowledge().getArticle("core.tps-mspt", "en_us"));
            assertTrue(a.availability().hasValue(), String.valueOf(a.error()));
            assertEquals("Reading TPS, MSPT and the 50 ms budget", a.value().title());
            assertEquals("nestworld:core", a.value().packId());
            Article.Image img = (Article.Image) a.value().blocks().stream().filter(b -> b instanceof Article.Image).findFirst().orElseThrow();
            Result<byte[]> png = T.get(in.knowledge().getImage(img.ref()));
            assertTrue(png.availability().hasValue(), String.valueOf(png.error()));
            assertEquals(img.ref().bytes(), png.value().length);
            assertTrue(a.value().blocks().stream().anyMatch(b -> b instanceof Article.Comparison));
            assertTrue(a.value().blocks().stream().anyMatch(b -> b instanceof Article.Telemetry));
            assertTrue(a.value().blocks().stream().anyMatch(b -> b instanceof Article.Table));
            List<String> cats = new ArrayList<>();
            T.get(in.knowledge().getCategories("uk_ua")).value().forEach(c -> cats.add(c.id()));
            assertTrue(cats.containsAll(List.of("performance", "regions", "administration", "commands")), cats.toString());
            // admin view (demo default ADMINISTRATOR, fake server op 4) sees the admin articles
            assertTrue(T.get(in.knowledge().getArticle("core.pins", "uk_ua")).availability().hasValue());
            assertFalse(T.get(in.knowledge().search("тпс", "uk_ua")).value().isEmpty());
        } finally {
            srv.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"demo", "network", "network3"})
    void subscriptionCloseStopsCallbacks(String kind) throws Exception {
        FakeCoreServer srv = new FakeCoreServer();
        InspectorProvider p = provider(kind, srv);
        try (Inspector in = Inspector.create(p, Runnable::run)) {
            List<Result<ServerOverview>> got = new java.util.concurrent.CopyOnWriteArrayList<>();
            Subscription s = in.server().subscribeOverview(got::add);
            T.waitFor(() -> !got.isEmpty(), "first update");
            s.close();
            assertTrue(s.isClosed());
            int n = got.size();
            if (p instanceof DemoProvider d) d.controls().advance(5000); else { srv.pushAll(); Thread.sleep(200); }
            assertEquals(n, got.size());
            assertEquals(0, in.openSubscriptions());
        } finally {
            srv.close();
        }
    }
}
