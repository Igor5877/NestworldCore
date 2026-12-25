package net.nestworld.inspector.sdk.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.nestworld.inspector.sdk.model.CommandEntry;
import net.nestworld.inspector.sdk.model.RiskClass;
import net.nestworld.inspector.sdk.model.Suggestion;

/**
 * Client-side command logic shared by both providers: catalog search, local suggestions and syntax validation
 * against the synced tree. Validation never runs anything and never decides permissions (the server does).
 */
public final class CommandCatalog {
    private CommandCatalog() {}

    /** Catalog entries for every executable path; filtered by text (syntax, docs, synonyms; uk_ua/en_us). */
    public static List<CommandEntry> search(CommandTree tree, CommandDocs docs, String text, String locale, int limit) {
        return search(tree, docs, text, locale, limit, null);
    }

    /**
     * Same, with a synonym expander (e.g. the knowledge store's bilingual groups: "телепорт" also finds {@code tp}).
     * Since SDK 0.2.0.
     */
    public static List<CommandEntry> search(CommandTree tree, CommandDocs docs, String text, String locale, int limit,
                                            java.util.function.Function<String, java.util.Set<String>> synonyms) {
        String q = text == null ? "" : text.toLowerCase(Locale.ROOT).trim();
        List<CommandEntry> out = new ArrayList<>();
        java.util.Set<String> terms = new java.util.LinkedHashSet<>();
        if (!q.isEmpty()) {
            terms.add(q);
            if (synonyms != null) terms.addAll(synonyms.apply(q));
        }
        java.util.Set<String> docHits = new java.util.HashSet<>();
        if (docs != null) for (String term : terms) for (CommandDoc d : docs.search(term, locale)) docHits.add(d.id());
        for (CommandPath p : CommandPaths.executablePaths(tree, null, false)) {
            CommandDoc d = docs == null ? null : docs.forPath(p.syntax());
            String syn = p.syntax().toLowerCase(Locale.ROOT);
            boolean hit = q.isEmpty() || terms.stream().anyMatch(t -> t.length() >= 2 && (syn.equals(t) || syn.startsWith(t + " ") || syn.contains(t)))
                    || d != null && docHits.contains(d.id());
            if (!hit) continue;
            String root = tree.node(p.nodes().get(0)).name();
            out.add(new CommandEntry(p.syntax(), root, d, d == null ? RiskClass.UNKNOWN : d.risk()));
            if (out.size() >= Math.max(1, limit)) break;
        }
        return out;
    }

    /** Category of a catalog entry: the documentation's category, else the origin of its root (minecraft, forge, nestworld, other). Since SDK 0.2.0. */
    public static String category(CommandEntry e) {
        if (e.doc() != null && !e.doc().category().isBlank()) return e.doc().category();
        return CommandCoverage.origin(e.rootCommand());
    }

    /** Result of parsing a command line against the tree. */
    public record Parse(boolean complete, boolean executable, String canonical, List<String> tokens, CommandNode last, String error,
                        int errorAt) {}

    public static Parse parse(CommandTree tree, String line) {
        String s = line.startsWith("/") ? line.substring(1) : line;
        CommandNode node = tree.root();
        List<String> canon = new ArrayList<>(), toks = new ArrayList<>();
        int i = 0;
        while (true) {
            while (i < s.length() && s.charAt(i) == ' ') i++;
            if (i >= s.length()) break;
            CommandNode host = node.children().isEmpty() && node.redirect() >= 0 ? tree.node(node.redirect()) : node;
            int[] end = new int[1];
            CommandNode next = match(tree, host, s, i, end);
            if (next == null && node.redirect() >= 0 && host == node) {
                host = tree.node(node.redirect());
                next = match(tree, host, s, i, end);
            }
            if (next != null && host != node) {
                // followed a redirect (alias / fork): the canonical syntax continues from the target's own path
                canon = new ArrayList<>(tree.pathOf(host.index()));
            }
            if (next == null) {
                String why = argumentError(tree, host, s, i);
                return new Parse(false, false, String.join(" ", canon), toks, node, why != null ? why : "unexpected '" + word(s, i) + "'", i);
            }
            toks.add(s.substring(i, end[0]));
            canon.add(next.token());
            node = next;
            i = end[0];
        }
        boolean exec = node.executable();
        return new Parse(true, exec, String.join(" ", canon), toks, node, exec ? null : "incomplete command", s.length());
    }

