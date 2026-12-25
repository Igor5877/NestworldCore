package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.nestworld.inspector.sdk.commands.ArgumentKind;
import net.nestworld.inspector.sdk.commands.CommandForm;
import net.nestworld.inspector.sdk.commands.CommandPaths;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.demo.DemoClock;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Subscription;
import org.junit.jupiter.api.Test;

class DemoProviderTest {
    static Inspector demo(DemoProvider p) { return Inspector.create(p, Runnable::run); }

    @Test
    void deterministicForSeedAndClockAndMarkedDemo() {
        DemoProvider a = new DemoProvider(), b = new DemoProvider();
        ServerOverview oa = T.get(demo(a).server().getOverview()).value(), ob = T.get(demo(b).server().getOverview()).value();
        assertEquals(oa, ob);
        Result<ServerOverview> r = T.get(demo(a).server().getOverview());
        assertTrue(r.isDemo());
        assertTrue(demo(a).isDemo());
        assertTrue(a.info().demo());
        a.controls().advance(5_000);
        assertNotEquals(oa.tps().value() + "/" + oa.msptMean().value(), T.get(demo(a).server().getOverview()).value().tps().value() + "/"
                + T.get(demo(a).server().getOverview()).value().msptMean().value(), "values move with the clock");
    }

    @Test
    void everyScenarioAnswersEverySectionWithoutThrowing() {
        for (DemoScenario s : DemoScenario.values()) {
            DemoProvider p = new DemoProvider();
            Inspector in = demo(p);
            p.controls().scenario(s);
            List<Result<?>> rs = new ArrayList<>();
            rs.add(T.get(in.server().getOverview()));
            rs.add(T.get(in.server().getHistory(0)));
            rs.add(T.get(in.regions().list(RegionQuery.all())));
            rs.add(T.get(in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.INDIVIDUAL, 20))));
            rs.add(T.get(in.diagnostics().getActiveIssues()));
            rs.add(T.get(in.commands().getTree()));
            rs.add(T.get(in.access().getProfile()));
            for (Result<?> r : rs) {
                assertNotNull(r.availability(), s.name());
                assertEquals(Source.DEMO, r.source());
                if (s == DemoScenario.DISCONNECTED) assertEquals(Availability.ERROR, r.availability());
            }
        }
    }

    @Test
    void scenarioShapesData() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        p.controls().scenario(DemoScenario.LOW_TPS);
        ServerOverview o = T.get(in.server().getOverview()).value();
        assertTrue(o.tps().value() < 15);
        assertEquals(Health.CRITICAL, o.health());
        assertFalse(o.alerts().isEmpty());
        p.controls().scenario(DemoScenario.REGION_OVERLOADED);
        Page<RegionSummary> regs = T.get(in.regions().list(RegionQuery.all())).value();
        assertEquals(7, regs.items().get(0).id(), "slowest first");
        RegionDetails d = T.get(in.regions().getDetails(regs.items().get(0).regionId())).value();
        assertEquals(40, d.counters().get("tickDebt").value(), 1e-9);   // SDK 0.3.0: the Core's core.region counter names
        assertTrue(d.unavailable().containsKey("roundsRepeated"), "not served → listed with a reason, not zero");
        p.controls().scenario(DemoScenario.STALE_DATA);
        assertEquals(Availability.STALE, T.get(in.server().getOverview()).availability());
        p.controls().scenario(DemoScenario.EMPTY);
        assertEquals(0, T.get(in.regions().list(RegionQuery.all())).value().total());
        MetricHistory h = T.get(in.server().getHistory(0)).value();
        assertTrue(h.names().isEmpty());
        p.controls().scenario(DemoScenario.NORMAL);
        MetricHistory h2 = T.get(in.server().getHistory(0)).value();
        assertTrue(Double.isNaN(h2.get("heapAfterGcMb")[0]), "no GC data yet = NaN, never 0");
        assertEquals(600, h2.get("tps").length);
    }

    @Test
    void hundredThousandMachinesLazyPaged() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        p.controls().scenario(DemoScenario.HUGE_MACHINES);
        long t0 = System.nanoTime();
        MachineQuery q = MachineQuery.topByCost(MachineSummary.Kind.INDIVIDUAL, 100);
        Page<MachineSummary> first = T.get(in.machines().getTop(q)).value();
        assertEquals(100_000, first.total());
        assertEquals(100, first.items().size());
        Set<String> ids = new HashSet<>();
        Page<MachineSummary> page = first;
        double last = Double.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            for (MachineSummary m : page.items()) {
                assertTrue(ids.add(m.id() + "#" + m.type()), "no duplicates across pages");
                assertTrue(m.msPerTick().value() <= last + 1e-12, "sorted descending");
                last = m.msPerTick().value();
            }
            page = T.get(in.machines().getTop(q.withPage(q.page().next(page)))).value();
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 20_000, "6 pages of 100k machines in " + ms + " ms");
        Page<MachineSummary> byType = T.get(in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.TYPE, 50))).value();
        assertTrue(byType.total() > 5);
    }

    @Test
    void permissionRevokedDuringSubscriptionAndAccessDenied() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        List<Result<ServerOverview>> got = new ArrayList<>();
        Subscription s = in.server().subscribeOverview(got::add);
        p.controls().scenario(DemoScenario.PERMISSION_REVOKED);
        p.controls().advance(3_000);
        assertEquals(Availability.AVAILABLE, got.get(got.size() - 1).availability());
        assertTrue(got.get(got.size() - 1).value().memory().heapMax().isKnown(), "staff sees memory");
        p.controls().advance(10_000);
        Result<ServerOverview> after = got.get(got.size() - 1);
        AccessProfile prof = T.get(in.access().getProfile()).value();
        assertEquals(Profile.PLAYER, prof.profile());
        // a player keeps only the public part: TPS, no memory, no positions
        assertEquals(Availability.AVAILABLE, after.availability());
        assertFalse(after.value().memory().heapMax().isKnown());
        assertTrue(after.value().players().isEmpty());
        assertEquals(Availability.DENIED, T.get(in.regions().list(RegionQuery.all())).availability());
        int n = got.size();
        s.close();
        p.controls().advance(5_000);
        assertEquals(n, got.size(), "no callback after close()");
        p.controls().scenario(DemoScenario.ACCESS_DENIED);
        assertEquals(Availability.DENIED, T.get(in.server().getOverview()).availability());
        assertEquals(ConnectionState.Status.DENIED, in.connection().status());
    }

    @Test
    void ownershipTwoPlayersOneRegionTeamChangeDuringSubscription() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        p.controls().profile(Profile.PLAYER);
        // REGION scope is refused for a player: a region is not an owner
        assertEquals(Availability.DENIED, T.get(in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.INDIVIDUAL, 10)
                .withScope(OwnershipScope.REGION))).availability());
        assertEquals(Availability.DENIED, T.get(in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.TYPE, 10)
                .withScope(OwnershipScope.SELF))).availability(), "aggregates over all owners are denied to players");
        // own + team machines are visible, foreign (kim) and undefined are not
        MachineQuery team = MachineQuery.topByCost(MachineSummary.Kind.INDIVIDUAL, 500).withScope(OwnershipScope.TEAM);
        List<Result<Page<MachineSummary>>> got = new ArrayList<>();
        Subscription s = in.subscribe(new net.nestworld.inspector.sdk.spi.Request.MachineTop(team), got::add);
        long sharedBefore = got.get(got.size() - 1).value().total();
        assertTrue(sharedBefore > 0);
        for (MachineSummary m : got.get(got.size() - 1).value().items()) {
            assertTrue(m.shared());
            assertNotEquals("Kim_Demo", m.owner());
        }
        MachineQuery mine = MachineQuery.topByCost(MachineSummary.Kind.INDIVIDUAL, 500).withScope(OwnershipScope.SELF);
        for (MachineSummary m : T.get(in.machines().getTop(mine)).value().items()) assertEquals("Alex_Demo", m.owner());
        // alex leaves the team during the subscription → shared machines disappear at once
        p.controls().team(p.controls().userId(), "builders", false);
        assertEquals(0, got.get(got.size() - 1).value().total());
        s.close();
        // two claims in the same region: alex's claim visible, sam's claim not
        assertTrue(T.get(in.machines().lookAt("minecraft:overworld", 100, 64, -330)).value().hit());
        BlockInspection foreign = T.get(in.machines().lookAt("minecraft:overworld", 140, 64, -330)).value();
        assertFalse(foreign.hit());
        assertEquals("foreign_claim", foreign.missReason());
        assertEquals("ownership_unknown", T.get(in.machines().lookAt("minecraft:overworld", 0, 64, 900)).value().missReason());
    }

    @Test
    void actionsNeedPreviewConfirmationAndAreIdempotent() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        Map<String, String> params = Map.of("namespace", "ae2", "op", "add");
        Result<ActionResult> noConf = T.get(in.actions().execute("core.pin.mod.session", params, Confirmation.none()));
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, noConf.error().code());
        ActionPreview pv = T.get(in.actions().preview("core.pin.mod.session", params)).value();
        assertTrue(pv.allowed());
        assertEquals(RiskClass.MODIFY, pv.risk());
        Result<ActionResult> ok = T.get(in.actions().execute("core.pin.mod.session", params, Confirmation.of(pv), "req-1"));
        assertTrue(ok.value().ok());
        Result<ActionResult> again = T.get(in.actions().execute("core.pin.mod.session", params, Confirmation.of(pv), "req-1"));
        assertTrue(again.value().duplicate(), "same requestId → replayed answer, not applied twice");
        Result<ActionResult> reuse = T.get(in.actions().execute("core.pin.mod.session", Map.of("namespace", "ae2", "op", "remove"), Confirmation.of(pv), "req-2"));
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, reuse.error().code(), "token bound to parameters and single use");
        p.controls().profile(Profile.MODERATOR);
        ActionPreview denied = T.get(in.actions().preview("core.pin.mod.session", params)).value();
        assertFalse(denied.allowed());
        assertEquals("permission", denied.refusal());
    }

    @Test
    void settingsRevisionConflictAllOrNothingDependency() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        SettingsSnapshot s = T.get(in.settings().list(null)).value();
        long rev = s.revision();
        SettingsResult ok = T.get(in.settings().apply("session", rev, List.of(new SettingChange("autoPinThreshold", "10", -1)))).value();
        assertTrue(ok.ok());
        SettingsResult stale = T.get(in.settings().apply("session", rev, List.of(new SettingChange("autoPinThreshold", "11", -1)))).value();
        assertEquals("conflict", stale.errorCode());
        long rev2 = T.get(in.settings().list(null)).value().revision();
        SettingsResult bad = T.get(in.settings().apply("session", rev2, List.of(new SettingChange("autoPinThreshold", "5", -1),
                new SettingChange("autoPin", "maybe", -1)))).value();
        assertFalse(bad.ok());
        assertEquals("10", T.get(in.settings().list(null)).value().get("autoPinThreshold").value(), "nothing applied");
        SettingsResult dep = T.get(in.settings().apply("persistent", rev2, List.of(new SettingChange("freeRunningRegions", "false", -1)))).value();
        assertEquals("dependency", dep.errorCode());
        SettingsResult restart = T.get(in.settings().apply("session", rev2, List.of(new SettingChange("freeRunningRegions", "false", -1)))).value();
        assertEquals("scope_unsupported", restart.errorCode());
    }

    @Test
    void latencyFailureInjectionAndDisconnect() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        p.controls().latency(1500);
        var f = in.server().getOverview();
        assertFalse(f.isDone(), "answer waits for the demo clock");
        p.controls().advance(2000);
        assertTrue(f.isDone());
        p.controls().latency(0).failNext(1, ErrorCode.RATE_LIMITED);
        assertEquals(ErrorCode.RATE_LIMITED, T.get(in.server().getOverview()).error().code());
        assertEquals(Availability.AVAILABLE, T.get(in.server().getOverview()).availability());
        p.controls().disconnect();
        assertEquals(ErrorCode.DISCONNECTED, T.get(in.server().getOverview()).error().code());
        p.controls().reconnect();
        assertEquals(Availability.AVAILABLE, T.get(in.server().getOverview()).availability());
    }

    @Test
    void sessionChangeDropsLateAnswers() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        p.controls().latency(1000);
        var f = in.server().getOverview();
        p.controls().scenario(DemoScenario.LOW_TPS);   // session change while the answer is in flight
        p.controls().advance(1500);
        assertEquals(ErrorCode.STALE_SESSION, T.get(f).error().code());
    }

    @Test
    void articleWithValidatedPng() {
        Inspector in = demo(new DemoProvider());
        Article uk = T.get(in.knowledge().getArticle("demo.tps-drop", "uk_ua")).value();
        assertEquals("uk_ua", uk.locale());
        Article.Image img = (Article.Image) uk.blocks().stream().filter(b -> b instanceof Article.Image).findFirst().orElseThrow();
        byte[] png = T.get(in.knowledge().getImage(img.ref())).value();
        assertEquals(img.ref().bytes(), png.length);
        assertEquals(0x89, png[0] & 255);
        assertFalse(T.get(in.knowledge().search("лаг", "uk_ua")).value().isEmpty(), "synonym search");
        assertEquals(Availability.ERROR, T.get(in.knowledge().getArticle("nope", "en_us")).availability());
    }

    @Test
    void commandTreeFormsSuggestionsPreview() {
        DemoProvider p = new DemoProvider();
        Inspector in = demo(p);
        CommandTree t = T.get(in.commands().getTree()).value();
        assertTrue(t.rootCommands().containsAll(List.of("nestworld", "tp", "execute", "demo_mod", "give")));
        // execute run → root is a cycle: enumeration terminates
        assertFalse(CommandPaths.executablePaths(t, null, true).isEmpty());
        assertTrue(CommandPaths.redirects(t).contains("run -> <root>"));
        CommandForm form = T.get(in.commands().describeForm(List.of("demo_mod", "configure", "<setting>"))).value();
        assertEquals(ArgumentKind.UNKNOWN, form.nextFields().get(0).kind());
        assertEquals("text", form.nextFields().get(0).fieldHint(), "unknown type → text input");
        CommandForm give = T.get(in.commands().describeForm(List.of("give", "<targets>", "<item>"))).value();
        assertTrue(give.executable(), "executable intermediate node");
        assertEquals("6400", give.nextFields().get(0).max());
        CommandForm st = T.get(in.commands().describeForm(List.of("nestworld", "status"))).value();
        assertTrue(st.documented());
        CommandForm undocumented = T.get(in.commands().describeForm(List.of("give"))).value();
        assertEquals(CommandForm.NO_DOCUMENTATION, undocumented.notice());
        List<Suggestion> sg = T.get(in.commands().getSuggestions("/nestworld st", 13)).value();
        assertEquals("status", sg.get(0).text());
        assertTrue(T.get(in.commands().getSuggestions("/nestworld status ", 18)).value().stream().anyMatch(s -> s.text().equals("minecraft:the_nether")));
        ActionPreview pv = T.get(in.commands().preview("/demo_mod configure speed fast")).value();
        assertTrue(pv.allowed());
        assertEquals(RiskClass.UNKNOWN, pv.risk(), "third-party metadata without a risk stays UNKNOWN");
        assertNotNull(pv.confirmationToken());
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, T.get(in.commands().execute("/demo_mod configure speed fast", Confirmation.none())).error().code());
        assertTrue(T.get(in.commands().execute("/demo_mod configure speed fast", Confirmation.of(pv))).value().ok());
        assertFalse(T.get(in.commands().preview("/give @a diamond 99999")).value().allowed(), "bounds checked locally");
        List<CommandEntry> found = T.get(in.commands().search("лаг", "uk_ua", 10)).value();
        assertTrue(found.stream().anyMatch(e -> e.syntax().equals("nestworld status")));
        p.controls().profile(Profile.PLAYER);
        assertFalse(T.get(in.commands().getTree()).value().rootCommands().contains("nestworld"), "tree follows permissions");
    }
}
