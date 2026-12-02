package net.nestworld.region;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.nestworld.modapi.diagnostics.DiagnosticsBackendRegistry;
import net.nestworld.modapi.diagnostics.JournalBackend;
import net.nestworld.modapi.diagnostics.NestWorldJournal;
import net.nestworld.modapi.diagnostics.NestWorldReports;
import net.nestworld.modapi.diagnostics.ReportBackend;
import net.nestworld.modapi.diagnostics.ReportSectionProvider;
import net.nestworld.modapi.pins.NestWorldPins;
import net.nestworld.modapi.pins.PinBackend;
import net.nestworld.modapi.pins.PinBackendRegistry;
import net.nestworld.modapi.pins.PinState;

/**
 * MODAPI-FACADES-001 tests.
 * <ul>
 *   <li>{@link ModApiFacadeStandaloneTests#main} (standalone, NO Core backend — run with the modapi classes, this class, slf4j and the vanilla
 *       classes): stock-Forge behaviour of the three facades, then facade ↔ backend wiring against FAKE backends
 *       (pending replay at install, argument mapping, token discipline, argument validation).</li>
 *   <li>{@link #runServer} (server start, {@code -Dnestworld.autoPinTest=true} or {@code -Dnestworld.modapiFacadeTest
 *       =true}): the same facades against the REAL Core backends (session pin, report section collected by
 *       ReportSections, journal active() == ExternalJournal.active()).</li>
 * </ul>
 */
public final class ModApiFacadeTests {
    private ModApiFacadeTests() {}

    private static final List<String> out = new ArrayList<>();
    private static boolean ok = true;

    private static void check(boolean c, String what) {
        out.add((c ? "PASS " : "FAIL ") + what);
        ok &= c;
    }

    // ------------------------------------------------------------------ server (real backends)

    public static boolean runServer(net.minecraft.server.MinecraftServer server) {
        out.clear();
        ok = true;
        check(PinBackendRegistry.current() instanceof ModApiFacadeBackends.Pins, "real pin backend installed");
        check(net.nestworld.modapi.NestWorldApiVersion.platform() == net.nestworld.modapi.NestWorldApiVersion.Platform.NESTWORLD
                && net.nestworld.modapi.NestWorldApiVersion.nestworldBacked(net.nestworld.modapi.NestWorldApiVersion.Feature.REPORT_SECTIONS),
                "platform NESTWORLD, core " + net.nestworld.modapi.NestWorldApiVersion.coreVersion() + ", API " + net.nestworld.modapi.NestWorldApiVersion.API_VERSION);
        check(DiagnosticsBackendRegistry.reports() instanceof ModApiFacadeBackends.Reports
                && DiagnosticsBackendRegistry.journal() instanceof ModApiFacadeBackends.Journal, "real diagnostics backends installed");
        check(NestWorldPins.requestSessionPin("nwselftest", "nwselftest_facade", "MODAPI-FACADES-001 self-test"), "session pin accepted");
        check(NestWorldPins.state("nwselftest_facade") == PinState.PINNED && NestWorldPins.origins("nwselftest_facade").contains("session"),
                "pin visible: PINNED, origin session (" + NestWorldPins.origins("nwselftest_facade") + ")");
        check("nwselftest: MODAPI-FACADES-001 self-test".equals(NestWorldPins.sessionPins().get("nwselftest_facade"))
                && NestworldPins.isModPinnedAnyOrigin("nwselftest_facade"), "same pin through the Core API (reason carries the caller id)");
        String id = NestWorldReports.registerSection("nwselftest", "facade", (s, a) -> {
            net.minecraft.nbt.CompoundTag t = new net.minecraft.nbt.CompoundTag();
            t.putString("thread", Thread.currentThread().getName());
            t.putBoolean("main", s.isSameThread());
            return t;
        });
        check(net.nestworld.inspect.InspectorSections.ids().contains(id), "section visible in InspectorSections");
        Map<String, String> r = net.nestworld.inspect.ReportSections.collect(server, UUID.randomUUID(), 50, 150, 65536).join();
        String v = r.get("nwselftest.facade");
        check(v != null && v.contains("\"main\":1"), "section collected on MAIN by ReportSections: " + v);
        NestWorldReports.unregisterSection("nwselftest", "facade");
        check(!net.nestworld.inspect.InspectorSections.ids().contains(id), "section unregistered");
        check(NestWorldJournal.active() == net.nestworld.diagnostics.journal.ExternalJournal.active(), "journal active() == ExternalJournal.active()");
        org.apache.logging.log4j.Logger log = org.apache.logging.log4j.LogManager.getLogger("NestWorld/ModApiFacadeTest");
        for (String line : out) log.info("[MODAPI-FACADES SELF-TEST] {}", line);
        log.info("[MODAPI-FACADES SELF-TEST] {}", ok ? "PASS" : "FAIL");
        return ok;
    }
}
