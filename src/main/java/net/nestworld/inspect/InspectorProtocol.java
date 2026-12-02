package net.nestworld.inspect;

/**
 * NestWorld Inspector wire protocol constants (docs/contracts/InspectorProtocol.md). The Core serves, the client-only
 * mod {@code nestworld_inspector} renders. Shared facts both sides must agree on live here and are duplicated in the
 * client mod's {@code net.nestworld.inspector.net.Wire} (no compile dependency between the two); the golden vectors in
 * {@link InspectorTests} and in the client tests pin the byte format.
 *
 * <p>Versioning: the Forge channel version {@link #CHANNEL_VERSION} is a FRAMING version and is accepted for any value
 * (and for "absent"/vanilla) on both sides, so a version change can never disconnect anybody. Compatibility is
 * negotiated in-band: the client's {@code hello} carries {@code [minProtocol, protocol]}, the server answers with the
 * highest common protocol or {@code incompatible}. Every message additionally has a schema version; readers skip
 * unknown NBT keys and tolerate missing ones.
 */
public final class InspectorProtocol {
    private InspectorProtocol() {}

    public static final String CHANNEL_NAMESPACE = "nestworld", CHANNEL_PATH = "inspect";
    /** Forge channel (framing) version string; accepted for any value on both sides. */
    public static final String CHANNEL_VERSION = "1";
    /** Byte 0 of every frame. */
    public static final int FRAME_VERSION = 1;
    /** In-band protocol range this Core speaks. */
    public static final int PROTOCOL_MIN = 1, PROTOCOL = 1;

    /** Op levels (owner decision 2026-11-30): view = 2, change settings = 4. */
    public static final int OP_VIEW = 2, OP_CHANGE = 4;

    // ---- message types (C2S)
    public static final String C_HELLO = "hello", C_SUBSCRIBE = "sub", C_UNSUBSCRIBE = "unsub", C_GET = "get",
            C_PIN_SESSION = "pinSession";
    // ---- message types (S2C)
    public static final String S_WELCOME = "welcome", S_DATA = "data", S_ERROR = "error", S_RESULT = "result",
            S_ALERT = "alert";

    // ---- topics (push, subscribe) and requests (get, on demand)
    public static final String T_OVERVIEW = "overview", T_REGIONS = "regions";
    public static final String Q_HISTORY = "history", Q_MODS = "mods", Q_PINS = "pins", Q_DOMAINS = "domains",
            Q_SPIKES = "spikes", Q_ADDONS = "addons", Q_NEAR = "near", Q_ALERTS = "alerts";

    /** Schema version of each S2C payload kind (bumped when a field changes meaning; additions need no bump). */
    public static final int SCHEMA = 1;

    // ---- limits
    /** C2S frame cap (vanilla allows 32767 for a serverbound custom payload). */
    public static final int MAX_C2S_BYTES = 8 * 1024;
    /** S2C frame cap after optional gzip (vanilla allows 1 MiB for a clientbound custom payload). */
    public static final int MAX_S2C_BYTES = 512 * 1024;
    /** NBT accounting limit when reading a C2S body (bytes of NBT in memory). */
    public static final long MAX_C2S_NBT = 64 * 1024;
    /** NBT accounting limit when reading an S2C body on the client. */
    public static final long MAX_S2C_NBT = 8L * 1024 * 1024;
    /** Frames with an uncompressed body above this are gzip-compressed. */
    public static final int GZIP_ABOVE = 8 * 1024;
    /** Type strings are at most this long. */
    public static final int MAX_TYPE_LEN = 32;

    /** Requests per player: bucket size and refill per second; writes: bucket size and refill period. */
    public static final int REQ_BURST = 20, REQ_PER_SECOND = 10, WRITE_BURST = 2, WRITE_EVERY_MS = 2000;
    /** Most topics one player may subscribe to, and the smallest push period. */
    public static final int MAX_SUBSCRIPTIONS = 8, MIN_PERIOD_MS = 1000;
}
