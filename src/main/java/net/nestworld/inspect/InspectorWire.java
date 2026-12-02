package net.nestworld.inspect;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/**
 * Frame codec of the inspector channel (docs/contracts/InspectorProtocol.md "Frame"). Pure: no Forge, no server.
 *
 * <pre>
 * byte   frameVersion   = 1
 * byte   flags          bit0 = body is gzip-compressed; other bits reserved (ignored)
 * UTF    type           DataOutput.writeUTF, at most {@link InspectorProtocol#MAX_TYPE_LEN} chars
 * int    schema         schema version of this message kind
 * ...    body           NBT compound (NbtIo.write), gzip-wrapped when flags bit0
 * </pre>
 *
 * <p>Decoding never trusts sizes: the caller passes the NBT accounting limit; any malformed input is a
 * {@link IOException} (the channel layer turns it into "drop the frame"), never a crash.
 */
public final class InspectorWire {
    private InspectorWire() {}

    public static final int FLAG_GZIP = 1;

    /** One decoded frame. */
    public record Frame(String type, int schema, CompoundTag body) {}

    /** The encoded frame would exceed the caller's byte cap. */
    public static final class TooLargeException extends IOException {
        public final int bytes;
        TooLargeException(int bytes, int cap) {
            super("frame " + bytes + " bytes > cap " + cap);
            this.bytes = bytes;
        }
    }

    public static byte[] encode(String type, int schema, CompoundTag body, int maxBytes) throws IOException {
        if (type == null || type.isEmpty() || type.length() > InspectorProtocol.MAX_TYPE_LEN) {
            throw new IOException("bad type");
        }
        CompoundTag b = body == null ? new CompoundTag() : body;
        ByteArrayOutputStream raw = new ByteArrayOutputStream(256);
        NbtIo.write(b, new DataOutputStream(raw));
        boolean gzip = raw.size() > InspectorProtocol.GZIP_ABOVE;
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(raw.size(), 1 << 20) + 64);
        DataOutputStream d = new DataOutputStream(out);
        d.writeByte(InspectorProtocol.FRAME_VERSION);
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
        if (out.size() > maxBytes) throw new TooLargeException(out.size(), maxBytes);
        return out.toByteArray();
    }

    public static Frame decode(byte[] data, long nbtLimit) throws IOException {
        if (data == null || data.length < 8) throw new IOException("short frame");
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(data));
        int version = d.readUnsignedByte();
        if (version != InspectorProtocol.FRAME_VERSION) throw new IOException("frame version " + version);
        int flags = d.readUnsignedByte();
        String type = d.readUTF();
        if (type.isEmpty() || type.length() > InspectorProtocol.MAX_TYPE_LEN) throw new IOException("bad type");
        int schema = d.readInt();
        InputStream bodyIn = (flags & FLAG_GZIP) != 0 ? new GZIPInputStream(d, 8192) : d;
        CompoundTag body;
        try {
            body = NbtIo.read(new DataInputStream(bodyIn), new NbtAccounter(nbtLimit));
        } catch (RuntimeException e) {   // NbtAccounter throws RuntimeException("Tried to read NBT tag that was too big")
            throw new IOException("bad body: " + e.getMessage(), e);
        }
        return new Frame(type, schema, body);
    }
}
