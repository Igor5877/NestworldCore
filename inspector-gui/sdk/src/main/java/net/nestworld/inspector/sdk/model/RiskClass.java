package net.nestworld.inspector.sdk.model;

/**
 * Risk of an action or command (INS-007). UNKNOWN (third-party / undocumented) always requires review and an explicit
 * user action; declarations can never lower the server's permission check.
 */
public enum RiskClass {
    READ, DIAGNOSTIC, MODIFY, DISRUPTIVE, DESTRUCTIVE, DEVELOPER, UNKNOWN;

    /** True when the SDK requires a confirmation token before executing. */
    public boolean needsConfirmation() { return this != READ && this != DIAGNOSTIC; }
}
