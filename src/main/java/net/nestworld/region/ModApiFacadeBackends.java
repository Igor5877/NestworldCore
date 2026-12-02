package net.nestworld.region;

import java.util.Map;
import java.util.UUID;
import net.nestworld.modapi.diagnostics.DiagnosticsBackendRegistry;
import net.nestworld.modapi.diagnostics.JournalBackend;
import net.nestworld.modapi.diagnostics.ReportBackend;
import net.nestworld.modapi.diagnostics.ReportSectionProvider;
import net.nestworld.modapi.pins.PinBackend;
import net.nestworld.modapi.pins.PinBackendRegistry;

/**
 * MODAPI-FACADES-001: Core implementations behind the modapi facades {@code NestWorldPins}, {@code NestWorldReports}
 * and {@code NestWorldJournal}. Thin adapters over the existing Core features, which stay where they are (and keep
 * their public Core entry points for the reflective callers that exist today): {@code NestworldApi.pinModForSession /
 * isModPinned / sessionPinnedMods} (CORE-PINS-SESSION-001), {@code InspectorSections} (REPORT-SECTIONS-001),
 * {@code ExternalJournal} (ITEM-JOURNAL-001 "External events").
 *
 * <p>Lifecycle: installed once per JVM from {@link NestworldMod}'s constructor, right after the PKG-002 ABI gate (all
 * three Core features are JVM-wide and may be used before any server exists); never uninstalled. The registries replay
 * pin requests / section registrations made before this install.
 */
final class ModApiFacadeBackends {
    private ModApiFacadeBackends() {}

    private static final Object TOKEN = new Object();

    static void install() {
        java.util.EnumSet<net.nestworld.modapi.NestWorldApiVersion.Feature> f = java.util.EnumSet.allOf(net.nestworld.modapi.NestWorldApiVersion.Feature.class);
        if (!ExecutionDomains.ENABLED) {
            f.remove(net.nestworld.modapi.NestWorldApiVersion.Feature.EXECUTION_DOMAINS);
        }
        if (!ExecutionDomains.KEYED_ENABLED) f.remove(net.nestworld.modapi.NestWorldApiVersion.Feature.KEYED_DOMAINS);
        String core;
        try {
            core = net.minecraftforge.versions.forge.ForgeVersion.getVersion();
        } catch (Throwable t) {
            core = "unknown";
        }
        net.nestworld.modapi.PlatformRegistry.install(core, f);   // NestWorldApiVersion.platform() = NESTWORLD from here on
        PinBackendRegistry.install(TOKEN, new Pins());
        DiagnosticsBackendRegistry.install(TOKEN, new Reports(), new Journal());
        if (System.getenv("NESTWORLD_AUTOPIN_TEST") != null || Boolean.getBoolean("nestworld.autoPinTest")
                || Boolean.getBoolean("nestworld.modapiFacadeTest")) {
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(net.minecraftforge.eventbus.api.EventPriority.LOWEST, false,
                    net.minecraftforge.event.server.ServerStartedEvent.class, e -> ModApiFacadeTests.runServer(e.getServer()));
        }
    }

    static final class Pins implements PinBackend {
        @Override public boolean requestSessionPin(String namespace, String reason) {
            return NestworldPins.requestSessionModPin(namespace, reason);
        }
        @Override public boolean isPinned(String namespace) {
            return NestworldPins.isModPinnedAnyOrigin(namespace);
        }
        @Override public String origins(String namespace) {
            if (namespace == null) return "";
            if (NestworldRegionSystem.isInitialised()) return NestworldRegionSystem.get().getPins().modPinOrigins(namespace);
            return NestworldPins.sessionModPins().containsKey(namespace.trim()) ? "session" : "";   // before the pins load
        }
        @Override public Map<String, String> sessionPins() {
            return NestworldPins.sessionModPins();
        }
    }

    static final class Reports implements ReportBackend {
        @Override public void register(String fullId, int minOpLevel, ReportSectionProvider provider) {
            net.nestworld.inspect.InspectorSections.register(fullId, minOpLevel, provider::provide);
        }
        @Override public void unregister(String fullId) {
            net.nestworld.inspect.InspectorSections.unregister(fullId);
        }
    }

    static final class Journal implements JournalBackend {
        @Override public boolean active() {
            return net.nestworld.diagnostics.journal.ExternalJournal.active();
        }
        @Override public void offer(String source, String kind, UUID player, String item, long requested, long accepted,
                String dim, long posAsLong, String target, String detail) {
            net.nestworld.diagnostics.journal.ExternalJournal.offer(source, kind, player, item, requested, accepted, dim,
                    posAsLong, target, detail);
        }
        @Override public long rejected() {
            return net.nestworld.diagnostics.journal.ExternalJournal.rejected();
        }
    }
}
