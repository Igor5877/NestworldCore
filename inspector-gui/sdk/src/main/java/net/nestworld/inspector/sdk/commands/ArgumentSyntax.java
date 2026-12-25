package net.nestworld.inspector.sdk.commands;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * INS-021 local syntax rules per argument kind: how much input an argument consumes and whether a token is well
 * formed. A PRE-check for forms and previews only — it never runs anything, and the server's own parser decides
 * (e.g. whether a selector matches, whether a block id exists). Unknown kinds accept any non-empty text. Pure; since
 * SDK 0.2.0.
 */
public final class ArgumentSyntax {
    private ArgumentSyntax() {}

    public static final List<String> COLORS = List.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold",
            "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white", "reset");
    public static final List<String> GAMEMODES = List.of("survival", "creative", "adventure", "spectator");
    public static final List<String> HEIGHTMAPS = List.of("world_surface", "motion_blocking", "motion_blocking_no_leaves", "ocean_floor");
    public static final List<String> ANCHORS = List.of("feet", "eyes");
    public static final List<String> MIRRORS = List.of("none", "front_back", "left_right");
    public static final List<String> ROTATIONS = List.of("none", "clockwise_90", "180", "counterclockwise_90");
    public static final List<String> OPERATIONS = List.of("=", "+=", "-=", "*=", "/=", "%=", "<", ">", "><");

    private static final Pattern INT = Pattern.compile("-?\\d+");
    private static final Pattern NUM = Pattern.compile("-?(\\d+\\.?\\d*|\\.\\d+)");
    private static final Pattern WORD = Pattern.compile("[0-9A-Za-z_\\-.+]+");
    private static final Pattern RES = Pattern.compile("#?([a-z0-9_.-]+:)?[a-z0-9_./-]+");
    private static final Pattern UUID = Pattern.compile("[0-9a-fA-F]{1,8}-[0-9a-fA-F]{1,4}-[0-9a-fA-F]{1,4}-[0-9a-fA-F]{1,4}-[0-9a-fA-F]{1,12}");
    private static final Pattern PLAYER = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern RANGE = Pattern.compile("(-?\\d*\\.?\\d+)?(\\.\\.)?(-?\\d*\\.?\\d+)?");

    /** Fixed values of a kind (for choice widgets); empty when the values are dynamic or free. */
    public static List<String> choices(ArgumentKind k) {
        return switch (k) {
            case BOOLEAN -> List.of("true", "false");
            case COLOR -> COLORS;
            case GAMEMODE -> GAMEMODES;
            case HEIGHTMAP -> HEIGHTMAPS;
            case ENTITY_ANCHOR -> ANCHORS;
            case TEMPLATE_MIRROR -> MIRRORS;
            case TEMPLATE_ROTATION -> ROTATIONS;
            case OPERATION -> OPERATIONS;
            default -> List.of();
        };
    }

    /** Index after the input this kind consumes starting at {@code i} (≥ i; = i when nothing can be consumed). */
    public static int consume(ArgumentKind k, String s, int i) {
        switch (k) {
            case GREEDY_STRING, MESSAGE:
                return s.length();
            case QUOTABLE_STRING:
                if (i < s.length() && (s.charAt(i) == '"' || s.charAt(i) == '\'')) return quoted(s, i);
                return word(s, i);
            case BLOCK_POS, VEC3:
                return words(s, i, 3);
            case VEC2, COLUMN_POS, ROTATION:
                return words(s, i, 2);
            case ENTITY, PLAYER, GAME_PROFILE, SCORE_HOLDER:
                return selector(s, i);
            case NBT_COMPOUND, NBT_TAG, TEXT_COMPONENT, BLOCK_STATE, BLOCK_PREDICATE, ITEM, ITEM_PREDICATE, NBT_PATH, PARTICLE:
                return balanced(s, i);
            default:
                return word(s, i);
        }
    }

    /** Null when the token is well formed for the kind (bounds from {@code props}), else the reason. */
    public static String check(ArgumentKind k, Map<String, String> props, String tok) {
        if (tok.isEmpty()) return "value missing";
        String min = props == null ? null : props.get("min"), max = props == null ? null : props.get("max");
        switch (k) {
            case BOOLEAN: return tok.equals("true") || tok.equals("false") ? null : "must be true or false";
            case INTEGER: case LONG: {
                if (!INT.matcher(tok).matches()) return "must be a whole number";
                try {
                    long v = Long.parseLong(tok);
                    if (min != null && v < Double.parseDouble(min)) return "must be ≥ " + min;
                    if (max != null && v > Double.parseDouble(max)) return "must be ≤ " + max;
                } catch (NumberFormatException e) {
                    return "number out of range";
                }
                return null;
            }
            case FLOAT: case DOUBLE: {
                if (!NUM.matcher(tok).matches()) return "must be a number";
                double v = Double.parseDouble(tok);
                if (min != null && v < Double.parseDouble(min)) return "must be ≥ " + min;
                if (max != null && v > Double.parseDouble(max)) return "must be ≤ " + max;
                return null;
            }
            case WORD: return WORD.matcher(tok).matches() ? null : "one word without spaces or special characters";
            case QUOTABLE_STRING:
                if (tok.startsWith("\"") || tok.startsWith("'")) return tok.length() >= 2 && tok.charAt(tok.length() - 1) == tok.charAt(0) ? null : "unclosed quote";
                return WORD.matcher(tok).matches() ? null : "use quotes for text with spaces or special characters";
            case BLOCK_POS: return coords(tok, 3, true, true);
            case VEC3: return coords(tok, 3, false, true);
            case COLUMN_POS: return coords(tok, 2, true, false);
            case VEC2: case ROTATION: return coords(tok, 2, false, false);
            case ANGLE: return tok.matches("~?(-?\\d*\\.?\\d+)?") && !tok.isEmpty() ? null : "an angle (number or ~)";
            case SWIZZLE: return tok.matches("[xyz]{1,3}") && tok.chars().distinct().count() == tok.length() ? null : "a combination of x, y, z";
            case COLOR: case GAMEMODE: case HEIGHTMAP: case ENTITY_ANCHOR: case TEMPLATE_MIRROR: case TEMPLATE_ROTATION: case OPERATION:
                return choices(k).contains(tok) ? null : "one of " + choices(k);
            case TIME: {
                if (!tok.matches("\\d*\\.?\\d+[dst]?")) return "a time like 20, 5s, 2d (t = ticks, s = seconds, d = days)";
                if (min != null) {
                    double v = Double.parseDouble(tok.replaceAll("[dst]$", ""));
                    double ticks = tok.endsWith("d") ? v * 24000 : tok.endsWith("s") ? v * 20 : v;
                    if (ticks < Double.parseDouble(min)) return "must be at least " + min + " ticks";
                }
                return null;
            }
            case UUID: return UUID.matcher(tok).matches() ? null : "a UUID like 01234567-89ab-cdef-0123-456789abcdef";
            case RESOURCE_LOCATION: case DIMENSION: return RES.matcher(tok).matches() && !tok.startsWith("#") ? null : "an id like namespace:path (lower case)";
            case FUNCTION: case RESOURCE: return RES.matcher(tok).matches() ? null : "an id like namespace:path, or #namespace:tag";
            case MOD_ID: return tok.matches("[a-z][a-z0-9_]{1,63}") ? null : "a mod id (lower case)";
            case INT_RANGE: case FLOAT_RANGE: return RANGE.matcher(tok).matches() && !tok.equals("..") ? null : "a value or range like 5, 1..10, ..3";
            case ENTITY: case PLAYER: case GAME_PROFILE: case SCORE_HOLDER: return selectorCheck(k, props, tok);
            case NBT_COMPOUND: return tok.startsWith("{") && balancedOk(tok) ? null : "an NBT compound in { }";
            case NBT_TAG: case NBT_PATH: case TEXT_COMPONENT: case BLOCK_STATE: case BLOCK_PREDICATE: case ITEM: case ITEM_PREDICATE: case PARTICLE:
                return balancedOk(tok) ? null : "unbalanced brackets or quotes";
            default: return null;   // unknown / free kinds: the server decides
        }
    }

    private static String coords(String tok, int n, boolean ints, boolean localAllowed) {
        String[] p = tok.trim().split("\\s+");
        if (p.length != n) return "needs " + n + " coordinates";
        int local = 0;
        for (String c : p) {
            if (c.startsWith("^")) {
                if (!localAllowed) return "local coordinates (^) are not allowed here";
                local++;
                if (!c.substring(1).isEmpty() && !NUM.matcher(c.substring(1)).matches()) return "bad coordinate " + c;
            } else if (c.startsWith("~")) {
                if (!c.substring(1).isEmpty() && !NUM.matcher(c.substring(1)).matches()) return "bad coordinate " + c;
            } else if (!(ints ? INT : NUM).matcher(c).matches()) {
                return "bad coordinate " + c + (ints ? " (whole numbers or ~)" : "");
            }
        }
        if (local != 0 && local != n) return "cannot mix local (^) and world coordinates";
        return null;
    }

    private static String selectorCheck(ArgumentKind k, Map<String, String> props, String tok) {
        if (tok.startsWith("@")) {
            if (tok.length() < 2 || "parse".indexOf(tok.charAt(1)) < 0) return "selector must be @p, @a, @r, @s or @e";
            String rest = tok.substring(2);
            if (!rest.isEmpty() && !(rest.startsWith("[") && rest.endsWith("]") && balancedOk(rest))) return "bad selector arguments";
            boolean single = props != null && "true".equals(props.get("single")) || k == ArgumentKind.PLAYER && props != null && "true".equals(props.get("single"));
            char c = tok.charAt(1);
            if (single && (c == 'a' || c == 'e') && !rest.replace(" ", "").contains("limit=1")) return "only one entity is allowed here";
            boolean players = props != null && "true".equals(props.get("playersOnly"));
            if (players && c == 'e' && !rest.replace(" ", "").contains("type=player") && !rest.replace(" ", "").contains("type=minecraft:player")) {
                return "only players are allowed here";
            }
            return null;
        }
        if (k == ArgumentKind.SCORE_HOLDER && tok.equals("*")) return null;
        if (PLAYER.matcher(tok).matches() || UUID.matcher(tok).matches()) return null;
        return k == ArgumentKind.SCORE_HOLDER && !tok.contains(" ") ? null : "a player name, a UUID or a selector";
    }

    private static int word(String s, int i) {
        int e = s.indexOf(' ', i);
        return e < 0 ? s.length() : e;
    }

    private static int words(String s, int i, int n) {
        int p = i;
        for (int k = 0; k < n; k++) {
            if (k > 0) {
                if (p >= s.length() || s.charAt(p) != ' ') return p;
                p++;
            }
            p = word(s, p);
        }
        return p;
    }

    private static int quoted(String s, int i) {
        char q = s.charAt(i);
        for (int j = i + 1; j < s.length(); j++) {
            if (s.charAt(j) == '\\') { j++; continue; }
            if (s.charAt(j) == q) return j + 1;
        }
        return s.length();
    }

    /** Consumes a token that may contain [ ] { } ( ) and quoted text with spaces (selectors, NBT, block states). */
    private static int balanced(String s, int i) {
        int depth = 0;
        for (int j = i; j < s.length(); j++) {
            char c = s.charAt(j);
            if (c == '"' || c == '\'') { j = quoted(s, j) - 1; continue; }
            if (c == '[' || c == '{' || c == '(') depth++;
            else if (c == ']' || c == '}' || c == ')') depth--;
            else if (c == ' ' && depth <= 0) return j;
        }
        return s.length();
    }

    private static int selector(String s, int i) {
        if (i < s.length() && s.charAt(i) == '@') return balanced(s, i);
        return word(s, i);
    }

    private static boolean balancedOk(String t) {
        java.util.ArrayDeque<Character> st = new java.util.ArrayDeque<>();
        for (int j = 0; j < t.length(); j++) {
            char c = t.charAt(j);
            if (c == '"' || c == '\'') {
                int e = quoted(t, j);
                if (e >= t.length() && (e - 1 <= j || t.charAt(e - 1) != c)) return false;
                j = e - 1;
                continue;
            }
            if (c == '[' || c == '{' || c == '(') st.push(c);
            else if (c == ']' || c == '}' || c == ')') {
                if (st.isEmpty()) return false;
                char o = st.pop();
                if (o == '[' && c != ']' || o == '{' && c != '}' || o == '(' && c != ')') return false;
            }
        }
        return st.isEmpty();
    }
}
