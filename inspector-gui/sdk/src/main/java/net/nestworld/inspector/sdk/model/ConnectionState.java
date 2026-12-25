package net.nestworld.inspector.sdk.model;

/**
 * Session state of a provider.
 *
 * @param status  see {@link Status}
 * @param epoch   bumps on every session change (logout, server/world change, permission change); results produced in
 *                an older epoch are dropped by the SDK
 * @param server  opaque server identity of this session ("" when none)
 * @param world   current dimension/world id ("" unknown)
 */
public record ConnectionState(Status status, long epoch, String server, String world, String detail) {
    public enum Status {
        /** Not in a game / provider closed. */
        DISCONNECTED,
        /** Joined a server, waiting for the Inspector handshake. */
        CONNECTING,
        /** Server has no Inspector (plain Forge/vanilla); only client-side data (command tree) is available. */
        NO_INSPECTOR,
        /** Inspector session established. */
        READY,
        /** Server refused the view permission (player profile only). */
        DENIED,
        /** Protocol versions do not overlap. */
        INCOMPATIBLE
    }
}
