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
 * MODAPI-FACADES-001 standalone tests (no Core classes; see ModApiFacadeTests for the server part).
 * <ul>
 *   <li>{@link #main} (standalone, NO Core backend — run with the modapi classes, this class, slf4j and the vanilla
 *       classes): stock-Forge behaviour of the three facades, then facade ↔ backend wiring against FAKE backends
 *       (pending replay at install, argument mapping, token discipline, argument validation).</li>
 *   <li>{@link #runServer} (server start, {@code -Dnestworld.autoPinTest=true} or {@code -Dnestworld.modapiFacadeTest
 *       =true}): the same facades against the REAL Core backends (session pin, report section collected by
 *       ReportSections, journal active() == ExternalJournal.active()).</li>
 * </ul>
 */
public final class ModApiFacadeStandaloneTests {
    private ModApiFacadeStandaloneTests() {}

    private static final List<String> out = new ArrayList<>();
    private static boolean ok = true;

    private static void check(boolean c, String what) {
        out.add((c ? "PASS " : "FAIL ") + what);
        ok &= c;
    }

    private static boolean throwsIae(Runnable r) {
        try { r.run(); return false; } catch (IllegalArgumentException e) { return true; }
    }

    // ------------------------------------------------------------------ standalone (stock Forge + fakes)

    static final class FakePins implements PinBackend {
        final Map<String, String> requests = new ConcurrentHashMap<>();
        @Override public boolean requestSessionPin(String ns, String reason) {
            if (ns == null || ns.isBlank()) return false;
            requests.putIfAbsent(ns, reason);
            return true;
        }
        @Override public boolean isPinned(String ns) { return requests.containsKey(ns); }
        @Override public String origins(String ns) { return requests.containsKey(ns) ? "session" : ""; }
        @Override public Map<String, String> sessionPins() { return Map.copyOf(requests); }
    }

    static final class FakeReports implements ReportBackend {
        final Map<String, Object[]> sections = new ConcurrentHashMap<>();
        @Override public void register(String id, int op, ReportSectionProvider p) { sections.put(id, new Object[] {op, p}); }
        @Override public void unregister(String id) { sections.remove(id); }
    }

    static final class FakeJournal implements JournalBackend {
        volatile boolean active;
        final List<Object[]> offers = new ArrayList<>();
        @Override public boolean active() { return active; }
        @Override public void offer(String s, String k, UUID p, String i, long r, long a, String d, long pos, String t, String det) {
            offers.add(new Object[] {s, k, p, i, r, a, d, pos, t, det});
        }
        @Override public long rejected() { return 7; }
    }

