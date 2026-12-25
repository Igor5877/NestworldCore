package net.nestworld.inspector.gui.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A command's syntax ({@code nestworld status <dimension> full}) in pieces, and the line that they make. */
public record Syntax(String text, List<String> tokens) {
    public static Syntax of(String syntax) {
        List<String> l = new ArrayList<>();
        int i = 0, n = syntax.length();
        while (i < n) {
            if (syntax.charAt(i) == ' ') { i++; continue; }
            int e = syntax.charAt(i) == '<' ? syntax.indexOf('>', i) + 1 : syntax.indexOf(' ', i);
            if (e <= 0) e = n;
            l.add(syntax.substring(i, e));
            i = e;
        }
        return new Syntax(syntax, List.copyOf(l));
    }

    public boolean argument(int i) { String s = tokens.get(i); return s.length() > 2 && s.startsWith("<") && s.endsWith(">"); }

    public String name(int i) { String s = tokens.get(i); return argument(i) ? s.substring(1, s.length() - 1) : s; }

    /** The first argument without a value, or -1 when the line is complete. */
    public int missing(java.util.function.IntFunction<String> value) {
        for (int i = 0; i < tokens.size(); i++) if (argument(i) && value.apply(i).isBlank()) return i;
        return -1;
    }

    /** The words before piece {@code end}, with values in place of arguments; stops at the first empty value. */
    public String line(int end, java.util.function.IntFunction<String> value) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < end; i++) {
            String s = argument(i) ? value.apply(i).trim() : tokens.get(i);
            if (s.isEmpty()) break;
            b.append(b.length() == 0 ? "" : " ").append(s);
        }
        return b.toString();
    }

    /**
     * Does this command still fit what was typed? {@code matched} is the part that was understood (in canonical form),
     * {@code rest} the unfinished word after it.
     */
    public boolean continues(String matched, String rest) {
        if (matched.isEmpty()) return tokens.isEmpty() || tokens.get(0).toLowerCase(Locale.ROOT).startsWith(rest.toLowerCase(Locale.ROOT));
        if (!text.startsWith(matched)) return false;
        if (text.length() == matched.length()) return rest.isEmpty();
        if (text.charAt(matched.length()) != ' ') return false;
        String next = text.substring(matched.length() + 1);
        return rest.isEmpty() || next.startsWith("<") || next.toLowerCase(Locale.ROOT).startsWith(rest.toLowerCase(Locale.ROOT));
    }
}
