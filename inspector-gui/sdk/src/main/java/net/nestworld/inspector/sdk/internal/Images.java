package net.nestworld.inspector.sdk.internal;

import net.nestworld.inspector.sdk.model.ImageRef;

/** Image checks for knowledge media (INS-014): PNG only, size and dimension limits, header must match the reference. */
public final class Images {
    private Images() {}

    public static final int MAX_BYTES = 2 * 1024 * 1024, MAX_SIDE = 2048;

    /** Null when valid, else the reason. Never decodes pixel data. */
    public static String validatePng(byte[] b, ImageRef ref) {
        if (b == null) return "no data";
        if (b.length > MAX_BYTES) return "too large: " + b.length;
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
        if (b.length < 33) return "too short";
        for (int i = 0; i < 8; i++) if (b[i] != sig[i]) return "not a PNG";
        if (b[12] != 'I' || b[13] != 'H' || b[14] != 'D' || b[15] != 'R') return "no IHDR";
        int w = ((b[16] & 255) << 24) | ((b[17] & 255) << 16) | ((b[18] & 255) << 8) | (b[19] & 255);
        int h = ((b[20] & 255) << 24) | ((b[21] & 255) << 16) | ((b[22] & 255) << 8) | (b[23] & 255);
        if (w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE) return "bad dimensions " + w + "x" + h;
        if (ref != null) {
            if (ref.width() > 0 && ref.width() != w || ref.height() > 0 && ref.height() != h) return "dimensions differ from the reference";
            if (ref.bytes() > 0 && ref.bytes() != b.length) return "size differs from the reference";
            if (ref.sha256() != null && !ref.sha256().isEmpty() && !ref.sha256().equals(sha256(b))) return "hash differs from the reference";
        }
        return null;
    }

    public static String sha256(byte[] b) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
