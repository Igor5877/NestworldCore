package net.nestworld.modapi.pins;

import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Mod pins — "tick this mod's entities and block entities on the MAIN thread" (docs/contracts/ModApiPins.md).
 * Status: INTERNAL-FIRST DRAFT (facade frozen only after a release gate); the Core feature behind it is
 * CORE-PINS-SESSION-001.
 *
 * <pre>
 * NestWorldPins
 * Responsibility:
 *   Let a mod request a SESSION pin (this JVM only, never written to a file) and ask whether a namespace runs on MAIN.
 * Does:
 *   - requestSessionPin(callerModId, namespace, reason): any namespace (a compat addon pins the mod it adapts); the
 *     caller id and the reason are mandatory, logged and shown in /nestworld pins next to the pin;
 *   - state / ticksOnMain / origins / sessionPins: read-only queries.
 * Does NOT:
 *   - unpin anything (no API; a session pin ends with the JVM; /nestworld unpinmod refuses session pins);
 *   - verify the caller id (it is self-declared: an audit trail, not a security boundary);
 *   - persist anything; change world/config pins.
 * Threading:
 *   every method: any thread, any time, non-blocking. A request made before the server has loaded its pins is queued
 *   by Core and applied when they load (effective from the next tick after that).
 * Visibility:
 *   a successful request is visible to isPinned/state immediately (queued requests count as pinned).
 * Failure:
 *   null/blank callerModId or reason -> IllegalArgumentException (programming error, thrown on every platform);
 *   invalid namespace -> false; a backend failure -> false and a WARN, never thrown.
 * Stock Forge (no backend):
 *   requestSessionPin -> true (the goal "ticks on MAIN" already holds: one thread ticks everything), nothing recorded;
 *   state -> SINGLE_THREADED_PLATFORM; ticksOnMain -> true; isPinned -> false (nothing is pinned); origins -> "";
 *   sessionPins -> empty. A caller that needs "my code runs on the server thread" uses ticksOnMain and is right on
 *   every platform.
 * </pre>
 */
public final class NestWorldPins {
    private static final Logger LOGGER = LoggerFactory.getLogger("NestWorld/ModApiPins");
    private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_]{1,63}");

    private static final int MAX_PENDING = 256;
    private static final java.util.concurrent.ConcurrentLinkedQueue<String[]> PENDING = new java.util.concurrent.ConcurrentLinkedQueue<>();

    private NestWorldPins() {}

    /** Registry install: replay requests made before the backend existed (mod construction order is not guaranteed). */
    static void replayPending(PinBackend b) {
        for (String[] r; (r = PENDING.poll()) != null; ) {
            try {
                b.requestSessionPin(r[0], r[1]);
            } catch (RuntimeException | LinkageError e) {
                LOGGER.warn("queued session pin for {} failed: {}", r[0], e.toString());
            }
        }
    }

    /**
     * Pin {@code namespace} to MAIN for this JVM. {@code callerModId} = your own mod id; {@code reason} = why (shown to
     * the server owner). Returns true when the namespace ticks (or, queued, will tick) on MAIN; false for an invalid
     * namespace or a backend failure.
     */
    public static boolean requestSessionPin(String callerModId, String namespace, String reason) {
        if (callerModId == null || !MOD_ID.matcher(callerModId).matches()) {
            throw new IllegalArgumentException("callerModId must be your mod id ([a-z][a-z0-9_]{1,63})");
        }
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason is mandatory");
        PinBackend b = PinBackendRegistry.current();
        if (b == null) {
            // stock Forge OR NestWorld Core not constructed yet: remember it; Core's install replays it (in order)
            if (PENDING.size() < MAX_PENDING) PENDING.add(new String[] {namespace, callerModId + ": " + reason.trim()});
            return true;                                             // single-threaded platform: already "on MAIN"
        }
        try {
            return b.requestSessionPin(namespace, callerModId + ": " + reason.trim());
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("session pin request by {} for {} failed: {}", callerModId, namespace, e.toString());
            return false;
        }
    }

    /** How {@code namespace} is executed right now. */
    public static PinState state(String namespace) {
        PinBackend b = PinBackendRegistry.current();
        if (b == null) return PinState.SINGLE_THREADED_PLATFORM;
        try {
            return b.isPinned(namespace) ? PinState.PINNED : PinState.NOT_PINNED;
        } catch (RuntimeException | LinkageError e) {
            return PinState.NOT_PINNED;
        }
    }

    /** True when every entity / block entity of {@code namespace} ticks on the server MAIN thread (true on stock Forge). */
    public static boolean ticksOnMain(String namespace) {
        return state(namespace) != PinState.NOT_PINNED;
    }

    /** True only when NestWorld Core has the namespace pinned (false on stock Forge, where nothing is pinned). */
    public static boolean isPinned(String namespace) {
        return state(namespace) == PinState.PINNED;
    }

    /** Pin origins ("world", "config", "session", combined with '+'); "" when not pinned, unknown yet, or stock Forge. */
    public static String origins(String namespace) {
        PinBackend b = PinBackendRegistry.current();
        if (b == null) return "";
        try {
            String o = b.origins(namespace);
            return o == null ? "" : o;
        } catch (RuntimeException | LinkageError e) {
            return "";
        }
    }

    /** Session pins requested in this JVM (namespace → "callerModId: reason"); empty on stock Forge. */
    public static Map<String, String> sessionPins() {
        PinBackend b = PinBackendRegistry.current();
        if (b == null) return Map.of();
        try {
            return Map.copyOf(b.sessionPins());
        } catch (RuntimeException | LinkageError e) {
            return Map.of();
        }
    }
}
