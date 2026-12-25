package net.nestworld.inspector.sdk.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal strict JSON reader/writer (RFC 8259 subset: no comments). Objects → LinkedHashMap, arrays → ArrayList,
 * numbers → Double (Long when integral and exact), true/false → Boolean, null → null. Depth ≤ 64. The SDK has no
 * third-party dependency on purpose (laptop build = JDK only).
 */
public final class Json {
    private Json() {}

    public static Object parse(String s) {
        Json.P p = new Json.P(s);
        p.ws();
        Object v = p.value(0);
        p.ws();
        if (p.i != s.length()) throw p.err("trailing characters");
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object o) {
        if (!(o instanceof Map)) throw new IllegalArgumentException("expected an object");
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> arr(Object o) {
        if (o == null) return List.of();
        if (!(o instanceof List)) throw new IllegalArgumentException("expected an array");
        return (List<Object>) o;
    }

    public static String str(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? null : String.valueOf(v);
    }

    public static List<String> strings(Map<String, Object> m, String k) {
        List<String> out = new ArrayList<>();
        for (Object o : arr(m.get(k))) out.add(String.valueOf(o));
        return out;
    }

    private static final class P {
        final String s;
        int i;

        P(String s) { this.s = s; }

        IllegalArgumentException err(String m) { return new IllegalArgumentException("JSON " + m + " at " + i); }

        void ws() { while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) i++; }

        Object value(int depth) {
            if (depth > 64) throw err("too deep");
            if (i >= s.length()) throw err("unexpected end");
            char c = s.charAt(i);
            switch (c) {
                case '{': {
                    i++;
                    Map<String, Object> m = new LinkedHashMap<>();
                    ws();
                    if (peek('}')) { i++; return m; }
                    while (true) {
                        ws();
                        if (!peek('"')) throw err("expected key");
                        String k = string();
                        ws();
                        expect(':');
                        ws();
                        if (m.containsKey(k)) throw err("duplicate key " + k);
                        m.put(k, value(depth + 1));
                        ws();
                        if (peek(',')) { i++; continue; }
                        expect('}');
                        return m;
                    }
                }
                case '[': {
                    i++;
                    List<Object> l = new ArrayList<>();
                    ws();
                    if (peek(']')) { i++; return l; }
                    while (true) {
                        ws();
                        l.add(value(depth + 1));
                        ws();
                        if (peek(',')) { i++; continue; }
                        expect(']');
                        return l;
                    }
                }
                case '"':
                    return string();
                case 't': lit("true"); return Boolean.TRUE;
                case 'f': lit("false"); return Boolean.FALSE;
                case 'n': lit("null"); return null;
                default:
                    return number();
            }
        }

        boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }

        void expect(char c) {
            if (!peek(c)) throw err("expected '" + c + "'");
            i++;
        }

        void lit(String w) {
            if (!s.startsWith(w, i)) throw err("expected " + w);
            i += w.length();
        }

        Object number() {
            int st = i;
            if (peek('-')) i++;
            while (i < s.length() && "0123456789.eE+-".indexOf(s.charAt(i)) >= 0) i++;
            String t = s.substring(st, i);
            if (t.isEmpty() || t.equals("-")) throw err("bad value");
            try {
                double d = Double.parseDouble(t);
                if (t.indexOf('.') < 0 && t.indexOf('e') < 0 && t.indexOf('E') < 0) {
                    try { return Long.parseLong(t); } catch (NumberFormatException e) { return d; }
                }
                return d;
            } catch (NumberFormatException e) {
                throw err("bad number");
            }
        }

        String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw err("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c < 0x20) throw err("control char in string");
                if (c != '\\') { b.append(c); continue; }
                if (i >= s.length()) throw err("bad escape");
                char e = s.charAt(i++);
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw err("bad \\u");
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default: throw err("bad escape \\" + e);
                }
            }
        }
    }

    /** Writes JSON (pretty when indent &gt; 0). Supports Map, Iterable, String, Number, Boolean, null, arrays of double. */
    public static String write(Object o, int indent) {
        StringBuilder b = new StringBuilder();
        write(b, o, indent, 0);
        return b.toString();
    }

    private static void nl(StringBuilder b, int indent, int level) {
        if (indent <= 0) return;
        b.append('\n');
        for (int k = 0; k < indent * level; k++) b.append(' ');
    }

    private static void write(StringBuilder b, Object o, int indent, int level) {
        if (o == null) { b.append("null"); return; }
        if (o instanceof String str) { quote(b, str); return; }
        if (o instanceof Boolean) { b.append(o); return; }
        if (o instanceof Double d) {
            if (d.isNaN() || d.isInfinite()) b.append("null"); else if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append(d.longValue()); else b.append(d);
            return;
        }
        if (o instanceof Float f) { write(b, f.doubleValue(), indent, level); return; }
        if (o instanceof Number) { b.append(o); return; }
        if (o instanceof double[] arr) {
            List<Object> l = new ArrayList<>();
            for (double d : arr) l.add(d);
            write(b, l, indent, level);
            return;
        }
        if (o instanceof Map<?, ?> m) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) b.append(',');
                first = false;
                nl(b, indent, level + 1);
                quote(b, String.valueOf(e.getKey()));
                b.append(indent > 0 ? ": " : ":");
                write(b, e.getValue(), indent, level + 1);
            }
            if (!m.isEmpty()) nl(b, indent, level);
            b.append('}');
            return;
        }
        if (o instanceof Iterable<?> it) {
            b.append('[');
            boolean first = true;
            for (Object x : it) {
                if (!first) b.append(',');
                first = false;
                nl(b, indent, level + 1);
                write(b, x, indent, level + 1);
            }
            if (!first) nl(b, indent, level);
            b.append(']');
            return;
        }
        quote(b, String.valueOf(o));
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
                }
            }
        }
        b.append('"');
    }
}
