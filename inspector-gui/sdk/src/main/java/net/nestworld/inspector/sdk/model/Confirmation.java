package net.nestworld.inspector.sdk.model;

/**
 * Explicit user confirmation for a dangerous action: the token from the preview.
 * {@link #none()} for READ / DIAGNOSTIC actions.
 */
public record Confirmation(String token) {
    public static Confirmation none() { return new Confirmation(null); }

    public static Confirmation of(ActionPreview preview) { return new Confirmation(preview.confirmationToken()); }

    public boolean present() { return token != null && !token.isEmpty(); }
}
