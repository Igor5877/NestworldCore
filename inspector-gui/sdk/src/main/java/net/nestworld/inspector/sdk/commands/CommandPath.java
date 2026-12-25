package net.nestworld.inspector.sdk.commands;

import java.util.List;

/**
 * One executable path: the node sequence from the root to an executable node.
 *
 * @param nodes        node indices from the first command token to the executable node (root excluded)
 * @param syntax       tokens joined by spaces, arguments as {@code <name>} (e.g. {@code nestworld status <dimension> full})
 * @param viaRedirect  true when the path passes through a redirect (alias/fork); such paths are counted separately
 */
public record CommandPath(List<Integer> nodes, String syntax, boolean viaRedirect) {
    public CommandPath {
        nodes = List.copyOf(nodes);
    }
}
