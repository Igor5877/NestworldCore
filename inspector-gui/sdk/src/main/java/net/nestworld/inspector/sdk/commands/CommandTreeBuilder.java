package net.nestworld.inspector.sdk.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.model.Source;

/** Mutable builder for {@link CommandTree} (used by the demo and by the client-mod adapter). Node 0 is the root. */
public final class CommandTreeBuilder {
    private record N(NodeKind kind, String name, boolean exec, List<Integer> children, int redirect, ArgumentSpec arg) {}

    private final List<N> nodes = new ArrayList<>();
    private final List<String> limits = new ArrayList<>();

    public CommandTreeBuilder() {
        nodes.add(new N(NodeKind.ROOT, "", false, new ArrayList<>(), -1, null));
    }

    public int root() { return 0; }

    public int literal(int parent, String name, boolean executable) {
        return add(parent, new N(NodeKind.LITERAL, name, executable, new ArrayList<>(), -1, null));
    }

    public int argument(int parent, String name, String parser, Map<String, String> props, boolean executable, String suggestions) {
        ArgumentSpec a = new ArgumentSpec(parser, ArgumentCatalog.kindOf(parser, props), props, suggestions);
        return add(parent, new N(NodeKind.ARGUMENT, name, executable, new ArrayList<>(), -1, a));
    }

    /** Adds a node without a parent yet (for converting an existing graph); link it with {@link #link}. */
    public int detached(NodeKind kind, String name, boolean executable, ArgumentSpec arg) {
        nodes.add(new N(kind, name, executable, new ArrayList<>(), -1, arg));
        return nodes.size() - 1;
    }

    public void link(int parent, int child) { nodes.get(parent).children().add(child); }

    public void redirect(int node, int target) {
        N n = nodes.get(node);
        nodes.set(node, new N(n.kind(), n.name(), n.exec(), n.children(), target, n.arg()));
    }

    public void limit(String text) { limits.add(text); }

    public int size() { return nodes.size(); }

    private int add(int parent, N n) {
        nodes.add(n);
        int i = nodes.size() - 1;
        nodes.get(parent).children().add(i);
        return i;
    }

    public CommandTree build(long revision, Source source) {
        List<CommandNode> out = new ArrayList<>(nodes.size());
        for (int i = 0; i < nodes.size(); i++) {
            N n = nodes.get(i);
            out.add(new CommandNode(i, n.kind(), n.name(), n.exec(), n.children(), n.redirect(), n.arg()));
        }
        return new CommandTree(revision, out, 0, source, limits);
    }
}
