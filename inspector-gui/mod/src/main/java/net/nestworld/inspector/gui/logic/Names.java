package net.nestworld.inspector.gui.logic;

import java.util.Locale;
import net.nestworld.inspector.gui.ui.Say;
import net.nestworld.inspector.sdk.model.Issue;

/** Human names for ids. An id the panel does not know is shown as it is, never guessed. */
public final class Names {
    private Names() {}

    /** "minecraft:overworld" as "overworld"; other mods keep their name in front. */
    public static String dim(String id) { return id == null ? "" : id.startsWith("minecraft:") ? id.substring(10) : id; }

    /** Machine and block ids: the mod in front matters, except for the game's own. */
    public static String type(String id) { return dim(id); }

    /** The part of a finding's id that names the rule: "alert:dimSlow:minecraft:overworld" is "alert.dimSlow". */
    public static String rule(String id) {
        if (id == null) return "";
        if (id.startsWith("alert:")) {
            String rest = id.substring(6);
            int c = rest.indexOf(':');
            return "alert." + (c < 0 ? rest : rest.substring(0, c));
        }
        int c = id.indexOf(':');
        return c < 0 ? id : id.substring(0, c);
    }

    /** "alert:dimSlow:minecraft:the_nether" speaks of the_nether; null when the id names no dimension. */
    public static String issueDimension(String id) {
        String[] p = id.split(":", 3);
        return p.length == 3 && p[0].equals("alert") && p[2].contains(":") ? p[2] : null;
    }

    public static String issue(Say say, Issue i) {
        String key = "rule." + rule(i.id());
        if (say.has(key)) return say.t(key);
        return i.evidence().isEmpty() ? i.id() : i.evidence().get(0);
    }

    /**
     * Causes ("cause") and advice ("advice") of a finding: in the panel's own words where it has them for this rule,
     * otherwise the server's English sentences as they came.
     */
    public static java.util.List<String> said(Say say, String id, String what, java.util.List<String> server) {
        String key = "rule." + rule(id) + "." + what;
        return say.has(key) ? java.util.List.of(say.t(key).split("\n")) : server;
    }

    public static String rule(Say say, String id, String fallback) { return say.or("rule." + rule(id), fallback == null || fallback.isEmpty() ? id : fallback); }

    /** "region:minecraft:overworld#7", "type:mod:thing", "jvm", "server"… */
    public static String component(Say say, String c) {
        if (c == null || c.isEmpty()) return "";
        if (c.startsWith("region:")) {
            String r = c.substring(7);
            int h = r.lastIndexOf('#');
            return h < 0 ? dim(r) : say.t("region.in", r.substring(h + 1), dim(r.substring(0, h)));
        }
        if (c.startsWith("type:")) return type(c.substring(5));
        return say.or("component." + c.toLowerCase(Locale.ROOT).replace(':', '_'), dim(c));
    }

    /** A reference of the SDK in words: "Machine 100 64 -330", "Region 7, overworld", "Group net-alpha". */
    public static String object(Say say, net.nestworld.inspector.sdk.world.WorldObjectRef ref) {
        String id = ref.id();
        Place p = Place.of(id);
        if (p != null) return say.t("object." + ref.kind().name()) + " " + p.text();
        switch (ref.kind()) {
            case REGION -> {
                int h = id.lastIndexOf('#');
                if (h > 0) return say.t("region.in", id.substring(h + 1), dim(id.substring(0, h)));
                return say.or("component." + id, id);
            }
            case GROUP -> { return say.t("object.GROUP") + " " + (id.startsWith("group:") ? id.substring(6) : id); }
            case NETWORK -> { return say.t("object.NETWORK") + " " + (id.startsWith("net:") ? id.substring(4) : id); }
            case TASK -> { return id.startsWith("task:") ? id.substring(5) : id; }
            default -> { return thread(id.startsWith("exec:") ? id.substring(5) : id); }
        }
    }

    /** "region minecraft:overworld#7" and "group group:12", as the server names who a machine's work belongs to. */
    public static String owner(Say say, String s) {
        if (s == null) return "";
        if (s.startsWith("region ")) return component(say, "region:" + s.substring(7));
        if (s.startsWith("group ")) return say.t("object.GROUP") + " " + s.substring(6).replaceFirst("^group:", "");
        return say.or("component." + s.toLowerCase(Locale.ROOT).replace(' ', '_'), s);
    }

    public static String region(Say say, int id) { return id == Integer.MIN_VALUE ? say.t("region.none") : say.t("region", id); }

    /** "NestWorld-Region-7" and similar thread names are kept, only shortened. */
    public static String thread(String s) { return s == null ? "" : s.startsWith("NestWorld-") ? s.substring(10) : s; }
}
