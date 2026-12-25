package net.nestworld.inspector.sdk.commands;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * INS-021 report over a synced tree: how many root commands and executable paths there are, and for how many the
 * SDK can build a form fully automatically, which need metadata for a description, and which fall back to plain
 * text input. Counting method = {@link CommandPaths} (redirects not followed; intermediate executable nodes count).
 *
 * <ul>
 *   <li>automatic form: every argument on the path has a known kind (not {@link ArgumentKind#UNKNOWN});</li>
 *   <li>text fallback: at least one argument of unknown kind (text input + the game's suggestions);</li>
 *   <li>documented / needs metadata: a description exists in the docs or not (syntax, types and suggestions work
 *       either way — metadata only adds purpose, risk and examples).</li>
 * </ul>
 * Pure; since SDK 0.2.0.
 */
public final class CommandCoverage {
    private CommandCoverage() {}

    /** Root commands of vanilla 1.20.1 (dedicated server); anything else is Forge, Core, a mod or a datapack. */
    public static final Set<String> VANILLA_ROOTS = Set.of("advancement", "attribute", "ban", "ban-ip", "banlist", "bossbar", "clear",
            "clone", "damage", "data", "datapack", "debug", "defaultgamemode", "deop", "difficulty", "effect", "enchant", "execute",
            "experience", "fill", "fillbiome", "forceload", "function", "gamemode", "gamerule", "give", "help", "item", "jfr", "kick",
            "kill", "list", "locate", "loot", "me", "msg", "op", "pardon", "pardon-ip", "particle", "perf", "place", "playsound",
            "publish", "random", "recipe", "reload", "return", "ride", "save-all", "save-off", "save-on", "say", "schedule", "scoreboard", "seed",
            "setblock", "setidletimeout", "setworldspawn", "spawnpoint", "spectate", "spreadplayers", "stop", "stopsound", "summon",
            "tag", "team", "teammsg", "teleport", "tell", "tellraw", "time", "title", "tm", "tp", "trigger", "w", "weather",
            "whitelist", "worldborder", "xp");
    public static final Set<String> FORGE_ROOTS = Set.of("forge", "config");

    public record Report(int roots, int nodes, int executablePaths, int redirects, int automatic, int textFallback, int documented,
                         int undocumented, Map<String, Integer> pathsByOrigin, Map<String, Integer> unknownParsers, List<String> limits) {
        public String text() {
            StringBuilder sb = new StringBuilder();
            sb.append("roots=").append(roots).append(" nodes=").append(nodes).append(" executablePaths=").append(executablePaths)
                    .append(" redirectNodes=").append(redirects).append('\n');
            sb.append("automatic form=").append(automatic).append(" text fallback=").append(textFallback).append('\n');
            sb.append("documented=").append(documented).append(" without metadata=").append(undocumented).append('\n');
            sb.append("paths by origin=").append(pathsByOrigin).append('\n');
            sb.append("unknown parsers=").append(unknownParsers).append('\n');
            for (String l : limits) sb.append("limit: ").append(l).append('\n');
            return sb.toString();
        }
    }

    /** Origin of a root command: minecraft, forge, nestworld or other (a mod or a module; not attributable on the client). */
    public static String origin(String root) {
        if (VANILLA_ROOTS.contains(root)) return "minecraft";
        if (FORGE_ROOTS.contains(root)) return "forge";
        if (root.equals("nestworld")) return "nestworld";
        return "other";
    }

    public static Report of(CommandTree tree, CommandDocs docs) {
        List<CommandPath> paths = CommandPaths.executablePaths(tree, null, false);
        int auto = 0, text = 0, doc = 0;
        Map<String, Integer> byOrigin = new TreeMap<>(), unknown = new TreeMap<>();
        for (CommandPath p : paths) {
            boolean ok = true;
            for (int i : p.nodes()) {
                CommandNode n = tree.node(i);
                if (n.argument() != null && n.argument().kind() == ArgumentKind.UNKNOWN) {
                    ok = false;
                    unknown.merge(n.argument().parser(), 1, Integer::sum);
                }
            }
            if (ok) auto++; else text++;
            if (docs != null && docs.forPath(p.syntax()) != null) doc++;
            byOrigin.merge(origin(tree.node(p.nodes().get(0)).name()), 1, Integer::sum);
        }
        int red = 0;
        for (CommandNode n : tree.nodes()) if (n.redirect() >= 0) red++;
        List<String> limits = new ArrayList<>(tree.limits());
        if (!unknown.isEmpty()) limits.add("arguments of unknown type use text input with the game's own suggestions: " + unknown.keySet());
        return new Report(tree.rootCommands().size(), tree.nodes().size(), paths.size(), red, auto, text, doc, paths.size() - doc,
                new LinkedHashMap<>(byOrigin), new LinkedHashMap<>(unknown), limits);
    }
}
