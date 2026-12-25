package net.nestworld.inspector.sdk.network;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Inspector frame codec, byte-identical to the Core's InspectorWire and the client mod's Wire (golden vector in the
 * tests): byte frameVersion=1, byte flags (bit0 gzip), UTF type (1..32), int schema, NBT body (gzip when &gt; 8 KiB).
 */
public final class Frames {
    private Frames() {}

    public static final int FRAME_VERSION = 1, FLAG_GZIP = 1, MAX_TYPE_LEN = 32, GZIP_ABOVE = 8 * 1024, MAX_C2S_BYTES = 8 * 1024;
    public static final long MAX_S2C_NBT = 8L * 1024 * 1024;
    public static final int SCHEMA = 1;

    public record Frame(String type, int schema, Map<String, Object> body) {}

    public static byte[] encode(String type, int schema, Map<String, Object> body, int maxBytes) throws IOException {
        if (type == null || type.isEmpty() || type.length() > MAX_TYPE_LEN) throw new IOException("bad type");
        ByteArrayOutputStream raw = new ByteArrayOutputStream(256);
        Nbt.writeRoot(body == null ? Map.of() : body, new DataOutputStream(raw));
        boolean gzip = raw.size() > GZIP_ABOVE;
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.size() + 64);
        DataOutputStream d = new DataOutputStream(out);
        d.writeByte(FRAME_VERSION);
        d.writeByte(gzip ? FLAG_GZIP : 0);
        d.writeUTF(type);
        d.writeInt(schema);
        if (gzip) {
            try (GZIPOutputStream z = new GZIPOutputStream(out, 8192)) {
                raw.writeTo(z);
            }
        } else {
            raw.writeTo(out);
        }
        d.flush();
        if (out.size() > maxBytes) throw new IOException("frame " + out.size() + " > " + maxBytes);
        return out.toByteArray();
    }

    public static Frame decode(byte[] data, long nbtLimit) throws IOException {
        if (data == null || data.length < 8) throw new IOException("short frame");
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(data));
        int version = d.readUnsignedByte();
        if (version != FRAME_VERSION) throw new IOException("frame version " + version);
        int flags = d.readUnsignedByte();
        String type = d.readUTF();
        if (type.isEmpty() || type.length() > MAX_TYPE_LEN) throw new IOException("bad type");
        int schema = d.readInt();
        InputStream body = (flags & FLAG_GZIP) != 0 ? new GZIPInputStream(d, 8192) : d;
        try {
            return new Frame(type, schema, Nbt.readRoot(new DataInputStream(body), nbtLimit));
        } catch (RuntimeException e) {
            throw new IOException("bad body: " + e.getMessage(), e);
        }
    }
}
