package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.network.NetworkProvider;
import net.nestworld.inspector.sdk.spi.InspectorProvider;
import net.nestworld.inspector.sdk.spi.Request;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/** SDK 0.3.0 telemetry requests: the same contract on the demo, a v2 server and a v3 server (INS-019). */
class TelemetryContractTest {
    static final List<Request<?>> ALL = List.of(new Request.ServerDetailsOf(), new Request.Rounds(null, null, 60), new Request.Threads(),
            new Request.MainDepsOverview(), new Request.MainDepsGraph(0, 16), new Request.SleepState(), new Request.QuarantineState(),
            new Request.TelemetryHistory(0, List.of(), 60), new Request.TelemetryHistory(1, List.of("mspt"), 60), new Request.TelemetryHistory(3, List.of(), 60),
            new Request.HistoryCompare("mspt", 1, 2, 3, 4), new Request.TelemetryEvents(0, null, 10), new Request.ExplainState(60), new Request.Incidents(),
            new Request.IncidentPartOf("inc-20261222-190000-hang-1", "summary"), new Request.BlockContextOf(null, 0, 0, 0, 20), new Request.Executors(),
            new Request.RegionDetailsOf(new RegionId("minecraft:overworld", 3)), new Request.ActiveIssues(),
            new Request.MachineTop(new MachineQuery(MachineSummary.Kind.DIMENSION, OwnershipScope.SERVER, null, null, MachineQuery.Sort.COST,
                    SortDirection.DESCENDING, PageRequest.first(10))));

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
    void everyTelemetryRequestAnswersWithAValidResult(String kind) {
        FakeCoreServer srv = new FakeCoreServer();
        try (Inspector in = Inspector.create(provider(kind, srv), Runnable::run)) {
            for (Request<?> r : ALL) {
                Result<?> res = T.get(in.request(r));
                assertNotNull(res, r.name());
                if (res.availability().hasValue()) assertNotNull(res.value(), r.name());
                else assertNotNull(res.error(), r.name() + " " + res.availability());
                assertEquals(kind.equals("demo"), res.isDemo(), "demo flag only from the demo: " + r.name());
                if (kind.equals("network3") || kind.equals("demo")) assertTrue(res.availability().hasValue(), kind + " " + r.name() + " " + res.error());
                if (kind.equals("network") && !(r instanceof Request.RegionDetailsOf) && !(r instanceof Request.ActiveIssues)) {
                    assertEquals(Availability.UNAVAILABLE, res.availability(), "v2 server: " + r.name());   // never demo, never zeros
                }
            }
        } finally {
            srv.close();
        }
    }

    @Test
    void v3MappingKeepsUnknownsUnknown() {
        FakeCoreServer srv = new FakeCoreServer();
        try (Inspector in = Inspector.create(provider("network3", srv), Runnable::run)) {
            ServerDetails sd = T.get(in.server().getDetails()).value();
            assertEquals(12 * 1.4, sd.tick10s().p95().value(), 0.01);
            assertFalse(sd.cpuSystemPercent().isKnown(), "absent field = unknown, not 0");
            assertEquals(3, sd.errors().size());
            MetricHistory h = T.get(in.server().getTelemetry(1, List.of("mspt"), 10)).value();
            assertTrue(Double.isNaN(h.get("mspt")[1]), "NaN gap decoded as NaN");
            assertEquals(12.0, h.get("mspt")[0], 1e-9);
            RegionDetails d = T.get(in.regions().getDetails(new RegionId("minecraft:overworld", 3))).value();
            assertEquals("REGION", d.mode());
            assertTrue(d.counters().containsKey("roundsExecuted"));
            assertTrue(d.counters().containsKey("notExecuted:emergency_skip"));
            assertTrue(d.unavailable().containsKey("roundsRepeated"), "repeated rounds: unavailable with a reason");
            List<Issue> issues = T.get(in.diagnostics().getActiveIssues()).value();
            assertEquals(1, issues.size());
            assertEquals(Issue.Confidence.CONFIRMED, issues.get(0).confidence());
            assertEquals(List.of("core.tps-mspt"), issues.get(0).articles());
            ThreadsSnapshot t = T.get(in.tasks().threads()).value();
            assertEquals(2, t.threads().size());
            assertFalse(t.threads().get(1).cpuMs().isKnown(), "warming thread: CPU unknown");
            assertEquals(1, t.threads().get(0).intervals().size());
            assertEquals(600.0, t.threads().get(0).intervals().get(0).cpuMs(), 1e-9);
            assertEquals(2, T.get(in.tasks().executors()).value().size());
            SleepReport s = T.get(in.machines().sleep()).value();
            assertEquals(Availability.UNAVAILABLE, s.availability());
            IntervalComparison c = T.get(in.server().compare("mspt", 1, 2, 3, 4)).value();
            assertEquals(2.0, c.ratioMean().value(), 1e-9);
            IncidentList il = T.get(in.diagnostics().incidents()).value();
            assertEquals(2, il.incidents().get(0).repeats());
        } finally {
            srv.close();
        }
    }

    @Test
    void threadDataNeedsTheExecutorsPermission() {
        FakeCoreServer srv = new FakeCoreServer();
        srv.op = 2;
        try (Inspector in = Inspector.create(provider("network3", srv), Runnable::run)) {
            assertEquals(Availability.DENIED, T.get(in.tasks().threads()).availability());
            assertEquals(Availability.AVAILABLE, T.get(in.server().getDetails()).availability());
        } finally {
            srv.close();
        }
        DemoProvider demo = new DemoProvider();
        demo.controls().profile(Profile.MODERATOR);
        try (Inspector in = Inspector.create(demo, Runnable::run)) {
            assertEquals(Availability.DENIED, T.get(in.tasks().threads()).availability());
            assertEquals(Availability.AVAILABLE, T.get(in.server().getDetails()).availability());
        }
    }
}
