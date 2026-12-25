package net.nestworld.inspector.sdk.network;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java NBT (Minecraft "named binary tag", the body format of Inspector frames) — no game classes.
 * Mapping: compound ↔ {@code Map<String,Object>} (insertion order kept), byte ↔ Byte (booleans are bytes),
 * short ↔ Short, int ↔ Integer, long ↔ Long, float ↔ Float, double ↔ Double, string ↔ String, byte[]/int[]/long[]
 * arrays, list ↔ {@link NbtList}. Reading is strict and bounded (depth ≤ 32, accounted bytes ≤ limit, lengths checked
 * before allocation) like the Core's InspectorNbt: malformed input is an IOException, never a crash.
 */
public final class Nbt {
    private Nbt() {}

    public static final byte END = 0, BYTE = 1, SHORT = 2, INT = 3, LONG = 4, FLOAT = 5, DOUBLE = 6, BYTE_ARRAY = 7, STRING = 8, LIST = 9,
            COMPOUND = 10, INT_ARRAY = 11, LONG_ARRAY = 12;
    public static final int MAX_DEPTH = 32;

    /** A typed list (element type matters for the wire format). */
    public record NbtList(byte elementType, List<Object> items) {
        public NbtList {
            items = List.copyOf(items);
        }

        public static NbtList ofStrings(List<String> s) { return new NbtList(s.isEmpty() ? END : STRING, new ArrayList<>(s)); }

        public static NbtList ofCompounds(List<Map<String, Object>> c) { return new NbtList(c.isEmpty() ? END : COMPOUND, new ArrayList<>(c)); }
    }

    // ------------------------------------------------------------------ write

    /** Writes a root compound with an empty name (NbtIo.write layout). */
    public static void writeRoot(Map<String, Object> root, DataOutputStream out) throws IOException {
        out.writeByte(COMPOUND);
        out.writeUTF("");
        writeCompound(root, out, 0);
    }

