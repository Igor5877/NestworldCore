package net.nestworld.inspector.sdk.knowledge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import net.nestworld.inspector.sdk.spi.ByteCache;

/**
 * {@link ByteCache} on disk: one file per sha256 in a directory the client owns (e.g. the game directory's
 * {@code nestworld-inspector/knowledge-cache}). Reads verify the hash (a damaged file is deleted and reported as
 * missing). Files are written atomically. Keys are validated (64 hex chars) so nothing can escape the directory.
 */
public final class DirectoryByteCache implements ByteCache {
    private final Path dir;
    private final long maxFileBytes;

    public DirectoryByteCache(Path dir, long maxFileBytes) {
        this.dir = dir;
        this.maxFileBytes = maxFileBytes;
    }

    private Path file(String sha) {
        if (sha == null || !sha.matches("[0-9a-f]{64}")) return null;
        return dir.resolve(sha + ".bin");
    }

    @Override
    public byte[] get(String sha256) {
        Path f = file(sha256);
        if (f == null || !Files.isRegularFile(f)) return null;
        try {
            if (Files.size(f) > maxFileBytes) return null;
            byte[] b = Files.readAllBytes(f);
            if (!KnowledgePack.sha256(b).equals(sha256)) {
                Files.deleteIfExists(f);
                return null;
            }
            return b;
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public void put(String sha256, byte[] bytes) {
        Path f = file(sha256);
        if (f == null || bytes == null || bytes.length > maxFileBytes || !KnowledgePack.sha256(bytes).equals(sha256)) return;
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "k", ".tmp");
            Files.write(tmp, bytes);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | UnsupportedOperationException e) {
            // cache is best effort
        }
    }
}
