package net.nestworld.inspector.sdk.spi;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.nestworld.inspector.sdk.model.Suggestion;

/**
 * INS-021: completions exactly as the game's chat produces them — the client's own command dispatcher, which asks the
 * SERVER for arguments with {@code minecraft:ask_server} suggestions through the standard suggestions packet, as the
 * current player with the player's rights. Nothing is executed. The client mod implements it; tools may not have one.
 */
public interface SuggestionSource {
    /** @param input command line without the leading slash; cursor = caret position in {@code input} */
    CompletableFuture<List<Suggestion>> suggest(String input, int cursor);
}
