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
 * AE2-MAINTHREAD-SELFPIN-001 (0.9.13; was AE2-DEGRADED-SELFPIN-001 in 0.9.11): the addon keeps the AE2 ecosystem pinned
 * to the main thread for THIS run whenever nothing else does — at server start (after Core has loaded the pin files,
 * before the first tick) it session-pins every loaded AE2-ecosystem namespace (the set {@code /nwcompatae2 status}
 * lists, minus the addon) that is not already pinned by the world file or config/nestworld.
 *
 * <p>Criterion (AE2-COMPAT-DEVMODS-001 finding): AE2 block entities ticking off MAIN by being UNPINNED is never a
 * supported mode — with the kernel NORMAL or DEGRADED, manifest eligible or not, unpinned AE2 has unserialised
 * NetworkStorage access and deferred block callbacks (formation plane REJECTED, items stored instead of placed). The
 * addon's parallel mode (grid worker, model A) does not need unpinning: Core diverts the CLAIMED host tickers to the
 * AE2 domain in the main BE loop before the pin decision ({@code ExecutionDomains.keepOnMain}), and every model A rig
 * run had ae2 and its ecosystem pinned by the world file; the pins keep the unclaimed (model B / refused) grids on MAIN.
 * So the self-pin applies in every configuration; only the reason differs:
 * <ul>
 *   <li>{@link Reason#DEGRADED}: manifest not eligible (DEGRADED, keep pins) — WARN;</li>
 *   <li>{@link Reason#NO_PARALLEL_MODE}: manifest eligible, grid worker off — INFO;</li>
 *   <li>{@link Reason#GRID_WORKER_FALLBACK}: grid worker on — the pins are its fallback for unclaimed grids — INFO.</li>
 * </ul>
 * Not DEGRADED and {@code ae2} itself already pinned by the server's world/config pins (e.g. the owner's main server), that pin set
 * is the server's deliberate policy: the addon pins NOTHING (not even unpinned ecosystem namespaces), one INFO line, no
 * WARN — the server behaves exactly as with 0.9.12. Otherwise (and always when DEGRADED, as in 0.9.11) every ecosystem
 * namespace not yet pinned is session-pinned.
 *
 * <p>0.10.8: a world pin of {@code ae2} that Core's AUTO-PIN made (Core has a recorded pin reason for {@code mod:ae2}) is
 * not a policy. The addon then session-pins the rest of the ecosystem as if ae2 were not pinned. Without this an island
 * whose error counter re-pins ae2 at every start ran ae2 on the main thread and 19 ecosystem mods on region threads.
 *
 * <p>Kill switches: {@code -Dnestworld.compatAe2.degradedSelfPin=false} disables the DEGRADED case only (0.9.11 switch);
 * {@code -Dnestworld.compatAe2.mainThreadSelfPin=false} disables all cases — FOR EXPERIMENTS ONLY: unpinned AE2
 * without the grid worker is known-broken (formation plane, unserialised storage access).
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
public final class MainThreadSelfPin {
    private MainThreadSelfPin() {}

    /** Master switch (all cases). */
    public static final boolean ENABLED = !"false".equals(System.getProperty("nestworld.compatAe2.mainThreadSelfPin"));
    /** 0.9.11 switch: the DEGRADED case only. */
    public static final boolean DEGRADED_ENABLED = !"false".equals(System.getProperty("nestworld.compatAe2.degradedSelfPin"));
    static final String SELF = "nestworld_compat_ae2";

    public enum Reason {
        DEGRADED("manifest not eligible (DEGRADED, keep pins)"),
        NO_PARALLEL_MODE("parallel AE2 mode (grid worker) is not enabled: AE2 runs on the main thread"),
        GRID_WORKER_FALLBACK("grid worker on: AE2 stays pinned, the worker takes the grids it owns off the main thread, "
                + "the others stay on the main thread");
        public final String text;
        Reason(String text) { this.text = text; }
    }

    /** Why the self-pin decision applied (null: not evaluated / addon inactive / switched off). */
    public static volatile Reason reason;
    /** Namespaces this addon pinned for the run (empty when nothing had to be pinned). */
    public static volatile List<String> pinned = List.of();
    /** Ecosystem namespaces that were already pinned by world/config/other session pins when the addon ran. */
    public static volatile List<String> alreadyPinned = List.of();
    /** "session" | "legacy-nonpersisted" | "legacy-persisted" | null (nothing pinned). */
    public static volatile String api;
    public static volatile boolean persisted;
    /** The start-up line (also shown by /nwcompatae2 status). */
    public static volatile String logLine;
    /** Namespaces already pinned by the world / admin before this addon ran (left alone at stop). */
    private static volatile Set<String> preexisting = Set.of();
    /** Core's pin registry of this run, kept for the stop-time cleanup (Core may drop its region system first). */
    private static volatile Object runPins;

    /** 0.10.8: ae2's world pin came from Core's auto-pin, and the addon pinned the rest of the ecosystem next to it. */
    public static volatile boolean autoPinCompleted;

    /** True when Core recorded an auto-pin reason for this mod pin. Core records reasons only for auto-pins; a pin made
     *  with /nestworld pinmod has none. A world pin of ae2 with a reason is therefore not the admin's policy: Core pinned
     *  ae2 alone after an error, which leaves every other ecosystem mod on region threads next to a main-thread AE2. */
    private static boolean autoPinReason(Object pins, String ns) {
        if (pins == null) return false;
        try {
            return pins.getClass().getMethod("getPinReason", String.class, String.class).invoke(pins, "mod", ns) != null;
        } catch (Throwable t) {
            return false; // older Core without pin reasons: keep the 0.9.13 behaviour
        }
    }

    public static boolean active() {
        return !pinned.isEmpty();
    }

    /** Which switch, if any, disables the self-pin for the current manifest state (for status / netdiag). */
    public static String disabledBy() {
        if (!ENABLED) return "-Dnestworld.compatAe2.mainThreadSelfPin=false";
        if (!Ae2Compat.manifestEligible && !DEGRADED_ENABLED) return "-Dnestworld.compatAe2.degradedSelfPin=false";
        return null;
    }

    /** ServerStartedEvent (Core's ServerStartingEvent has loaded the pin files; no tick has run yet). */
    public static void onServerStarted() {
        if (!Ae2CompatMixinPlugin.isActive()) return;
        String off = disabledBy();
        if (off != null) {
            logLine = "[nestworld-compat-ae2] AE2 self-pin DISABLED (" + off + "): AE2 is NOT kept on the main thread by the addon"
                    + " — for experiments only, unpinned AE2 without the grid worker is known-broken";
            Ae2Compat.LOG.warn(logLine);
            return;
        }
        Reason why = !Ae2Compat.manifestEligible ? Reason.DEGRADED : GridWorker.ENABLED ? Reason.GRID_WORKER_FALLBACK : Reason.NO_PARALLEL_MODE;
        reason = why;
        try {
            List<String> want = new ArrayList<>();
            for (String m : CompatStatus.ecosystemModIds()) if (!m.equals(SELF)) want.add(m);
            if (!want.contains("ae2")) want.add(0, "ae2");
            Object pins = pins();
            runPins = pins;
            List<String> before = pins == null ? List.of() : modList(pins);
            preexisting = Set.copyOf(before);
            List<String> had = new ArrayList<>(), done = new ArrayList<>();
            boolean autoPinned = before.contains("ae2") && autoPinReason(pins, "ae2");
            if (autoPinned) autoPinCompleted = true;
            if (why != Reason.DEGRADED && before.contains("ae2") && !autoPinned) {
                // the server already keeps AE2 itself on MAIN by its own world/config pins (e.g. the owner's main server):
                // its pin set is a deliberate policy — add nothing, change nothing, no WARN
                List<String> notPinned = new ArrayList<>();
                for (String ns : want) if (before.contains(ns)) had.add(ns); else notPinned.add(ns);
                alreadyPinned = List.copyOf(had);
                logLine = "[nestworld-compat-ae2] ae2 is already pinned to the main thread by this server's world/config pins ("
                        + had.size() + " ecosystem namespace(s) pinned); the addon pinned nothing and leaves the server's pin set as it is"
                        + (notPinned.isEmpty() ? "" : " (not pinned by the server: " + notPinned + ")") + " (" + why.text + ")";
                Ae2Compat.LOG.info(logLine);
                return;
            }
            String path = null;
            MethodHandle session = sessionApi();
            String why2 = "nestworld-compat-ae2: " + why.text;
            for (String ns : want) {
                if (before.contains(ns)) { had.add(ns); continue; }   // world/config pin: Core no-op, nothing to do
                if (session != null) {
                    if ((boolean) session.invokeExact(ns, why2)) done.add(ns);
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
            alreadyPinned = List.copyOf(had);
            if (done.isEmpty()) {
                logLine = "[nestworld-compat-ae2] AE2 ecosystem already pinned to the main thread (" + had.size()
                        + " namespace(s) by world/config pins); the addon pinned nothing (" + why.text + ")";
                Ae2Compat.LOG.info(logLine);
                return;
            }
            String tail = (had.isEmpty() ? "" : "; already pinned before: " + had)
                    + (autoPinned ? "; ae2 itself was pinned by Core's auto-pin (error counter), not by the admin, so the rest of"
                            + " the ecosystem is pinned with it" : "") + " (pin path: " + path
                    + (persisted ? ", PERSISTED to the pinned-mods file, removed again at stop)" : ", not persisted)");
            if (why == Reason.DEGRADED) {
                logLine = "[nestworld-compat-ae2] manifest not eligible (" + Ae2Compat.manifestProblems.size() + " problem(s)): AE2 ecosystem "
                        + "pinned to the main thread for this run: " + done + "; fix the mod versions or update the addon registry to lift "
                        + "DEGRADED" + tail;
                Ae2Compat.LOG.warn(logLine);
            } else {
                logLine = "[nestworld-compat-ae2] " + why.text + "; AE2 ecosystem pinned to the main thread for this run: " + done + tail;
                Ae2Compat.LOG.info(logLine);
            }
        } catch (Throwable t) {
            Ae2Compat.LOG.error("[nestworld-compat-ae2] the AE2 self-pin failed (" + why.text + "): keep pins by hand "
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
            Class<?> c = Class.forName("net.nestworld.api.NestworldApi", true, MainThreadSelfPin.class.getClassLoader());
            return MethodHandles.publicLookup().findStatic(c, "pinModForSession",
                    MethodType.methodType(boolean.class, String.class, String.class));
        } catch (Throwable absent) {
            return null;
        }
    }

    static Object pins() {
        try {
            ClassLoader cl = MainThreadSelfPin.class.getClassLoader();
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
