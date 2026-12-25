package net.nestworld.inspector.gui.logic;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import net.nestworld.inspector.gui.ui.Num;
import net.nestworld.inspector.gui.ui.Say;
import net.nestworld.inspector.sdk.model.SettingInfo;

/** Values of server settings: how they read, and what can be said about a new one before the server is asked. */
public final class Values {
    private static final Pattern DURATION = Pattern.compile("\\d+(\\.\\d+)?\\s*(ms|s|m|h|d)?"), MEMORY = Pattern.compile("\\d+(\\.\\d+)?\\s*([bkmgt](i?b)?)?");
    private static final List<String> ORDER = List.of("regions", "regions_split", "entities", "chunks", "network", "safety", "diagnostics", "inspector",
            "compat", "ae2", "mekanism", "mm", "addons");

    private Values() {}

    public static boolean number(String type) { return "int".equals(type) || "long".equals(type) || "double".equals(type) || "percentage".equals(type); }

    /** The value in the form the server reads; people write 1 000 and 0,5. */
    public static String clean(String type, String v) {
        if (v == null) return "";
        String s = v.strip();
        return number(type) ? s.replace(" ", "").replace("\u00A0", "").replace("_", "").replace(',', '.').replace("%", "") : s;
    }

    /** Name of what is wrong with the value ("number", "range", …), or null when only the server can tell. */
    public static String problem(SettingInfo s, String v) {
        String c = clean(s.type(), v), t = s.type();
        if (c.isEmpty()) return "string".equals(t) || "list".equals(t) ? null : "empty";
        if (number(t)) {
            double d;
            try {
                d = "int".equals(t) || "long".equals(t) ? Long.parseLong(c) : Double.parseDouble(c);
            } catch (NumberFormatException e) {
                return "number";
            }
            if (!Double.isFinite(d)) return "number";
            Double a = bound(s.min()), b = bound(s.max());
            return a != null && d < a || b != null && d > b ? "range" : null;
        }
        return switch (t) {
            case "bool" -> c.equals("true") || c.equals("false") ? null : "choice";
            case "enum" -> s.enumValues().contains(c) ? null : "choice";
            case "duration" -> DURATION.matcher(c.toLowerCase(Locale.ROOT)).matches() ? null : "duration";
            case "memory" -> MEMORY.matcher(c.toLowerCase(Locale.ROOT)).matches() ? null : "memory";
            default -> null;
        };
    }

    private static Double bound(String s) {
        try {
            return s == null || s.isEmpty() ? null : Double.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean same(SettingInfo s, String a, String b) {
        String x = clean(s.type(), a), y = clean(s.type(), b);
        if (x.equals(y)) return true;
        if (!number(s.type())) return false;
        try {
            return Double.parseDouble(x) == Double.parseDouble(y);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static String said(Say say, Num num, SettingInfo s, String v) {
        if (v == null) return Num.NONE;
        if (v.isEmpty()) return say.t("set.value.empty");
        if ("bool".equals(s.type())) return say.t("true".equals(v) ? "set.value.on" : "set.value.off");
        if (!v.matches("-?\\d+(\\.\\d+)?")) return v;
        String shown = v.contains(".") ? say.uk() ? v.replace('.', ',') : v : v.length() < 5 ? v : num.whole(Long.parseLong(v.length() > 18 ? "0" : v));
        if (v.length() > 18) shown = v;
        return "percentage".equals(s.type()) ? shown + "%" : s.unit() == null || s.unit().isEmpty() ? shown : shown + " " + num.unit(s.unit());
    }

    /** The panel's name, a translation that came with the addon, or the key itself. */
    public static String name(Say say, SettingInfo s) { return name(say, s.key(), s.langKey()); }

    public static String name(Say say, String key, String langKey) {
        String own = "set.name." + key;
        return say.has(own) ? say.t(own) : say.game(langKey, key);
    }

    public static String section(Say say, String id) { return say.or("set.section." + id, id); }

    /** Experiments and what nobody named come last. */
    public static int order(String section) {
        int i = ORDER.indexOf(section);
        return i >= 0 ? i : "experimental".equals(section) ? 99 : 50;
    }
}
