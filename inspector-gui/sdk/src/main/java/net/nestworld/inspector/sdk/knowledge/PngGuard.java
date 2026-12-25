package net.nestworld.inspector.sdk.knowledge;

import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * INS-014 image check for knowledge packs: PNG only, bounded file size and DECODED size, without allocating pixels.
 *
 * <p>Checks: signature; IHDR first with length 13; width/height 1..{@link #MAX_SIDE} and width*height ≤
 * {@link #MAX_PIXELS}; a legal bit depth / colour type; no interlace; every chunk length inside the file and every CRC
 * correct; IDAT chunks consecutive; IEND last. Then the IDAT stream is inflated with a hard output cap of the exact
 * raw size the header promises ({@code height * (1 + ceil(width * bitsPerPixel / 8))}): a stream that inflates to more
 * (decompression bomb) or less than that is rejected. Pixel filters are not interpreted (nothing is rendered here).
 *
 * <p>Shared source: an identical copy lives in the Core ({@code net.nestworld.knowledge}); keep both equal except
 * the package and import lines (a test compares them).
 */
public final class PngGuard {
    private PngGuard() {}

    public static final int MAX_SIDE = 2048;
    public static final long MAX_PIXELS = 2048L * 2048L;
    public static final int MAX_FILE_BYTES = 1024 * 1024;

    /** Facts of a valid image. */
    public record Info(int width, int height, int bitDepth, int colorType, long rawBytes) {}

    /** Thrown for an invalid or unsafe image; the message says why. */
    public static final class Invalid extends Exception {
        public Invalid(String m) { super(m); }
    }

    private static final byte[] SIG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};

    public static Info check(byte[] b) throws Invalid {
        if (b == null) throw new Invalid("no data");
        if (b.length > MAX_FILE_BYTES) throw new Invalid("file too large: " + b.length + " bytes (max " + MAX_FILE_BYTES + ")");
        if (b.length < 8 + 25 + 12) throw new Invalid("too short for a PNG");
        for (int i = 0; i < 8; i++) if (b[i] != SIG[i]) throw new Invalid("not a PNG (bad signature)");
        int p = 8;
        int width = 0, height = 0, depth = 0, color = 0;
        boolean seenIhdr = false, seenIend = false, idatDone = false, inIdat = false;
        java.io.ByteArrayOutputStream idat = new java.io.ByteArrayOutputStream();
        CRC32 crc = new CRC32();
        while (p < b.length) {
            if (seenIend) throw new Invalid("data after IEND");
            if (p + 12 > b.length) throw new Invalid("truncated chunk header");
            long len = u32(b, p);
            if (len > b.length - p - 12) throw new Invalid("chunk length outside the file");
            String type = new String(b, p + 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            int data = p + 8;
            crc.reset();
            crc.update(b, p + 4, 4 + (int) len);
            if (crc.getValue() != u32(b, data + (int) len)) throw new Invalid("bad CRC in chunk " + type);
            if (!seenIhdr) {
                if (!"IHDR".equals(type) || len != 13) throw new Invalid("IHDR must be the first chunk");
                seenIhdr = true;
                long w = u32(b, data), h = u32(b, data + 4);
                depth = b[data + 8] & 255;
                color = b[data + 9] & 255;
                int compression = b[data + 10] & 255, filter = b[data + 11] & 255, interlace = b[data + 12] & 255;
                if (w < 1 || h < 1 || w > MAX_SIDE || h > MAX_SIDE) throw new Invalid("dimensions " + w + "x" + h + " outside 1.." + MAX_SIDE);
                if (w * h > MAX_PIXELS) throw new Invalid("too many pixels: " + w * h);
                if (compression != 0 || filter != 0) throw new Invalid("unknown compression or filter method");
                if (interlace != 0) throw new Invalid("interlaced PNG not accepted");
                if (!legal(color, depth)) throw new Invalid("illegal colour type " + color + " / bit depth " + depth);
                width = (int) w;
                height = (int) h;
            } else if ("IDAT".equals(type)) {
                if (idatDone) throw new Invalid("IDAT chunks are not consecutive");
                inIdat = true;
                idat.write(b, data, (int) len);
            } else {
                if (inIdat) idatDone = true;
                if ("IEND".equals(type)) seenIend = true;
                if ("IHDR".equals(type)) throw new Invalid("second IHDR");
            }
            p = data + (int) len + 4;
        }
        if (!seenIend) throw new Invalid("no IEND");
        if (idat.size() == 0) throw new Invalid("no image data");
        long raw = (long) height * (1 + (((long) width * channels(color) * depth + 7) / 8));
        long got = inflatedSize(idat.toByteArray(), raw);
        if (got != raw) throw new Invalid("decoded size " + (got > raw ? "exceeds" : "is below") + " what the header promises (" + raw + " bytes)");
        return new Info(width, height, depth, color, raw);
    }

    /** Inflates with a hard cap: returns raw+1 as soon as more than {@code raw} bytes come out (bomb guard). */
    private static long inflatedSize(byte[] z, long raw) throws Invalid {
        Inflater inf = new Inflater();
        try {
            inf.setInput(z);
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break;
                    continue;
                }
                total += n;
                if (total > raw) return raw + 1;
            }
            return total;
        } catch (DataFormatException e) {
            throw new Invalid("corrupt image data: " + e.getMessage());
        } finally {
            inf.end();
        }
    }

    private static boolean legal(int color, int depth) {
        return switch (color) {
            case 0 -> depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16;
            case 3 -> depth == 1 || depth == 2 || depth == 4 || depth == 8;
            case 2, 4, 6 -> depth == 8 || depth == 16;
            default -> false;
        };
    }

    private static int channels(int color) {
        return switch (color) {
            case 2 -> 3;
            case 4 -> 2;
            case 6 -> 4;
            default -> 1;
        };
    }

    private static long u32(byte[] b, int i) {
        return ((long) (b[i] & 255) << 24) | ((b[i + 1] & 255) << 16) | ((b[i + 2] & 255) << 8) | (b[i + 3] & 255);
    }
}
