package net.nestworld.inspector.sdk.model;

/** Assessment of a value against its norm. UNKNOWN when there is no measurement or no justified norm. */
public enum Health {
    NORMAL, WARNING, CRITICAL, UNKNOWN;

    /** The worse of two assessments (UNKNOWN only when both are UNKNOWN). */
    public Health worst(Health other) {
        if (other == null || other == UNKNOWN) return this;
        if (this == UNKNOWN) return other;
        return ordinal() >= other.ordinal() ? this : other;
    }
}
