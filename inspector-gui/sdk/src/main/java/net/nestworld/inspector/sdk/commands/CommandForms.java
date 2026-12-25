package net.nestworld.inspector.sdk.commands;

import java.util.ArrayList;
import java.util.List;

/** Builds {@link CommandForm}s from a tree (+ optional documentation). Pure, no I/O. */
public final class CommandForms {
    private CommandForms() {}

    /** Form for the node at {@code tokens}; null when the path does not exist in the tree. */
    public static CommandForm describe(CommandTree tree, List<String> tokens, CommandDocs docs) {
        CommandNode n = tree.resolve(tokens);
        if (n == null) return null;
        CommandNode host = n.children().isEmpty() && n.redirect() >= 0 ? tree.node(n.redirect()) : n;
        List<String> lits = new ArrayList<>();
        List<FormField> fields = new ArrayList<>();
        String prefix = String.join(" ", tokens);
        CommandDoc doc = docs == null ? null : docs.forPath(prefix);
        for (int c : host.children()) {
            CommandNode ch = tree.node(c);
            if (ch.kind() == NodeKind.LITERAL) {
                lits.add(ch.name());
            } else if (ch.kind() == NodeKind.ARGUMENT) {
                fields.add(field(ch, docs == null ? null : docs.argumentDoc(prefix + " " + ch.token(), ch.name())));
            }
        }
        boolean documented = doc != null;
        return new CommandForm(tokens, n.executable(), lits, fields, documented, documented ? "" : CommandForm.NO_DOCUMENTATION);
    }

    public static FormField field(CommandNode argNode, String documentation) {
        ArgumentSpec a = argNode.argument();
        ArgumentKind k = a == null ? ArgumentKind.UNKNOWN : a.kind();
        List<String> choices = ArgumentSyntax.choices(k);
        return new FormField(argNode.name(), k, a == null ? "?" : a.parser(), k.fieldHint(), a == null ? null : a.property("min"),
                a == null ? null : a.property("max"), choices, a != null && "minecraft:ask_server".equals(a.suggestions()), documentation);
    }
}
