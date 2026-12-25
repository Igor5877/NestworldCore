package net.nestworld.inspector.sdk.model;

/**
 * Outcome of an executed action. {@code outcome} separates "sent", "confirmed" and "finished" (INS-021).
 *
 * @param requestId idempotency id (a retry with the same id is not applied twice)
 * @param reason    server reason code (e.g. ok, already_pinned)
 * @param oldState  state before, when the server reports it
 * @param newState  state after, when the server reports it
 */
public record ActionResult(String actionId, String requestId, Outcome outcome, boolean ok, String reason, String oldState,
                           String newState, boolean duplicate) {
    public enum Outcome {
        /** Handed to the transport; the result is UNKNOWN (no acknowledgement exists for this kind). */
        SENT_RESULT_UNKNOWN,
        /** The server confirmed the result. */
        CONFIRMED,
        /** A long operation finished. */
        FINISHED,
        /** Refused (see reason). */
        REFUSED
    }
}