    private static void writeCompound(Map<String, Object> m, DataOutputStream out, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("too deep");
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getValue() == null) continue;
            byte t = typeOf(e.getValue());
            out.writeByte(t);
            out.writeUTF(e.getKey());
            writePayload(t, e.getValue(), out, depth);
        }
        out.writeByte(END);
    }

    static byte typeOf(Object v) {
        if (v instanceof Byte || v instanceof Boolean) return BYTE;
        if (v instanceof Short) return SHORT;
        if (v instanceof Integer) return INT;
        if (v instanceof Long) return LONG;
        if (v instanceof Float) return FLOAT;
        if (v instanceof Double) return DOUBLE;
        if (v instanceof byte[]) return BYTE_ARRAY;
        if (v instanceof String) return STRING;
        if (v instanceof NbtList) return LIST;
        if (v instanceof Map) return COMPOUND;
        if (v instanceof int[]) return INT_ARRAY;
        if (v instanceof long[]) return LONG_ARRAY;
        throw new IllegalArgumentException("not an NBT value: " + v.getClass());
    }

    @SuppressWarnings("unchecked")
    private static void writePayload(byte t, Object v, DataOutputStream out, int depth) throws IOException {
        switch (t) {
            case BYTE -> out.writeByte(v instanceof Boolean b ? (b ? 1 : 0) : (Byte) v);
            case SHORT -> out.writeShort((Short) v);
            case INT -> out.writeInt((Integer) v);
            case LONG -> out.writeLong((Long) v);
            case FLOAT -> out.writeFloat((Float) v);
            case DOUBLE -> out.writeDouble((Double) v);
            case BYTE_ARRAY -> { byte[] a = (byte[]) v; out.writeInt(a.length); out.write(a); }
            case STRING -> out.writeUTF((String) v);
            case LIST -> {
                NbtList l = (NbtList) v;
                out.writeByte(l.items().isEmpty() ? END : l.elementType());
                out.writeInt(l.items().size());
                for (Object o : l.items()) {
                    if (typeOf(o) != l.elementType()) throw new IOException("mixed list");
                    writePayload(l.elementType(), o, out, depth + 1);
                }
            }
            case COMPOUND -> writeCompound((Map<String, Object>) v, out, depth + 1);
            case INT_ARRAY -> { int[] a = (int[]) v; out.writeInt(a.length); for (int x : a) out.writeInt(x); }
            case LONG_ARRAY -> { long[] a = (long[]) v; out.writeInt(a.length); for (long x : a) out.writeLong(x); }
            default -> throw new IOException("type " + t);
        }
    }

    // ------------------------------------------------------------------ read

    private static final class Budget {
        long left;

        Budget(long limit) { left = limit; }

        void take(long n) throws IOException {
            left -= n;
            if (left < 0) throw new IOException("NBT larger than the limit");
        }
    }

    /** Reads a root compound (any root name). */
    public static Map<String, Object> readRoot(DataInputStream in, long limit) throws IOException {
        Budget b = new Budget(limit);
        int t = in.readUnsignedByte();
        if (t != COMPOUND) throw new IOException("root is not a compound: " + t);
        String name = in.readUTF();
        b.take(28 + 2L * name.length());
        return readCompound(in, b, 0);
    }

    private static Map<String, Object> readCompound(DataInputStream in, Budget b, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("NBT too deep");
        b.take(48);
        Map<String, Object> m = new LinkedHashMap<>();
        while (true) {
            int t = in.readUnsignedByte();
            if (t == END) return m;
            String k = in.readUTF();
            b.take(28 + 2L * k.length());
            m.put(k, readPayload((byte) t, in, b, depth));
        }
    }

    private static Object readPayload(byte t, DataInputStream in, Budget b, int depth) throws IOException {
        switch (t) {
            case BYTE: b.take(9); return in.readByte();
            case SHORT: b.take(10); return in.readShort();
            case INT: b.take(12); return in.readInt();
            case LONG: b.take(16); return in.readLong();
            case FLOAT: b.take(12); return in.readFloat();
            case DOUBLE: b.take(16); return in.readDouble();
            case BYTE_ARRAY: {
                int n = in.readInt();
                if (n < 0) throw new IOException("negative length");
                b.take(24 + (long) n);
                byte[] a = in.readNBytes(n);
                if (a.length != n) throw new IOException("eof");
                return a;
            }
            case STRING: {
                String s = in.readUTF();
                b.take(36 + 2L * s.length());
                return s;
            }
            case LIST: {
                int et = in.readUnsignedByte();
                int n = in.readInt();
                if (n < 0) throw new IOException("negative length");
                if (et == END && n > 0) throw new IOException("list of END with elements");
                if (et > LONG_ARRAY) throw new IOException("bad list type " + et);
                b.take(37 + 4L * n);
                List<Object> l = new ArrayList<>(Math.min(n, 1024));
                for (int i = 0; i < n; i++) l.add(readPayload((byte) et, in, b, depth + 1));
                return new NbtList((byte) et, l);
            }
            case COMPOUND: return readCompound(in, b, depth + 1);
            case INT_ARRAY: {
                int n = in.readInt();
                if (n < 0) throw new IOException("negative length");
                b.take(24 + 4L * n);
                int[] a = new int[n];
                for (int i = 0; i < n; i++) a[i] = in.readInt();
                return a;
            }
            case LONG_ARRAY: {
                int n = in.readInt();
                if (n < 0) throw new IOException("negative length");
                b.take(24 + 8L * n);
                long[] a = new long[n];
                for (int i = 0; i < n; i++) a[i] = in.readLong();
                return a;
            }
            default:
                throw new IOException("bad tag type " + t);
        }
    }

    // ------------------------------------------------------------------ lenient getters (missing → neutral/unknown)

    @SuppressWarnings("unchecked")
    public static Map<String, Object> compound(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof Map ? (Map<String, Object>) v : Map.of();
    }

    public static boolean has(Map<String, Object> m, String k) { return m.get(k) != null; }

    public static String str(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof String s ? s : "";
    }

    /** Number or NaN when absent / not a number. */
    public static double num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    public static int i(Map<String, Object> m, String k, int dflt) {
        Object v = m.get(k);
        return v instanceof Number n ? n.intValue() : dflt;
    }

    public static long l(Map<String, Object> m, String k, long dflt) {
        Object v = m.get(k);
        return v instanceof Number n ? n.longValue() : dflt;
    }

    public static boolean bool(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof Number n && n.intValue() != 0;
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> compounds(Map<String, Object> m, String k) {
        Object v = m.get(k);
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof NbtList l) for (Object o : l.items()) if (o instanceof Map) out.add((Map<String, Object>) o);
        return out;
    }

    public static List<String> strings(Map<String, Object> m, String k) {
        Object v = m.get(k);
        List<String> out = new ArrayList<>();
        if (v instanceof NbtList l) for (Object o : l.items()) if (o instanceof String s) out.add(s);
        return out;
    }

    public static int[] ints(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof int[] a ? a : new int[0];
    }
}
