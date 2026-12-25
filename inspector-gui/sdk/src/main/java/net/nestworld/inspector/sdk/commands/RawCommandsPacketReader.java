package net.nestworld.inspector.sdk.commands;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.model.Source;

/**
 * Decodes the body of the vanilla 1.20.1 clientbound commands packet (the synced Brigadier graph) without any game
 * class. Used by tests and by protocol tools; inside the game the client mod reads the client's own dispatcher instead.
 *
 * <p>Layout: varint nodeCount; per node: byte flags (0x03 type 0 root / 1 literal / 2 argument, 0x04 executable,
 * 0x08 redirect, 0x10 suggestions), varint childCount + varint children, [varint redirect], [string name],
 * [varint parserId + properties], [string suggestions]; then varint rootIndex.
 *
 * <p>Limit: a parser id whose property layout is unknown stops decoding (the bytes after it cannot be located) —
 * {@link UnknownParserException} names it. On a real client this cannot happen (every installed mod registers its
 * serializer); in a protocol tool it means "add the layout" — never guess.
 */
public final class RawCommandsPacketReader {
    private RawCommandsPacketReader() {}

    /** Thrown when a parser's property layout is unknown. */
    public static final class UnknownParserException extends IOException {
        public final String parser;

        UnknownParserException(String parser) {
            super("unknown argument parser layout: " + parser);
            this.parser = parser;
        }
    }

    /**
     * @param body        packet body (without the packet id)
     * @param parserNames index = numeric parser id (from the Forge registry snapshot of
     *                    {@code minecraft:command_argument_type}, or {@link ArgumentCatalog#VANILLA_1_20_1})
     */
    public static CommandTree read(byte[] body, List<String> parserNames, long revision) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        int count = varint(in);
        if (count < 1 || count > 1_000_000) throw new IOException("node count " + count);
        List<CommandNode> nodes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int flags = in.readUnsignedByte();
            int type = flags & 3;
            int nc = varint(in);
            if (nc < 0 || nc > count) throw new IOException("children " + nc);
            List<Integer> ch = new ArrayList<>(nc);
            for (int c = 0; c < nc; c++) ch.add(varint(in));
            int redirect = (flags & 8) != 0 ? varint(in) : -1;
            String name = "";
            ArgumentSpec arg = null;
            NodeKind kind;
            if (type == 0) {
                kind = NodeKind.ROOT;
            } else if (type == 1) {
                kind = NodeKind.LITERAL;
                name = string(in);
            } else if (type == 2) {
                kind = NodeKind.ARGUMENT;
                name = string(in);
                int pid = varint(in);
                String parser = pid >= 0 && pid < parserNames.size() ? parserNames.get(pid) : "?" + pid;
                Map<String, String> props = properties(in, parser);
                String sugg = (flags & 0x10) != 0 ? string(in) : null;
                arg = new ArgumentSpec(parser, ArgumentCatalog.kindOf(parser, props), props, sugg);
            } else {
                throw new IOException("node type 3");
            }
            nodes.add(new CommandNode(i, kind, name, (flags & 4) != 0, ch, redirect, arg));
        }
        int root = varint(in);
        return new CommandTree(revision, nodes, root, Source.CLIENT, List.of());
    }

    private static Map<String, String> properties(DataInputStream in, String parser) throws IOException {
        Map<String, String> p = new LinkedHashMap<>();
        switch (parser) {
            case "brigadier:float" -> { int f = in.readUnsignedByte(); if ((f & 1) != 0) p.put("min", num(in.readFloat())); if ((f & 2) != 0) p.put("max", num(in.readFloat())); }
            case "brigadier:double" -> { int f = in.readUnsignedByte(); if ((f & 1) != 0) p.put("min", num(in.readDouble())); if ((f & 2) != 0) p.put("max", num(in.readDouble())); }
            case "brigadier:integer" -> { int f = in.readUnsignedByte(); if ((f & 1) != 0) p.put("min", Integer.toString(in.readInt())); if ((f & 2) != 0) p.put("max", Integer.toString(in.readInt())); }
            case "brigadier:long" -> { int f = in.readUnsignedByte(); if ((f & 1) != 0) p.put("min", Long.toString(in.readLong())); if ((f & 2) != 0) p.put("max", Long.toString(in.readLong())); }
            case "brigadier:string" -> {
                int m = varint(in);
                p.put("mode", m == 0 ? "word" : m == 1 ? "phrase" : "greedy");
            }
            case "minecraft:entity" -> { int f = in.readUnsignedByte(); p.put("single", Boolean.toString((f & 1) != 0)); p.put("playersOnly", Boolean.toString((f & 2) != 0)); }
            case "minecraft:score_holder" -> { int f = in.readUnsignedByte(); p.put("multiple", Boolean.toString((f & 1) != 0)); }
            case "minecraft:time" -> p.put("min", Integer.toString(in.readInt()));
            case "minecraft:resource_or_tag", "minecraft:resource_or_tag_key", "minecraft:resource", "minecraft:resource_key" ->
                    p.put("registry", string(in));
            case "forge:enum" -> p.put("enumClass", string(in));
            default -> {
                if (!ArgumentCatalog.knownLayout(parser)) throw new UnknownParserException(parser);
                // every other known parser has no properties
            }
        }
        return p;
    }

    private static String num(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d);
    }

    static int varint(DataInputStream in) throws IOException {
        int n = 0, s = 0, b;
        do {
            b = in.readUnsignedByte();
            n |= (b & 0x7f) << s;
            s += 7;
            if (s > 35) throw new IOException("varint too long");
        } while ((b & 0x80) != 0);
        return n;
    }

    static String string(DataInputStream in) throws IOException {
        int len = varint(in);
        if (len < 0 || len > 32767 * 4) throw new IOException("string length " + len);
        byte[] b = in.readNBytes(len);
        if (b.length != len) throw new IOException("eof in string");
        return new String(b, StandardCharsets.UTF_8);
    }
}
