package net.nestworld.inspector.sdk.spi;

import java.util.function.Consumer;
import net.nestworld.inspector.sdk.commands.CommandTree;

/**
 * Where the NetworkProvider gets the command tree the game synced (client mod: the client's own dispatcher after the
 * vanilla commands packet; tools: a captured packet). The source bumps the revision on every new tree.
 */
public interface CommandTreeSource {
    /** Current tree or null when none has arrived yet. */
    CommandTree current();

    /** Called (any thread) with every new tree. */
    void onChange(Consumer<CommandTree> listener);
}
