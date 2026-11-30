package net.nestworld.module;

/**
 * Receives player reports on the server thread. It must return quickly: slow work (snapshots, files)
 * belongs on the module's own worker. An exception fails the module; the player then gets a refusal.
 */
@FunctionalInterface
public interface PlayerReportSink {
    void receive(PlayerReport report, PlayerReportReply reply);
}
