package net.nestworld.inspector.sdk.commands;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Enumeration and counting of executable paths. Methodology (stated in every report):
 * <ul>
 *   <li>a path = sequence of nodes from a root command to a node with {@code executable = true}; intermediate executable
 *       nodes count as their own path ({@code /nestworld status} and {@code /nestworld status full} = 2);</li>
 *   <li>redirects are NOT followed for counting (an alias like {@code /tp → /teleport} adds 1 path for the alias node
 *       if it is executable itself, and its redirected sub-paths are listed as {@code viaRedirect} only when asked);</li>
 *   <li>each node is visited at most once per path (cycles cannot recurse), depth is capped, and when redirects are
 *       followed at most one redirect is followed per path (forks such as {@code execute … run} would otherwise
 *       multiply combinatorially).</li>
 * </ul>
 */
public final class CommandPaths {
    private CommandPaths() {}

    public static final int MAX_DEPTH = 32;

    /** All executable paths under the root command {@code rootLiteral} (null = every root command). */
    public static List<CommandPath> executablePaths(CommandTree tree, String rootLiteral, boolean followRedirects) {
        List<CommandPath> out = new ArrayList<>();
        for (int c : tree.root().children()) {
            CommandNode n = tree.node(c);
            if (rootLiteral != null && !rootLiteral.equals(n.name())) continue;
            walk(tree, n, new ArrayList<>(), new ArrayList<>(), new HashSet<>(), false, followRedirects, out);
        }
        return out;
    }

    private static void walk(CommandTree t, CommandNode n, List<Integer> path, List<String> tokens, Set<Integer> onPath,
                             boolean via, boolean follow, List<CommandPath> out) {
        if (path.size() >= MAX_DEPTH || !onPath.add(n.index())) return;
        path.add(n.index());
        tokens.add(n.token());
        if (n.executable()) out.add(new CommandPath(path, String.join(" ", tokens), via));
        for (int c : n.children()) walk(t, t.node(c), path, tokens, onPath, via, follow, out);
        if (follow && !via && n.redirect() >= 0) {   // at most ONE redirect per path: forks like execute→root stay finite
            CommandNode target = t.node(n.redirect());
            for (int c : target.children()) walk(t, t.node(c), path, tokens, onPath, true, true, out);
        }
        path.remove(path.size() - 1);
        tokens.remove(tokens.size() - 1);
        onPath.remove(n.index());
    }

    /** Counts per root command: root literal → number of executable paths (redirects not followed). */
    public static Map<String, Integer> countByRoot(CommandTree tree) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String r : tree.rootCommands()) m.put(r, executablePaths(tree, r, false).size());
        return m;
    }

    /** Nodes with a redirect (aliases / forks such as /execute run). */
    public static List<String> redirects(CommandTree tree) {
        List<String> out = new ArrayList<>();
        for (CommandNode n : tree.nodes()) {
            if (n.redirect() >= 0) out.add(n.token() + " -> " + (n.redirect() == tree.root().index() ? "<root>" : tree.node(n.redirect()).token()));
        }
        return out;
    }
}
