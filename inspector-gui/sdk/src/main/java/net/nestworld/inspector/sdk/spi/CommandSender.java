package net.nestworld.inspector.sdk.spi;

/**
 * Sends a command line as the current player through the normal game path (client mod: the client's chat-command
 * sending, which also handles signing). Never via the console, never with elevated rights.
 */
public interface CommandSender {
    /** @param commandLine without the leading slash; @return false when it could not be sent (not in a game) */
    boolean sendAsPlayer(String commandLine);
}
