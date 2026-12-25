package net.nestworld.inspector.gui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Just enough JSON for the language files and the font description. */
final class TinyJson {
    private final String s;
    private int i;

    private TinyJson(String s) { this.s = s; }

    static Object parse(String s) {
        TinyJson j = new TinyJson(s);
        Object o = j.value();
        j.space();
        if (j.i != s.length()) throw new IllegalArgumentException("text after the end at " + j.i);
        return o;
    }

    private void space() { while (i < s.length() && s.charAt(i) <= ' ') i++; }

    private Object value() {
        space();
        char c = s.charAt(i);
        if (c == '{') {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;
            space();
            if (s.charAt(i) == '}') { i++; return m; }
            while (true) {
                space();
                String k = string();
                space();
                expect(':');
                if (m.put(k, value()) != null) throw new IllegalArgumentException("twice: " + k);
                space();
                if (s.charAt(i) == ',') { i++; continue; }
                expect('}');
                return m;
            }
        }
        if (c == '[') {
            List<Object> l = new ArrayList<>();
            i++;
            space();
            if (s.charAt(i) == ']') { i++; return l; }
            while (true) {
                l.add(value());
                space();
                if (s.charAt(i) == ',') { i++; continue; }
                expect(']');
                return l;
            }
        }
        if (c == '"') return string();
        int from = i;
        while (i < s.length() && "+-.0123456789abcdefghijklmnopqrstuvwxyzE".indexOf(s.charAt(i)) >= 0) i++;
        String w = s.substring(from, i);
        return switch (w) { case "true" -> true; case "false" -> false; case "null" -> null; default -> Double.valueOf(w); };
    }

    private void expect(char c) {
        if (s.charAt(i) != c) throw new IllegalArgumentException("expected " + c + " at " + i);
        i++;
    }

    private String string() {
        expect('"');
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            char e = s.charAt(i++);
            switch (e) {
                case 'n' -> b.append('\n');
                case 't' -> b.append('\t');
                case 'r' -> b.append('\r');
                case 'b' -> b.append('\b');
                case 'f' -> b.append('\f');
                case 'u' -> { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                default -> b.append(e);
            }
        }
    }
}
