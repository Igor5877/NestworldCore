package net.nestworld.inspector.examples;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.world.ExecutorInfo;

/**
 * SDK 0.3.0 telemetry tour (INS-009/010/012/013/026): the SAME consumer code for the DemoProvider and the
 * NetworkProvider. It reads server details, regions with rounds, threads, MAIN-DEPS, machines by area, sleep, quarantine,
 * history (tiers 0..3, comparison, events), diagnostics ("explain the current state") and incidents, and checks only the
 * contract: every answer is a valid Result; a value is present when AVAILABLE; unknown numbers are unknown, not 0.
 * <pre>
 *   ./gradlew :examples:telemetryTour                                   → DemoProvider
 *   ./gradlew :examples:telemetryTour --args="bridge &lt;host&gt; &lt;port&gt;"  → NetworkProvider (real Core via the test bridge)
 * </pre>
 * Exit code = failed checks.
 */
public final class TelemetryTour {
    private TelemetryTour() {}

    public static void main(String[] args) throws Exception {
        Executor clientThread = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "client-thread"); t.setDaemon(true); return t; });
        Inspector in;
        if (args.length >= 3 && args[0].equals("bridge")) {
            in = Inspector.create(BridgeConnection.connect(args[1], Integer.parseInt(args[2])).provider(), clientThread);
            Thread.sleep(1500);   // handshake
        } else {
            in = Inspector.create(new DemoProvider(), clientThread);
        }
        int f = tour(in);
        System.out.println("[telemetry] RESULT " + (f == 0 ? "PASS" : "FAIL (" + f + ")"));
        in.close();
        System.exit(f);
    }

    static <T> Result<T> get(CompletableFuture<Result<T>> f) throws Exception { return f.get(10, TimeUnit.SECONDS); }

    static int fails;

    static <T> T show(String what, Result<T> r) {
        boolean valid = r != null && (r.availability().hasValue() ? r.value() != null : r.error() != null || r.availability() == Availability.LOADING);
        if (!valid) fails++;
        System.out.println("[telemetry] " + (valid ? "ok  " : "BAD ") + what + ": " + (r == null ? "null" : r.availability() + " " + r.source()
                + (r.error() != null ? " — " + r.error().message() : "")));
        return r != null && r.availability().hasValue() ? r.value() : null;
    }

    /** The consumer code under test: identical for every provider. */
    public static int tour(Inspector in) throws Exception {
        fails = 0;
        ServerDetails sd = show("server details", get(in.server().getDetails()));
        if (sd != null) {
            System.out.println("[telemetry]   core " + sd.versions().get("core") + ", tps " + sd.tps() + ", 10 s p50/p95/p99 " + sd.tick10s().p50() + " / "
                    + sd.tick10s().p95() + " / " + sd.tick10s().p99() + ", cpu " + sd.cpuProcessPercent() + ", errors " + sd.errors().keySet());
            if (sd.tick10s().ticks() == 0 && sd.tick10s().p95().isKnown()) { fails++; System.out.println("[telemetry] BAD p95 known without ticks"); }
        }
        Page<RegionSummary> regions = show("regions", get(in.regions().list(RegionQuery.all())));
        if (regions != null && !regions.items().isEmpty()) {
            RegionSummary r = regions.items().get(0);
            RegionDetails d = show("region detail " + r.regionId(), get(in.regions().getDetails(r.regionId())));
            if (d != null) System.out.println("[telemetry]   mode " + d.mode() + ", executor " + d.executor() + ", counters " + d.counters().keySet()
                    + ", unavailable " + d.unavailable().keySet());
            show("region rounds", get(in.regions().rounds(r.regionId(), 60)));
        }
        RoundsReport rr = show("rounds", get(in.server().getRounds(null, null, 60)));
        if (rr != null) System.out.println("[telemetry]   categories " + rr.categories().keySet() + ", repeated: " + rr.legend().get("repeated"));
        ThreadsSnapshot th = show("threads", get(in.tasks().threads()));
        if (th != null) System.out.println("[telemetry]   " + th.threads().size() + " threads, groups " + th.groups().keySet() + ", MAIN waits "
                + th.mainWaits().keySet() + ", contention: " + th.contention());
        List<ExecutorInfo> ex = show("executors", get(in.tasks().executors()));
        if (ex != null) System.out.println("[telemetry]   " + ex.size() + " executors");
        MainDepsSummary md = show("MAIN-DEPS", get(in.tasks().mainDeps()));
        if (md != null) System.out.println("[telemetry]   apply " + md.apply() + ", groups " + md.groups() + ", survey " + md.survey());
        show("MAIN-DEPS graph", get(in.tasks().mainDepsGraph(0, 32)));
        Page<MachineSummary> byDim = show("machines by dimension", get(in.machines().getTop(new MachineQuery(MachineSummary.Kind.DIMENSION,
                OwnershipScope.SERVER, null, null, MachineQuery.Sort.COST, SortDirection.DESCENDING, PageRequest.first(10)))));
        if (byDim != null) for (MachineSummary m : byDim.items()) System.out.println("[telemetry]   " + m.id() + " " + m.msPerTick() + " share " + m.share());
        SleepReport sl = show("sleep", get(in.machines().sleep()));
        if (sl != null) System.out.println("[telemetry]   sleep " + sl.availability() + (sl.reason().isEmpty() ? "" : " (" + sl.reason() + ")") + ", types " + sl.types().size());
        QuarantineReport q = show("quarantine", get(in.machines().quarantine()));
        if (q != null) System.out.println("[telemetry]   quarantine active " + q.active() + ", isolation " + q.isolationLevel() + ", actions " + q.actions());
        for (int tier = 0; tier <= 3; tier++) {
            MetricHistory h = show("history tier " + tier, get(in.server().getTelemetry(tier, tier == 0 ? List.of() : List.of("mspt", "tps"), 60)));
            if (h != null) System.out.println("[telemetry]   tier " + tier + " step " + h.stepSeconds() + " s, series " + h.names());
        }
        long now = System.currentTimeMillis() / 1000;
        IntervalComparison c = show("compare", get(in.server().compare("mspt", now - 120, now - 61, now - 60, now)));
        if (c != null) System.out.println("[telemetry]   mean " + c.a().mean() + " -> " + c.b().mean() + " (ratio " + c.ratioMean() + ")");
        show("events", get(in.server().getEvents(0, null, 50)));
        StateExplanation st = show("explain", get(in.diagnostics().explain(60)));
        if (st != null) System.out.println("[telemetry]   " + st.level() + ": " + st.text() + " (rules " + st.rules() + ", no data " + st.noDataRules() + ")");
        show("active issues", get(in.diagnostics().getActiveIssues()));
        IncidentList il = show("incidents", get(in.diagnostics().incidents()));
        if (il != null && !il.incidents().isEmpty()) {
            IncidentList.Summary s = il.incidents().get(0);
            System.out.println("[telemetry]   newest " + s.id() + " " + s.kind() + " complete=" + s.complete() + " repeats=" + s.repeats());
            if (!s.open()) show("incident summary", get(in.diagnostics().incident(s.id(), "summary")));
        }
        show("block context", get(in.machines().blockContext(null, 0, 0, 0)));
        return fails;
    }
}
