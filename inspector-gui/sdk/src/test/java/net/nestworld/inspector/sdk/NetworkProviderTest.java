package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.network.NetworkProvider;
import net.nestworld.inspector.sdk.spi.Subscription;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class NetworkProviderTest {
    FakeCoreServer srv = new FakeCoreServer();
    NetworkProvider np;
    Inspector in;

    Inspector connect(int protocolMax) {
        NetworkProvider.Options o = new NetworkProvider.Options();
        o.timeoutMillis = 1500;
        o.helloTimeoutMillis = 800;
        o.protocolMax = protocolMax;
        np = new NetworkProvider(srv, o);
        in = Inspector.create(np, Runnable::run);
        np.onJoin("test-server", "minecraft:overworld", true);
        return in;
    }

    @AfterEach
    void close() {
        if (in != null) in.close();
        srv.close();
    }

    @Test
    void handshakeOverviewAndNoDemoData() {
        connect(2);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY");
        assertFalse(in.isDemo());
        assertEquals(2, in.info().protocol());
        Result<ServerOverview> r = T.get(in.server().getOverview());
        assertEquals(Availability.AVAILABLE, r.availability());
        assertEquals(Source.SERVER, r.source());
        ServerOverview o = r.value();
        assertEquals(20.0, o.tps().value(), 1e-6);
        assertFalse(o.msptP95().isKnown(), "the Core does not serve percentiles: unknown, not 0");
        assertFalse(o.memory().heapAfterGc().isKnown(), "afterGcMb absent → unknown");
        assertTrue(o.memory().afterGcHeapOnly());
        assertEquals(1, o.alerts().size());
        // knowledge (SDK 0.2.0): built-in help is served offline (Source.CLIENT); demo articles never appear
        Result<Article> art = T.get(in.knowledge().getArticle("demo.tps-drop", "en_us"));
        assertEquals(Availability.ERROR, art.availability());
        assertEquals(ErrorCode.NOT_FOUND, art.error().code());
        assertFalse(art.isDemo());
        Result<Article> core = T.get(in.knowledge().getArticle("core.regions", "en_us"));
        assertEquals(Availability.AVAILABLE, core.availability());
        assertEquals(Source.CLIENT, core.source());
        Result<Page<MachineSummary>> ind = T.get(in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.INDIVIDUAL, 10)));
        assertEquals(Availability.UNAVAILABLE, ind.availability());
        Result<RegionDetails> rd = T.get(in.regions().getDetails(new RegionId("minecraft:overworld", 4)));
        assertTrue(rd.value().summary().freeRunning());
        assertTrue(rd.value().unavailable().containsKey("counters"));
    }

    @Test
    void missingNumberStaysUnknown() {
        srv.overviewOmitsTps = true;
        connect(2);
        ServerOverview o = T.get(in.server().getOverview()).value();
        assertFalse(o.tps().isKnown());
        assertEquals(Health.NORMAL, o.health(), "assessed from MSPT only; TPS unknown is not 0 TPS");
    }

    @Test
    void historyMachinesPinsLookAtSettingsActions() {
        connect(2);
        MetricHistory h = T.get(in.server().getHistory(0)).value();
        assertTrue(Double.isNaN(h.get("tps")[0]));
        assertEquals(20.0, h.get("tps")[1], 1e-9);
        Page<MachineSummary> types = T.get(in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.TYPE, 10))).value();
        assertEquals("type:ae2:drive", types.items().get(0).id());
        assertEquals(5.0, types.items().get(0).msPerTick().value(), 1e-6, "50 ms over 10 s = 5 ms/s");
        assertEquals("ms/s", types.items().get(0).msPerTick().unit());
        assertEquals(0.25, types.items().get(0).share().value(), 1e-6);
        assertEquals(1, T.get(in.server().getPins()).value().mods().size());
        BlockInspection b = T.get(in.machines().lookAt(null, 0, 0, 0)).value();
        assertTrue(b.hit());
        assertEquals("interior", b.reason());
        SettingsSnapshot s = T.get(in.settings().list(null)).value();
        assertEquals(1000, s.revision());
        assertTrue(T.get(in.settings().apply("session", s.revision(), List.of(new SettingChange("autoPinThreshold", "10", -1)))).value().ok());
        SettingsResult conflict = T.get(in.settings().apply("session", s.revision(), List.of(new SettingChange("autoPinThreshold", "11", -1)))).value();
        assertEquals("conflict", conflict.errorCode());
        Map<String, String> params = Map.of("namespace", "ae2", "op", "add");
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, T.get(in.actions().execute("core.pin.mod.session", params, Confirmation.none())).error().code());
        ActionPreview pv = T.get(in.actions().preview("core.pin.mod.session", params)).value();
        ActionResult ar = T.get(in.actions().execute("core.pin.mod.session", params, Confirmation.of(pv))).value();
        assertEquals(ActionResult.Outcome.CONFIRMED, ar.outcome());
    }

    @Test
    void v1ServerHasNoSettings() {
        srv.serverMax = 1;
        connect(2);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY");
        assertEquals(1, in.info().protocol());
        assertEquals(Availability.UNAVAILABLE, T.get(in.settings().list(null)).availability());
        assertEquals(Availability.UNAVAILABLE, T.get(in.machines().lookAt(null, 0, 0, 0)).availability());
        assertEquals(Availability.AVAILABLE, T.get(in.server().getOverview()).availability());
    }

    @Test
    void deOpDuringSubscriptionDropsDataAndDenies() {
        connect(2);
        List<Result<ServerOverview>> got = new CopyOnWriteArrayList<>();
        List<ConnectionState> sessions = new CopyOnWriteArrayList<>();
        in.onSessionChange(sessions::add);
        Subscription s = in.server().subscribeOverview(got::add);
        T.waitFor(() -> !got.isEmpty(), "first push");
        assertEquals(Availability.AVAILABLE, got.get(0).availability());
        T.get(in.server().getOverview());
        assertTrue(in.cached(new net.nestworld.inspector.sdk.spi.Request.Overview()).isPresent());
        srv.changeOp(0, 2);
        T.waitFor(() -> got.get(got.size() - 1).availability() == Availability.DENIED, "DENIED after de-op");
        assertEquals(ConnectionState.Status.DENIED, in.connection().status());
        assertFalse(sessions.isEmpty(), "session change announced");
        assertTrue(in.cached(new net.nestworld.inspector.sdk.spi.Request.Overview()).isEmpty(), "cache dropped");
        assertEquals(Profile.PLAYER, T.get(in.access().getProfile()).value().profile());
        assertEquals(Availability.DENIED, T.get(in.server().getHistory(0)).availability());
        srv.changeOp(2, 2);
        T.waitFor(() -> got.get(got.size() - 1).availability() == Availability.AVAILABLE, "AVAILABLE after re-op");
        s.close();
        int n = got.size();
        srv.pushAll();
        try { Thread.sleep(200); } catch (InterruptedException e) { throw new AssertionError(e); }
        assertEquals(n, got.size(), "nothing after close()");
    }

    @Test
    void serverWithoutInspectorAndTimeouts() {
        srv.answerHello = false;
        connect(2);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.NO_INSPECTOR, "NO_INSPECTOR");
        Result<ServerOverview> r = T.get(in.server().getOverview());
        assertEquals(Availability.UNAVAILABLE, r.availability());
        assertEquals(Availability.UNAVAILABLE, T.get(in.commands().getTree()).availability(), "no tree source attached");
    }

    @Test
    void requestTimeoutAndCancellation() {
        connect(2);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY");
        srv.dropAll = true;
        Result<MetricHistory> r = T.get(in.server().getHistory(1));
        assertEquals(ErrorCode.TIMEOUT, r.error().code());
        var f = in.server().getHistory(2);
        assertTrue(f.cancel(false));
        assertTrue(f.isCancelled());
    }

    @Test
    void serverChangeResetsSession() {
        connect(2);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY");
        long e = in.connection().epoch();
        np.onLeave();
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.DISCONNECTED, "left");
        assertTrue(in.connection().epoch() > e);
        assertEquals(ErrorCode.DISCONNECTED, T.get(in.server().getOverview()).error().code());
        np.onJoin("other-server", "minecraft:overworld", true);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY again");
        assertEquals("other-server", in.connection().server());
    }
}
