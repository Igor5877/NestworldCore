package net.nestworld.inspector.sdk.commands;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.nestworld.inspector.sdk.model.Source;

/**
 * The command graph visible to the current player, as the game synced it (vanilla commands packet). Immutable.
 * The revision bumps whenever a new tree arrives (join, permission change, /reload, module registration).
 * Visible syntax only: presence of a command does not guarantee permission for given arguments (server decides).
 */
public final class CommandTree {
    private final long revision;
    private final List<CommandNode> nodes;
    private final int root;
    private final Source source;
    private final List<String> limits;

    public CommandTree(long revision, List<CommandNode> nodes, int root, Source source, List<String> limits) {
        this.revision = revision;
        this.nodes = List.copyOf(nodes);
        this.root = root;
        this.source = source;
        this.limits = limits == null ? List.of() : List.copyOf(limits);
        if (root < 0 || root >= this.nodes.size()) throw new IllegalArgumentException("root " + root);
        for (CommandNode n : this.nodes) {
            for (int c : n.children()) if (c < 0 || c >= this.nodes.size()) throw new IllegalArgumentException("child " + c);
            if (n.redirect() >= this.nodes.size()) throw new IllegalArgumentException("redirect " + n.redirect());
        }
    }

    public long revision() { return revision; }

    public List<CommandNode> nodes() { return nodes; }

    public CommandNode root() { return nodes.get(root); }

    public CommandNode node(int i) { return nodes.get(i); }

    public Source source() { return source; }

    /** Known limits of this tree (e.g. unresolved parser ids). */
    public List<String> limits() { return limits; }

    /** Root commands (literal children of the root), sorted by name. */
    public List<String> rootCommands() {
        List<String> out = new ArrayList<>();
        for (int c : root().children()) out.add(nodes.get(c).name());
        Collections.sort(out);
        return out;
    }

    /** Child of {@code parent} with this literal name or argument name; null when none. */
    public CommandNode child(CommandNode parent, String name) {
        for (int c : parent.children()) if (nodes.get(c).name().equals(name)) return nodes.get(c);
        return null;
    }

    /**
     * The node reached by literal tokens from the root (arguments matched by {@code <name>} tokens). Redirects are
     * followed when a node has no own children. Null when the path does not exist.
     */
    public CommandNode resolve(List<String> tokens) {
        CommandNode n = root();
        for (String t : tokens) {
            CommandNode host = n.children().isEmpty() && n.redirect() >= 0 ? nodes.get(n.redirect()) : n;
            CommandNode next = null;
            for (int c : host.children()) {
                CommandNode cn = nodes.get(c);
                if (cn.token().equals(t) || cn.name().equals(t)) { next = cn; break; }
            }
            if (next == null) return null;
            n = next;
        }
        return n;
    }

    private volatile List<List<String>> paths;

    /**
     * Canonical token path of a node: the first path from the root found breadth-first WITHOUT following redirects
     * (empty for the root). Used to name the target of a redirect (e.g. {@code tp …} → {@code teleport …}).
     */
    public List<String> pathOf(int index) {
        List<List<String>> p = paths;
        if (p == null) {
            List<List<String>> out = new ArrayList<>(Collections.nCopies(nodes.size(), (List<String>) null));
            out.set(root, List.of());
            java.util.ArrayDeque<Integer> q = new java.util.ArrayDeque<>();
            q.add(root);
            while (!q.isEmpty()) {
                int i = q.poll();
                for (int c : nodes.get(i).children()) {
                    if (out.get(c) != null) continue;
                    List<String> l = new ArrayList<>(out.get(i));
                    l.add(nodes.get(c).token());
                    out.set(c, List.copyOf(l));
                    q.add(c);
                }
            }
            paths = p = out;
        }
        List<String> r = p.get(index);
        return r == null ? List.of() : r;
    }

    private volatile String fingerprint;

    /**
     * Content hash of the visible graph (node kinds, names, executable flags, edges, redirects, argument parsers and
     * properties, suggestion ids), independent of the revision. Two trees with equal fingerprints offer exactly the same
     * syntax. Since SDK 0.2.0.
     */
    public String fingerprint() {
        String f = fingerprint;
        if (f == null) {
            StringBuilder sb = new StringBuilder();
            sb.append(root).append('|');
            for (CommandNode n : nodes) {
                sb.append(n.kind().ordinal()).append(':').append(n.name()).append(':').append(n.executable() ? 1 : 0).append(':')
                        .append(n.children()).append(':').append(n.redirect());
                if (n.argument() != null) {
                    sb.append(':').append(n.argument().parser()).append(new java.util.TreeMap<>(n.argument().properties()))
                            .append(':').append(n.argument().suggestions());
                }
                sb.append('\n');
            }
            try {
                byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                StringBuilder h = new StringBuilder();
                for (int i = 0; i < 16; i++) h.append(String.format("%02x", d[i]));
                fingerprint = f = h.toString();
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
        return f;
    }

    /** Aliases and forks: node path → target path (a redirect to the root is shown as "" = whole command set). Since SDK 0.2.0. */
    public java.util.Map<String, String> redirects() {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        for (CommandNode n : nodes) {
            if (n.redirect() < 0) continue;
            out.put(String.join(" ", pathOf(n.index())), n.redirect() == root ? "" : String.join(" ", pathOf(n.redirect())));
        }
        return out;
    }

    /** A copy with another revision (used by sources that re-announce an identical tree). */
    public CommandTree withRevision(long r) { return new CommandTree(r, nodes, root, source, limits); }
}
