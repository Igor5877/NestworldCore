package net.nestworld.compat.ae2.glue;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * AE2-DEGRADED-SELFPIN-001 (0.9.11): when the compatibility manifest is NOT ELIGIBLE the addon runs DEGRADED and its
 * contract is "keep pins" — this class enforces that contract itself: at server start (after Core has loaded the pin
 * files, before the first tick) it pins every loaded AE2-ecosystem namespace (the same set {@code /nwcompatae2 status}
 * lists, minus the addon) to MAIN for THIS run only. Eligible manifest: nothing happens.
 * {@code -Dnestworld.compatAe2.degradedSelfPin=false} restores the old behaviour (negative control / emergencies).
 *
 * <p>Pin path, first that exists on the running Core:
 * <ol>
 *   <li>{@code session}: {@code net.nestworld.api.NestworldApi.pinModForSession(String, String)} (session-only by contract);</li>
 *   <li>{@code legacy-nonpersisted}: add the namespace to {@code NestworldPins.pinnedMods} (the in-memory set that
 *       {@code /nestworld pinmod} uses) without calling its save; at server stop any of these namespaces that a later
 *       Core save wrote into the pinned-mods file is removed again through {@code unpinMod} (which rewrites the file);</li>
 *   <li>{@code legacy-persisted}: {@code NestworldPins.pinMod(String)} (persists; removed again at server stop the same way).</li>
 * </ol>
 */
public final class DegradedSelfPin {
    private DegradedSelfPin() {}

    public static final boolean ENABLED = !"false".equals(System.getProperty("nestworld.compatAe2.degradedSelfPin"));
    static final String SELF = "nestworld_compat_ae2";

    /** Namespaces this addon pinned for the run (empty when not active). */
    public static volatile List<String> pinned = List.of();
    /** "session" | "legacy-nonpersisted" | "legacy-persisted" | null (not active). */
    public static volatile String api;
    public static volatile boolean persisted;
    /** The start-up WARN line (also shown by /nwcompatae2 status). */
    public static volatile String logLine;
    /** Namespaces already pinned by the world / admin before this addon ran (left alone at stop). */
    private static volatile Set<String> preexisting = Set.of();
    /** Core's pin registry of this run, kept for the stop-time cleanup (Core may drop its region system first). */
    private static volatile Object runPins;

    public static boolean active() {
        return !pinned.isEmpty();
    }

    /** ServerStartedEvent (Core's ServerStartingEvent has loaded the pin files; no tick has run yet). */
    public static void onServerStarted() {
        if (!ENABLED || Ae2Compat.manifestEligible || !Ae2CompatMixinPlugin.isActive()) return;
        try {
            List<String> want = new ArrayList<>();
            for (String m : CompatStatus.ecosystemModIds()) if (!m.equals(SELF)) want.add(m);
            if (!want.contains("ae2")) want.add(0, "ae2");
            Object pins = pins();
            runPins = pins;
            List<String> before = pins == null ? List.of() : modList(pins);
            preexisting = Set.copyOf(before);
            List<String> done = new ArrayList<>();
            String path = null;
            MethodHandle session = sessionApi();
            for (String ns : want) {
                if (session != null) {
                    if ((boolean) session.invokeExact(ns, "nestworld-compat-ae2: manifest not eligible (DEGRADED, keep pins)")) done.add(ns);
                    else if (before.contains(ns)) done.add(ns);
                    path = "session";
                } else if (pins != null && legacyAddInMemory(pins, ns)) {
                    done.add(ns);
                    path = path == null || path.equals("legacy-nonpersisted") ? "legacy-nonpersisted" : path;
                } else if (pins != null) {
                    pins.getClass().getMethod("pinMod", String.class).invoke(pins, ns);
                    done.add(ns);
                    path = "legacy-persisted";
                    persisted = true;
                }
            }
            api = path;
            pinned = List.copyOf(done);
            logLine = "[nestworld-compat-ae2] manifest not eligible (" + Ae2Compat.manifestProblems.size() + " problem(s)): AE2 ecosystem "
                    + "pinned to the main thread for this run: " + done + "; fix the mod versions or update the addon registry to lift this "
                    + "(pin path: " + path + (persisted ? ", PERSISTED to the pinned-mods file, removed again at stop)" : ", not persisted)");
            Ae2Compat.LOG.warn(logLine);
        } catch (Throwable t) {
            Ae2Compat.LOG.error("[nestworld-compat-ae2] manifest not eligible, but the AE2 self-pin failed: keep pins by hand "
                    + "(/nestworld pinmod ae2)", t);
        }
    }

