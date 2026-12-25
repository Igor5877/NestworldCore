package net.nestworld.inspector.sdk.commands;

import java.util.List;

/**
 * One node of the command graph (Brigadier semantics, flattened with indices so redirects and cycles are explicit).
 *
 * @param index      position in {@link CommandTree#nodes()}
 * @param executable the node itself can be executed (also true for intermediate nodes with an executes())
 * @param children   indices of child nodes
 * @param redirect   index of the redirect target, -1 when none (a redirect with no children = "fork/alias")
 * @param argument   only for ARGUMENT nodes
 */
public record CommandNode(int index, NodeKind kind, String name, boolean executable, List<Integer> children, int redirect,
                          ArgumentSpec argument) {
    public CommandNode {
        children = List.copyOf(children);
        name = name == null ? "" : name;
    }

    /** Token as shown in a syntax line: literal as-is, argument as {@code <name>}. */
    public String token() {
        return switch (kind) {
            case ROOT -> "";
            case LITERAL -> name;
            case ARGUMENT -> "<" + name + ">";
        };
    }
}
