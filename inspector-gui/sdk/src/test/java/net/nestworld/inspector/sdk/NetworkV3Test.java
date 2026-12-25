package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.network.NetworkProvider;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** NetworkProvider against a protocol v3 server imitation (FakeCoreServer.V3, same message shapes as the Core). */
class NetworkV3Test {
    FakeCoreServer srv = new FakeCoreServer();
    NetworkProvider np;
    Inspector in;

    Inspector connect() {
        srv.serverMax = 3;
        NetworkProvider.Options o = new NetworkProvider.Options();
        o.timeoutMillis = 1500;
        o.helloTimeoutMillis = 800;
        np = new NetworkProvider(srv, o);
        in = Inspector.create(np, Runnable::run);
        np.onJoin("test-server", "minecraft:overworld", true);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY");
        return in;
    }

    @AfterEach
    void close() {
        if (in != null) in.close();
        srv.close();
    }

    @Test
    void handshakeV3SectionsAndTypedAnswers() {
        connect();
        assertEquals(3, in.info().protocol());
        assertTrue(in.info().capabilities().contains("section:core.overview"));
        Result<ServerOverview> o = T.get(in.server().getOverview());
        assertEquals(Availability.AVAILABLE, o.availability());
        assertEquals(20.0, o.value().tps().value(), 1e-6);
        assertEquals(1, o.value().players().size(), "players come from core.players (VIEW_PLAYER_POSITIONS)");
        Result<List<MetricInfo>> m = T.get(in.server().getMetrics());
        MetricInfo mspt = m.value().stream().filter(x -> x.id().equals("core.tick.mspt")).findFirst().orElseThrow();
        assertEquals(50.0, mspt.thresholds().critical(), 1e-9);
        MetricInfo cpu = m.value().stream().filter(x -> x.id().equals("core.cpu.process")).findFirst().orElseThrow();
        assertFalse(cpu.value().isKnown(), "not measured is unknown, never 0");
        assertEquals(Health.UNKNOWN, cpu.state());
        Result<SettingsSnapshot> st = T.get(in.settings().list(null));
        assertEquals("How many errors are tolerated before auto-pin acts.", st.value().settings().get(0).impact());
        assertEquals(Permission.CHANGE_SETTINGS, st.value().settings().get(0).requiredPermission());
        Result<ProtocolLimits> lim = T.get(in.server().getLimits());
        assertEquals(8, lim.value().get("maxStreams", -1));
        Result<Page<RegionSummary>> rl = T.get(in.regions().list(RegionQuery.all()));
        assertEquals(2, rl.value().items().size());
        Result<SectionData> raw = T.get(in.server().getSection("core.public", Map.of()));
        assertEquals(3, ((Number) raw.value().data().get("players")).intValue());
        Result<SectionData> unknown = T.get(in.server().getSection("x.unknown", Map.of()));
        assertEquals(Availability.UNAVAILABLE, unknown.availability());
    }

    @Test
    void confirmationsAreServerIssuedSingleUseAndBound() {
        connect();
        Map<String, String> p = Map.of("namespace", "botania", "op", "add");
        Result<ActionResult> noTok = T.get(in.actions().execute("core.pin.mod.session", p, Confirmation.none()));
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, noTok.error().code());
        ActionPreview pv = T.get(in.actions().preview("core.pin.mod.session", p)).value();
        assertTrue(pv.confirmationToken().startsWith("ct-"), "token minted by the server");
        Result<ActionResult> other = T.get(in.actions().execute("core.pin.mod.session", Map.of("namespace", "create", "op", "add"), Confirmation.of(pv)));
        assertEquals("mismatch", other.error().detail().get("reason"));
        Result<ActionResult> replay = T.get(in.actions().execute("core.pin.mod.session", p, Confirmation.of(pv)));
        assertEquals("used", replay.error().detail().get("reason"), "a token is consumed by the first attempt");
        ActionPreview pv2 = T.get(in.actions().preview("core.pin.mod.session", p)).value();
        String req = ActionsApiHelper.id();
        Result<ActionResult> ok = T.get(in.actions().execute("core.pin.mod.session", p, Confirmation.of(pv2), req));
        assertTrue(ok.value().ok());
        Result<ActionResult> dup = T.get(in.actions().execute("core.pin.mod.session", p, Confirmation.none(), req));
        assertTrue(dup.value().duplicate(), "same requestId: remembered answer, not executed twice");
    }

    @Test
    void lostDeltaTriggersResyncAndStateStaysCorrect() throws Exception {
        connect();
        List<Result<SectionData>> got = new CopyOnWriteArrayList<>();
        Subscription s = in.server().subscribeSection("core.public", Map.of(), got::add);
        T.waitFor(() -> got.size() >= 1, "snapshot");
        srv.pushAll();
        T.waitFor(() -> got.size() >= 2, "delta");
        srv.dropNextDelta = true;
        srv.pushAll();          // rev n+1 lost
        srv.pushAll();          // rev n+2 arrives with base n+1 ≠ client rev → resync → snap
        T.waitFor(() -> srv.v3.log.contains("v3.resync"), "resync sent");
        T.waitFor(() -> ((Number) got.get(got.size() - 1).value().data().get("t")).longValue() == srv.v3.tick, "state equals server state");
        s.close();
        T.waitFor(() -> srv.v3.log.contains("v3.unsub"), "unsub sent on close");
    }

    @Test
    void revocationMidStreamDeniesAndInvalidates() {
        connect();
        List<Result<Page<RegionSummary>>> got = new CopyOnWriteArrayList<>();
        in.regions().subscribe(RegionQuery.all(), got::add);
        T.waitFor(() -> !got.isEmpty() && got.get(got.size() - 1).availability() == Availability.AVAILABLE, "regions");
        long epoch = in.connection().epoch();
        srv.changeAccessV3(0);
        T.waitFor(() -> got.get(got.size() - 1).availability() == Availability.DENIED, "DENIED after revoke");
        assertTrue(in.connection().epoch() > epoch, "permission change = new epoch (cache dropped)");
        assertEquals(Profile.PLAYER, T.get(in.access().getProfile()).value().profile());
        assertTrue(in.cached(new Request.RegionList(RegionQuery.all())).isEmpty(), "stock client cache invalidated");
        Result<ServerOverview> pub = T.get(in.server().getOverview());
        assertEquals(Availability.AVAILABLE, pub.availability(), "a player still gets the public part");
        assertTrue(pub.value().players().isEmpty(), "no names/positions for a player");
        Result<Page<RegionSummary>> regions = T.get(in.regions().list(RegionQuery.all()));
        assertEquals(Availability.DENIED, regions.availability());
    }

    @Test
    void v2ServerFallback() {
        srv.serverMax = 2;
        NetworkProvider.Options o = new NetworkProvider.Options();
        o.timeoutMillis = 1500;
        np = new NetworkProvider(srv, o);
        in = Inspector.create(np, Runnable::run);
        np.onJoin("old", "minecraft:overworld", true);
        T.waitFor(() -> in.connection().status() == ConnectionState.Status.READY, "READY");
        assertEquals(2, in.info().protocol());
        assertEquals(Availability.AVAILABLE, T.get(in.server().getOverview()).availability());
        assertEquals(Availability.UNAVAILABLE, T.get(in.server().getMetrics()).availability(), "v3-only data on a v2 server: UNAVAILABLE");
    }

    static final class ActionsApiHelper {
        static String id() { return net.nestworld.inspector.sdk.api.ActionsApi.newRequestId(); }
    }
}
