package net.nestworld.modapi.diagnostics;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Report sections — named, read-only diagnostic data attached to player bug reports and shown in the inspector
 * (docs/contracts/ReportSections.md, "Mod API facade"). Status: INTERNAL-FIRST DRAFT.
 *
 * <pre>
 * NestWorldReports
 * Responsibility:
 *   Register a provider under "report.&lt;yourmod&gt;.&lt;name&gt;" with the Core report collector.
 * Does:
 *   - register/unregister (replace on re-register); ids are namespaced by the caller's mod id;
 *   - a registration made before NestWorld Core is constructed is remembered and replayed at install.
 * Does NOT:
 *   - call the provider itself, cache results, or guarantee a provider is ever called (only when a report or an
 *     inspector view is requested).
 * Threading (Core collector, unchanged): providers are called on the server MAIN thread only, one at a time, in
 *   sorted id order, with a fresh args copy; register/unregister from any thread.
 * Budget (Core defaults): 50 ms per section (longer: result kept, "slowMs" added), 150 ms for all sections (the rest
 *   get {"error":"timeout"} without being called), 64 KiB JSON per section ({"error":"too_large"}); the report I/O
 *   thread waits at most 400 ms, then writes no file for the sections (missing = unknown, never "fine").
 * Failure: provider throws -> {"error":"exception","message":...} in that section only; others unaffected.
 * Visibility: report collection uses op level 4; the inspector shows a section to callers with op >= minOpLevel
 *   (default 2, the inspector's viewer level).
 * Delivery: best effort — a section may be missing from a report (timeout, server stopping).
 * Stock Forge (no backend): registration is accepted and the provider is never called; isAvailable() = false.
 * </pre>
 */
public final class NestWorldReports {
    /** Inspector viewer op level (Core: InspectorSections.OP_VIEW). */
    public static final int OP_VIEW = 2;
    private static final Pattern MOD = Pattern.compile("[a-z][a-z0-9_]{1,63}");
    private static final Pattern NAME = Pattern.compile("[a-z0-9_][a-z0-9_.-]{0,30}");
    private static final Map<String, Object[]> PENDING = new ConcurrentHashMap<>();

    private NestWorldReports() {}

    /** Register (or replace) section {@code report.<modId>.<name>} visible to op level {@value #OP_VIEW}. */
    public static String registerSection(String modId, String name, ReportSectionProvider provider) {
        return registerSection(modId, name, OP_VIEW, provider);
    }

    /**
     * Register (or replace) section {@code report.<modId>.<name>}. Returns the full id. {@code modId} = your mod id,
     * {@code name} = [a-z0-9_.-], max 31 characters. Throws IllegalArgumentException for bad ids or a null provider.
     */
    public static String registerSection(String modId, String name, int minOpLevel, ReportSectionProvider provider) {
        String id = fullId(modId, name);
        if (provider == null) throw new IllegalArgumentException("provider");
        int op = Math.max(OP_VIEW, minOpLevel);
        ReportBackend b = DiagnosticsBackendRegistry.reports();
        if (b == null) {
            PENDING.put(id, new Object[] {op, provider});           // stock Forge, or Core not constructed yet
        } else {
            b.register(id, op, provider);
        }
        return id;
    }

    public static void unregisterSection(String modId, String name) {
        String id = fullId(modId, name);
        PENDING.remove(id);
        ReportBackend b = DiagnosticsBackendRegistry.reports();
        if (b != null) b.unregister(id);
    }

    /** True when a NestWorld Core report collector is present (false on stock Forge). */
    public static boolean isAvailable() {
        return DiagnosticsBackendRegistry.reports() != null;
    }

    static String fullId(String modId, String name) {
        if (modId == null || !MOD.matcher(modId).matches()) throw new IllegalArgumentException("modId");
        if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("section name");
        String id = "report." + modId + "." + name;
        if (id.length() > 48) throw new IllegalArgumentException("section id longer than 48 characters: " + id);
        return id;
    }

    static void replayPending(ReportBackend b) {
        for (var e : PENDING.entrySet()) {
            if (PENDING.remove(e.getKey(), e.getValue())) {
                b.register(e.getKey(), (Integer) e.getValue()[0], (ReportSectionProvider) e.getValue()[1]);
            }
        }
    }
}
