package dev.nestworld.integrityserver;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.zip.GZIPInputStream;

/** Bounded gunzip for client attachments (same limits as the Integrity client and Core channels). */
final class Gzip {
    static final int MAX_COMPRESSED = 24_000;
    static final int MAX_TIMELINE = 128 * 1024;
    static final int MAX_FREEZES = 64 * 1024;

    private Gzip() {}

    static byte[] decompress(byte[] compressed, int limit) throws IOException {
        if (compressed.length > MAX_COMPRESSED) throw new IOException("Attachment exceeds packet limit");
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            byte[] bytes = gzip.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("Attachment exceeds size limit");
            return bytes;
        }
    }
}
