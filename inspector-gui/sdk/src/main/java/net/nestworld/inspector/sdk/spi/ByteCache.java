package net.nestworld.inspector.sdk.spi;

/**
 * Content-addressed cache for synced knowledge files (key = sha256 hex). Implementations must return null rather than
 * wrong bytes; the SDK re-checks the hash of everything it reads.
 */
public interface ByteCache {
    byte[] get(String sha256);

    void put(String sha256, byte[] bytes);

    /** In-memory cache (default). */
    static ByteCache memory(long maxBytes) { return new net.nestworld.inspector.sdk.knowledge.MemoryByteCache(maxBytes); }
}