    /** Why no argument child of {@code host} accepts the input at {@code i} (first argument's reason), or null. */
    private static String argumentError(CommandTree t, CommandNode host, String s, int i) {
        for (int c : host.children()) {
            CommandNode n = t.node(c);
            if (n.kind() != NodeKind.ARGUMENT) continue;
            ArgumentKind k = n.argument().kind();
            int e = ArgumentSyntax.consume(k, s, i);
            String why = ArgumentSyntax.check(k, n.argument().properties(), s.substring(i, Math.max(i, e)));
            if (why != null) return "<" + n.name() + ">: " + why;
        }
        return null;
    }

    private static String word(String s, int i) {
        int e = s.indexOf(' ', i);
        return e < 0 ? s.substring(i) : s.substring(i, e);
    }

    /** Matches the token(s) at i against the children of host; literal first. end[0] = index after the match. */
    private static CommandNode match(CommandTree t, CommandNode host, String s, int i, int[] end) {
        String w = word(s, i);
        for (int c : host.children()) {
            CommandNode n = t.node(c);
            if (n.kind() == NodeKind.LITERAL && n.name().equals(w)) { end[0] = i + w.length(); return n; }
        }
        for (int c : host.children()) {
            CommandNode n = t.node(c);
            if (n.kind() != NodeKind.ARGUMENT) continue;
            int e = ArgumentSyntax.consume(n.argument().kind(), s, i);
            if (e > i && ArgumentSyntax.check(n.argument().kind(), n.argument().properties(), s.substring(i, e)) == null) { end[0] = e; return n; }
        }
        return null;
    }

    /**
     * Local suggestions: literal continuations and known values of typed arguments ({@code known}: kind → values such
     * as dimensions, online player names). Server-side suggestions (ask_server) are the binding's job.
     */
    public static List<Suggestion> suggest(CommandTree tree, String input, int cursor, Map<ArgumentKind, List<String>> known) {
        String s = (input.startsWith("/") ? input.substring(1) : input);
        int off = input.startsWith("/") ? 1 : 0;
        int cur = Math.max(0, Math.min(s.length(), cursor - off));
        String head = s.substring(0, cur);
        int lastSpace = head.lastIndexOf(' ');
        String done = lastSpace < 0 ? "" : head.substring(0, lastSpace);
        String partial = head.substring(lastSpace + 1);
        CommandNode node;
        if (done.isBlank()) {
            node = tree.root();
        } else {
            Parse p = parse(tree, done);
            if (!p.complete()) return List.of();
            node = p.last();
        }
        CommandNode host = node.children().isEmpty() && node.redirect() >= 0 ? tree.node(node.redirect()) : node;
        List<Suggestion> out = new ArrayList<>();
        int start = off + lastSpace + 1;
        for (int c : host.children()) {
            CommandNode n = tree.node(c);
            if (n.kind() == NodeKind.LITERAL && n.name().startsWith(partial)) out.add(new Suggestion(start, n.name(), null));
            if (n.kind() == NodeKind.ARGUMENT) {
                ArgumentKind k = n.argument().kind();
                List<String> vals = !ArgumentSyntax.choices(k).isEmpty() ? ArgumentSyntax.choices(k) : known == null ? List.of() : known.getOrDefault(k, List.of());
                for (String v : vals) if (v.startsWith(partial)) out.add(new Suggestion(start, v, "<" + n.name() + ">"));
                if (vals.isEmpty() && partial.isEmpty()) out.add(new Suggestion(start, "<" + n.name() + ">", k.fieldHint()));
            }
        }
        return out;
    }
}
