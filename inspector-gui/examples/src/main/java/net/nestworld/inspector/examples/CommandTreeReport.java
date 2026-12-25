package net.nestworld.inspector.examples;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.nestworld.inspector.sdk.commands.ArgumentKind;
import net.nestworld.inspector.sdk.commands.CommandForm;
import net.nestworld.inspector.sdk.commands.CommandForms;
import net.nestworld.inspector.sdk.commands.CommandNode;
import net.nestworld.inspector.sdk.commands.CommandPaths;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.commands.FormField;
import net.nestworld.inspector.sdk.commands.NodeKind;
import net.nestworld.inspector.sdk.commands.RawCommandsPacketReader;
import net.nestworld.inspector.sdk.internal.Json;

/**
 * Offline report of a captured commands packet (INS-021): roots, executable paths per root (methodology in
 * {@link CommandPaths}), redirects, argument kinds, unknown types, and the form of one path.
 * {@code ./gradlew :examples:commandTreeReport --args="docs/testdata/commands-capture/commands-op4.bin docs/testdata/commands-capture/parsers.json nwformtest"}
 */
public final class CommandTreeReport {
    private CommandTreeReport() {}

    public static void main(String[] args) throws Exception {
        byte[] body = Files.readAllBytes(Path.of(args[0]));
        List<String> parsers = new ArrayList<>();
        for (Object o : Json.arr(Json.parse(Files.readString(Path.of(args[1]))))) parsers.add(o == null ? "?" : String.valueOf(o));
        CommandTree t = RawCommandsPacketReader.read(body, parsers, 1);
        System.out.println("nodes=" + t.nodes().size() + " roots=" + t.rootCommands().size());
        Map<String, Integer> byRoot = CommandPaths.countByRoot(t);
        int total = 0;
        for (int v : byRoot.values()) total += v;
        System.out.println("executable paths (redirects not followed)=" + total);
        System.out.println("executable paths via redirects (followed once per path)=" + CommandPaths.executablePaths(t, null, true).stream().filter(p -> p.viaRedirect()).count());
        System.out.println("redirect nodes=" + CommandPaths.redirects(t).size() + " e.g. " + CommandPaths.redirects(t).stream().limit(6).toList());
        Map<ArgumentKind, Integer> kinds = new TreeMap<>();
        Map<String, Integer> unknown = new TreeMap<>();
        for (CommandNode n : t.nodes()) {
            if (n.kind() != NodeKind.ARGUMENT) continue;
            kinds.merge(n.argument().kind(), 1, Integer::sum);
            if (n.argument().kind() == ArgumentKind.UNKNOWN) unknown.merge(n.argument().parser(), 1, Integer::sum);
        }
        System.out.println("argument kinds=" + kinds);
        System.out.println("unknown parsers (text input)=" + unknown);
        System.out.println("paths per root=" + byRoot);
        if (args.length > 2) {
            String root = args[2];
            for (var p : CommandPaths.executablePaths(t, root, false)) {
                List<String> toks = List.of(p.syntax().split(" "));
                CommandForm parent = CommandForms.describe(t, toks.subList(0, toks.size() - 1), null);
                StringBuilder sb = new StringBuilder("  /" + p.syntax());
                if (parent != null) {
                    for (FormField f : parent.nextFields()) {
                        if (("<" + f.name() + ">").equals(toks.get(toks.size() - 1))) {
                            sb.append("   field ").append(f.name()).append(": ").append(f.kind()).append(" [").append(f.parser()).append("] hint=").append(f.fieldHint());
                            if (f.min() != null || f.max() != null) sb.append(" bounds=").append(f.min()).append("..").append(f.max());
                            if (f.askServer()) sb.append(" suggestions=ask_server");
                            if (!f.choices().isEmpty()) sb.append(" choices=").append(f.choices());
                        }
                    }
                }
                System.out.println(sb);
            }
        }
    }
}
