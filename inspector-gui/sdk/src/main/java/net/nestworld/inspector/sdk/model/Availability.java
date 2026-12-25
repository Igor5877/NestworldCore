package net.nestworld.inspector.sdk.model;

/**
 * Whether data could be obtained — independent of whether the data looks healthy ({@link Health}).
 * A GUI shows availability first: an UNAVAILABLE section is "not served", never "zero".
 */
public enum Availability {
    /** Requested, no answer yet. */
    LOADING,
    /** Fresh data from the source. */
    AVAILABLE,
    /** Data exists but is older than its freshness limit (kept for display, marked old). */
    STALE,
    /** The source does not serve this section (older server, feature not implemented, no Inspector on the server). */
    UNAVAILABLE,
    /** The section exists but is switched off (kill switch, config). */
    DISABLED,
    /** The server refused it for this user (permission / ownership). */
    DENIED,
    /** The request failed (see the error). */
    ERROR;

    /** True when a value is present and may be displayed. */
    public boolean hasValue() { return this == AVAILABLE || this == STALE; }
}
