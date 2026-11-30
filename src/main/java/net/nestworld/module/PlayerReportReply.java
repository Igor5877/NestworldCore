package net.nestworld.module;

/** Answers one {@link PlayerReport}. Safe to call from any thread; calls after the player left are dropped. */
public interface PlayerReportReply {
    /** Sends the receipt shown to the player; {@code number} is empty when not accepted. At most 64 / 240 characters. */
    void receipt(boolean accepted, String number, String message);

    /** Sends a 64-hex attachment-upload token for this report; ignored when the client cannot take it. */
    void grant(String token);
}
