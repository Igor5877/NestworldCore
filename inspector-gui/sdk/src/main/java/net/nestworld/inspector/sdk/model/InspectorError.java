package net.nestworld.inspector.sdk.model;

import java.util.Map;

/**
 * A structured error.
 *
 * @param code      machine-readable category
 * @param message   short English text for logs (a GUI translates {@link #code()} instead of showing this)
 * @param detail    extra facts (e.g. {@code need}, {@code have}, server error string under {@code serverError}); never secrets
 * @param retryable true when the same request may succeed later without a change by the user
 */
public record InspectorError(ErrorCode code, String message, Map<String, String> detail, boolean retryable) {
    public InspectorError {
        detail = detail == null ? Map.of() : Map.copyOf(detail);
        message = message == null ? "" : message;
    }

    public static InspectorError of(ErrorCode code, String message) {
        return new InspectorError(code, message, Map.of(), code == ErrorCode.RATE_LIMITED || code == ErrorCode.TIMEOUT
                || code == ErrorCode.BUSY || code == ErrorCode.DISCONNECTED);
    }

    public static InspectorError of(ErrorCode code, String message, Map<String, String> detail) {
        return new InspectorError(code, message, detail, code == ErrorCode.RATE_LIMITED || code == ErrorCode.TIMEOUT
                || code == ErrorCode.BUSY || code == ErrorCode.DISCONNECTED);
    }
}
