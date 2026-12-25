package net.nestworld.inspector.net;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/**
 * Client copy of the Core's frame codec (net.nestworld.inspect.InspectorWire; docs/contracts/InspectorProtocol.md
 * "Frame"). Kept byte-identical; both sides assert the same golden vector in their tests. No compile dependency on
 * the Core by design.
 */
public final class Wire {
    private Wire() {}

    public static final String CHANNEL_NAMESPACE = "nestworld", CHANNEL_PATH = "inspect", CHANNEL_VERSION = "1";
    public static final int FRAME_VERSION = 1, FLAG_GZIP = 1, MAX_TYPE_LEN = 32, GZIP_ABOVE = 8 * 1024;
    /** In-band protocol range this client speaks. */
    public static final int PROTOCOL_MIN = 1, PROTOCOL = 2;   // v2 server = v1 + additions; the legacy model ignores them
    public static final int MAX_C2S_BYTES = 8 * 1024;
    public static final long MAX_S2C_NBT = 8L * 1024 * 1024;
    public static final int SCHEMA = 1;

    public record Frame(String type, int schema, CompoundTag body) {}

    public static byte[] encode(String type, int schema, CompoundTag body, int maxBytes) throws IOException {
        if (type == null || type.isEmpty() || type.length() > MAX_TYPE_LEN) throw new IOException("bad type");
        CompoundTag b = body == null ? new CompoundTag() : body;
        ByteArrayOutputStream raw = new ByteArrayOutputStream(256);
        NbtIo.write(b, new DataOutputStream(raw));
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
        InputStream bodyIn = (flags & FLAG_GZIP) != 0 ? new GZIPInputStream(d, 8192) : d;
        try {
            // not NbtIo.read: its error path builds a CrashReport (SystemReport runs lshw) — seconds per bad frame
            return new Frame(type, schema, SafeNbt.read(new DataInputStream(bodyIn), nbtLimit));
        } catch (RuntimeException e) {
            throw new IOException("bad body: " + e.getMessage(), e);
        }
    }
}
