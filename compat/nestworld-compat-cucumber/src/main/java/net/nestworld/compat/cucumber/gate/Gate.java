package net.nestworld.compat.cucumber.gate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure compatibility decision (unit-tested without Minecraft). The addon is ACTIVE only for the audited Cucumber build:
 * mod version, full jar sha256 and the sha256 of every class it intercepts (bytes as stored in the jar, before any mixin).
 */
public final class Gate {
    private Gate() {}

    public static final String MOD = "cucumber";
    public static final String VERSION = "7.0.16";
    public static final String JAR_SHA256 = "b586a3cd1de362c365f923e5c325273916822f4b3a792c0d9ff6747d7deb2be6";
    /** jar entry -> sha256 of the unpacked class bytes (owner's appendix, re-verified on the copy 2026-12-20). */
    public static final Map<String, String> CLASS_SHA256 = new LinkedHashMap<>();
    static {
        String p = "com/blakebr0/cucumber/crafting/";
        CLASS_SHA256.put(p + "TagMapper.class", "e17edfef9cd2d4a726155591399dac75928740444321cec3f88844151617d6fe");
        CLASS_SHA256.put(p + "recipe/ShapedTagRecipe.class", "6f22efcf1a0b4d509fe4db8431372b42d8b36f914caf352334b4e9ef7d3369ce");
        CLASS_SHA256.put(p + "recipe/ShapedTagRecipe$Serializer.class", "fdb43af2e5fc8b3f85a82e377731fed6e5265abf2940570f97b60ae38ba40841");
        CLASS_SHA256.put(p + "recipe/ShapelessTagRecipe.class", "84d8add17563239bb85c3ab176d7db6dca7c0037304b85f42fcdd99fc3ea7afa");
        CLASS_SHA256.put(p + "recipe/ShapelessTagRecipe$Serializer.class", "006d1d5eec1fb9a37c0d372aaf658b252a6bf9f904615423bf943c4bfc1e80da");
        CLASS_SHA256.put(p + "OutputResolver$Tag.class", "fd18addc7433db7da5c6466ee73f3f21bddabc940aa62ef06e1cf5832dc27890");
    }

    public record Decision(boolean active, String reason) {}

    /**
     * @param dedicatedServer physical side
     * @param version mod version from the mod list, null when the mod is absent
     * @param jarSha sha256 of the jar file
     * @param classShas entry -> sha256 (missing entries absent)
     */
    public static Decision decide(boolean dedicatedServer, String version, String jarSha, Map<String, String> classShas) {
        if (!dedicatedServer) return new Decision(false, "not a dedicated server (server-side addon)");
        if (version == null) return new Decision(false, MOD + " not loaded");
        if (!VERSION.equals(version)) return new Decision(false, MOD + " " + version + " is not the audited " + VERSION);
        if (!JAR_SHA256.equals(jarSha)) return new Decision(false, MOD + " " + version + " jar sha256 " + jarSha + " is not the audited build");
        for (Map.Entry<String, String> e : CLASS_SHA256.entrySet()) {
            String got = classShas.get(e.getKey());
            if (!e.getValue().equals(got))
                return new Decision(false, "class " + e.getKey() + " sha256 " + got + " differs from the audited bytes");
        }
        return new Decision(true, "PASS " + MOD + " " + version + " jar+" + CLASS_SHA256.size() + " classes match");
    }

    public static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Reads the class entries straight from the jar (never Class.forName before transformation). */
    public static Map<String, String> classShas(Path jar) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            for (String name : CLASS_SHA256.keySet()) {
                ZipEntry ze = zf.getEntry(name);
                if (ze == null) continue;
                try (InputStream in = zf.getInputStream(ze)) {
                    out.put(name, sha256(in.readAllBytes()));
                }
            }
        }
        return out;
    }
}
