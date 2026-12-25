package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;
import net.nestworld.inspector.sdk.commands.CommandForm;
import net.nestworld.inspector.sdk.commands.CommandTree;

/**
 * Command catalog from the synced command tree (vanilla, Forge, Core and mods) plus documentation metadata.
 * Validation and preview never run anything. Execution goes through the normal game path as the player.
 */
public final class CommandsApi {
    private final Inspector in;

    public CommandsApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<CommandTree>> getTree() { return in.request(new Request.Tree()); }

    /** Called again whenever a new tree arrives (revision bump). */
    public Subscription subscribeTree(Consumer<Result<CommandTree>> callback) { return in.subscribe(new Request.Tree(), callback); }

    /** @param locale uk_ua or en_us */
    public CompletableFuture<Result<List<CommandEntry>>> search(String text, String locale, int limit) {
        return in.request(new Request.CommandSearch(text, locale, limit));
    }

    /** @param input command line without the leading slash; cursor = caret position */
    public CompletableFuture<Result<List<Suggestion>>> getSuggestions(String input, int cursor) {
        return in.request(new Request.Suggestions(input, cursor));
    }

    public CompletableFuture<Result<CommandForm>> describeForm(List<String> tokens) { return in.request(new Request.Form(tokens)); }

    /** Syntax check + risk + confirmation token. Never runs the command. */
    public CompletableFuture<Result<ActionPreview>> preview(String commandLine) { return in.request(new Request.CommandPreview(commandLine)); }

    /** Runs as the player. The outcome is usually SENT_RESULT_UNKNOWN (the game reports the result in chat). */
    public CompletableFuture<Result<ActionResult>> execute(String commandLine, Confirmation confirmation) {
        return in.request(new Request.CommandRun(commandLine, confirmation));
    }
}
