package net.nestworld.inspector.gui.logic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.gui.ui.Say;
import net.nestworld.inspector.sdk.commands.CommandCatalog;
import net.nestworld.inspector.sdk.commands.CommandDoc;
import net.nestworld.inspector.sdk.model.CommandEntry;
import net.nestworld.inspector.sdk.model.RiskClass;

/** Commands as a person looks for them: the forms of one command stand together under its name. */
public final class Commands {
    private Commands() {}

    /** @param key id of the documentation, or "root:tp" for commands nobody described */
    public record Group(String key, CommandDoc doc, String root, String category, List<CommandEntry> entries) {
        /** The worst of its forms. */
        public RiskClass risk() {
            RiskClass k = entries.get(0).risk();
            for (CommandEntry e : entries) if (weight(e.risk()) > weight(k)) k = e.risk();
            return k;
        }

        public CommandEntry entry(String syntax) {
            for (CommandEntry e : entries) if (e.syntax().equals(syntax)) return e;
            return null;
        }
    }

    private static int weight(RiskClass k) {
        return switch (k) { case READ -> 0; case DIAGNOSTIC -> 1; case MODIFY -> 2; case DEVELOPER -> 3; case UNKNOWN -> 4; case DISRUPTIVE -> 5; case DESTRUCTIVE -> 6; };
    }

    public static String key(CommandEntry e) { return e.doc() == null ? "root:" + e.rootCommand() : e.doc().id(); }

    public static List<Group> groups(List<CommandEntry> all) {
        Map<String, List<CommandEntry>> m = new LinkedHashMap<>();
        for (CommandEntry e : all) m.computeIfAbsent(key(e), k -> new ArrayList<>()).add(e);
        List<Group> out = new ArrayList<>();
        for (Map.Entry<String, List<CommandEntry>> e : m.entrySet()) {
            CommandEntry first = e.getValue().get(0);
            out.add(new Group(e.getKey(), first.doc(), first.rootCommand(), CommandCatalog.category(first), List.copyOf(e.getValue())));
        }
        return out;
    }

    /** The author's name of the command; for the game's own commands the panel's; otherwise the command itself. */
    public static String title(Say say, Group g) {
        if (g.doc() != null) {
            CommandDoc.Text t = g.doc().text(say.locale());
            if (t != null && t.name() != null && !t.name().isBlank()) return t.name();
        }
        if (g.category().equals("minecraft")) return say.or("cmd.root." + g.root(), "/" + g.root());
        return "/" + (g.entries().size() == 1 ? g.entries().get(0).syntax() : g.root());
    }

    /** What people look for first comes first; test tools and undescribed commands last. */
    private static final List<String> ORDER = List.of("monitoring", "help", "navigation", "players", "diagnostics", "regions", "chunks", "pins", "maindeps", "mods",
            "configuration", "inspector", "network", "spawning", "modules", "faults", "tuning");

    public static int order(String category) {
        int i = ORDER.indexOf(category);
        return i >= 0 ? i : switch (category) { case "minecraft" -> 60; case "forge" -> 61; case "other" -> 62; case "nestworld" -> 63; case "testing" -> 64; default -> 50; };
    }

    /** How far a found command is from the words asked for: its name first, then how it is written, then its description. */
    public static int distance(String text, String title, Group g) {
        String q = text.toLowerCase(java.util.Locale.ROOT), n = title.toLowerCase(java.util.Locale.ROOT);
        if (n.startsWith(q)) return 0;
        if (n.contains(q)) return 1;
        for (CommandEntry e : g.entries()) if (e.syntax().toLowerCase(java.util.Locale.ROOT).contains(q)) return 2;
        return g.doc() != null ? 3 : 4;
    }

    public static String category(Say say, String id) { return say.or("cmd.cat." + id, id); }
}