    /** ServerStoppingEvent: make sure none of the session namespaces is left in the world's pinned-mods file. */
    public static void onServerStopping() {
        if (!active() || "session".equals(api)) return;
        try {
            Object pins = runPins != null ? runPins : pins();
            if (pins == null) return;
            Path file = modFile(pins);
            List<String> inFile = new ArrayList<>();
            if (file != null && Files.isRegularFile(file)) {
                for (String l : Files.readAllLines(file)) {
                    String t = l.trim();
                    if (!t.isEmpty() && !t.startsWith("#")) inFile.add(t);
                }
            }
            List<String> removed = new ArrayList<>();
            for (String ns : pinned) {
                if (preexisting.contains(ns) || !inFile.contains(ns)) continue;
                pins.getClass().getMethod("unpinMod", String.class).invoke(pins, ns);   // rewrites the file without it
                removed.add(ns);
            }
            if (!removed.isEmpty()) {
                Ae2Compat.LOG.warn("[nestworld-compat-ae2] removed the run-only AE2 self-pins {} from the pinned-mods file", removed);
            }
        } catch (Throwable t) {
            Ae2Compat.LOG.warn("[nestworld-compat-ae2] could not verify the pinned-mods file at stop: {}", t.toString());
        }
    }

    // ------------------------------------------------------------------ Core bindings (reflective, optional)

    private static MethodHandle sessionApi() {
        if (Boolean.getBoolean("nestworld.compatAe2.selfPinLegacyOnly")) return null;   // test switch for the fallback path
        try {
            Class<?> c = Class.forName("net.nestworld.api.NestworldApi", true, DegradedSelfPin.class.getClassLoader());
            return MethodHandles.publicLookup().findStatic(c, "pinModForSession",
                    MethodType.methodType(boolean.class, String.class, String.class));
        } catch (Throwable absent) {
            return null;
        }
    }

    static Object pins() {
        try {
            ClassLoader cl = DegradedSelfPin.class.getClassLoader();
            Class<?> sys = Class.forName("net.nestworld.region.NestworldRegionSystem", true, cl);
            Object inst = sys.getMethod("get").invoke(null);
            return inst == null ? null : sys.getMethod("getPins").invoke(inst);
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> modList(Object pins) {
        try {
            return (List<String>) pins.getClass().getMethod("modList").invoke(pins);
        } catch (Throwable t) {
            return List.of();
        }
    }

    /** NestworldPins.pinnedMods.add(ns) without saveMods(); false when the field is not there. */
    @SuppressWarnings("unchecked")
    private static boolean legacyAddInMemory(Object pins, String ns) {
        try {
            Field f = pins.getClass().getDeclaredField("pinnedMods");
            f.setAccessible(true);
            Object set = f.get(pins);
            if (!(set instanceof Set)) return false;
            ((Set<String>) set).add(ns);          // Core's VersionedKeySet bumps the BE-policy version on add
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Path modFile(Object pins) {
        try {
            Field f = pins.getClass().getDeclaredField("modFile");
            f.setAccessible(true);
            return (Path) f.get(pins);
        } catch (Throwable t) {
            return null;
        }
    }

    /** True when the namespace is currently pinned (any path). */
    static boolean isPinned(String ns) {
        Object pins = pins();
        return pins != null && modList(pins).contains(ns);
    }

}
