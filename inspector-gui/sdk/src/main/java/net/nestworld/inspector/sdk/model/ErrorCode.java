package net.nestworld.inspector.sdk.model;

/** Structured error codes. Server protocol error strings are mapped onto these; the original is kept in the detail. */
public enum ErrorCode {
    /** The user lacks the server-side permission (or ownership) for this data or action. */
    PERMISSION,
    /** The server's rate limit refused the request; retry later. */
    RATE_LIMITED,
    /** The source does not serve this section or operation. */
    NOT_SUPPORTED,
    /** No connection to a server with the Inspector (or the provider is closed). */
    DISCONNECTED,
    /** No answer within the timeout; the outcome on the server is UNKNOWN for writes. */
    TIMEOUT,
    /** Cancelled by the caller. */
    CANCELLED,
    /** The session changed (logout, other server/world, permissions) before the answer arrived; the answer was dropped. */
    STALE_SESSION,
    /** The request was invalid (bad parameter, out of range, unknown id). */
    INVALID_ARGUMENT,
    /** The thing asked for does not exist. */
    NOT_FOUND,
    /** Optimistic concurrency: the revision is stale; re-read and retry. */
    CONFLICT,
    /** Another operation is in flight for this session or these keys. */
    BUSY,
    /** A dangerous action needs a confirmation (see the preview). */
    CONFIRMATION_REQUIRED,
    /** The protocol versions do not overlap. */
    INCOMPATIBLE,
    /** The answer could not be decoded. */
    MALFORMED,
    /** The server reported an internal failure. */
    SERVER_ERROR,
    /** Injected by the DemoProvider failure injection. */
    INJECTED_FAILURE
}