    public static void main(String[] args) {
        // stock Forge: nothing installed
        check(PinBackendRegistry.current() == null && DiagnosticsBackendRegistry.reports() == null, "no backend installed");
        check(NestWorldPins.requestSessionPin("mymod", "targetmod", "needs main"), "stock: requestSessionPin = true");
        check(NestWorldPins.state("targetmod") == PinState.SINGLE_THREADED_PLATFORM, "stock: state = SINGLE_THREADED_PLATFORM");
        check(NestWorldPins.ticksOnMain("targetmod") && !NestWorldPins.isPinned("targetmod"), "stock: ticksOnMain true, isPinned false");
        check(NestWorldPins.origins("targetmod").isEmpty() && NestWorldPins.sessionPins().isEmpty(), "stock: origins \"\", sessionPins empty");
        int[] calls = {0};
        String id = NestWorldReports.registerSection("mymod", "state", (s, a) -> { calls[0]++; return new net.minecraft.nbt.CompoundTag(); });
        check("report.mymod.state".equals(id) && !NestWorldReports.isAvailable() && calls[0] == 0, "stock: section accepted, never called, isAvailable false");
        check(!NestWorldJournal.active() && NestWorldJournal.rejected() == 0, "stock: journal inactive, rejected 0");
        NestWorldJournal.event("mymod", "MOVE").item("minecraft:stone").offer();              // must not throw
        check(true, "stock: offer is a no-op");
        check(throwsIae(() -> NestWorldPins.requestSessionPin(null, "x", "r")), "callerModId mandatory");
        check(throwsIae(() -> NestWorldPins.requestSessionPin("mymod", "x", " ")), "reason mandatory");
        check(throwsIae(() -> NestWorldReports.registerSection("Bad-Mod", "x", (s, a) -> null)), "section mod id validated");
        check(throwsIae(() -> NestWorldReports.registerSection("mymod", "x".repeat(40), (s, a) -> null)), "section name length validated");

        check(net.nestworld.modapi.NestWorldApiVersion.platform() == net.nestworld.modapi.NestWorldApiVersion.Platform.STOCK_FORGE
                && net.nestworld.modapi.NestWorldApiVersion.coreVersion().isEmpty()
                && !net.nestworld.modapi.NestWorldApiVersion.nestworldBacked(net.nestworld.modapi.NestWorldApiVersion.Feature.PINS)
                && "1.1.0".equals(net.nestworld.modapi.NestWorldApiVersion.API_VERSION), "stock: platform STOCK_FORGE, no feature backed, API 1.1.0");
        net.nestworld.modapi.PlatformRegistry.install("test-core", java.util.EnumSet.of(net.nestworld.modapi.NestWorldApiVersion.Feature.PINS));
        check(net.nestworld.modapi.NestWorldApiVersion.platform() == net.nestworld.modapi.NestWorldApiVersion.Platform.NESTWORLD
                && net.nestworld.modapi.NestWorldApiVersion.nestworldBacked(net.nestworld.modapi.NestWorldApiVersion.Feature.PINS)
                && !net.nestworld.modapi.NestWorldApiVersion.nestworldBacked(net.nestworld.modapi.NestWorldApiVersion.Feature.KEYED_DOMAINS)
                && "test-core".equals(net.nestworld.modapi.NestWorldApiVersion.coreVersion()), "platform registry: NESTWORLD, per-feature availability");
        // install fakes: queued work is replayed
        Object token = new Object();
        FakePins pins = new FakePins();
        PinBackendRegistry.install(token, pins);
        check("mymod: needs main".equals(pins.requests.get("targetmod")), "pin request made before install replayed with caller id");
        FakeReports reports = new FakeReports();
        FakeJournal journal = new FakeJournal();
        DiagnosticsBackendRegistry.install(token, reports, journal);
        check(reports.sections.containsKey("report.mymod.state") && (Integer) reports.sections.get("report.mymod.state")[0] == 2,
                "section registered before install replayed (op 2)");
        check(NestWorldPins.state("targetmod") == PinState.PINNED && NestWorldPins.isPinned("targetmod")
                && "session".equals(NestWorldPins.origins("targetmod")), "backend: state PINNED, origins session");
        check(NestWorldPins.state("other") == PinState.NOT_PINNED && !NestWorldPins.ticksOnMain("other"), "backend: unpinned = NOT_PINNED");
        NestWorldReports.registerSection("mymod", "deep", 4, (s, a) -> null);
        check((Integer) reports.sections.get("report.mymod.deep")[0] == 4, "explicit op level passed");
        NestWorldReports.unregisterSection("mymod", "deep");
        check(!reports.sections.containsKey("report.mymod.deep"), "unregister");
        check(!NestWorldJournal.active(), "journal inactive follows backend");
        journal.active = true;
        UUID u = UUID.randomUUID();
        NestWorldJournal.event("mymod", "MOVE").player(u).item("minecraft:stone").requested(64).accepted(60)
                .dim("minecraft:overworld").pos(new net.minecraft.core.BlockPos(1, 2, 3)).target("chest").detail("k=v").offer();
        Object[] o = journal.offers.get(0);
        check(NestWorldJournal.active() && o[0].equals("mymod") && o[1].equals("MOVE") && o[2].equals(u) && o[3].equals("minecraft:stone")
                && (long) o[4] == 64 && (long) o[5] == 60 && o[6].equals("minecraft:overworld")
                && (long) o[7] == new net.minecraft.core.BlockPos(1, 2, 3).asLong() && o[8].equals("chest") && o[9].equals("k=v"),
                "journal: builder maps every field to the backend call");
        NestWorldJournal.event("mymod", "BARE").offer();
        Object[] bare = journal.offers.get(1);
        check((long) bare[4] == Long.MIN_VALUE && (long) bare[5] == Long.MIN_VALUE && (long) bare[7] == Long.MIN_VALUE,
                "journal: unset amounts/pos = Long.MIN_VALUE (Core maps to NONE)");
        check(NestWorldJournal.rejected() == 7, "journal: rejected() from backend");
        PinBackendRegistry.uninstall(new Object());
        check(PinBackendRegistry.current() == pins, "uninstall with a foreign token ignored");
        PinBackendRegistry.uninstall(token);
        DiagnosticsBackendRegistry.uninstall(token);
        check(NestWorldPins.state("targetmod") == PinState.SINGLE_THREADED_PLATFORM && !NestWorldJournal.active(), "uninstall restores stock behaviour");
        out.forEach(System.out::println);
        System.out.println(ok ? "MODAPI FACADE TESTS: PASS" : "MODAPI FACADE TESTS: FAIL");
        System.exit(ok ? 0 : 1);
    }

}
