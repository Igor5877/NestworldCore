package net.nestworld.inspector.sdk.knowledge;

import java.util.LinkedHashMap;
import java.util.Map;
import net.nestworld.inspector.sdk.spi.ByteCache;

/** Bounded LRU in-memory {@link ByteCache}. Thread-safe. */
public final class MemoryByteCache implements ByteCache {
    private final long maxBytes;
    private long size;
    private final LinkedHashMap<String, byte[]> map = new LinkedHashMap<>(16, 0.75f, true);

    public MemoryByteCache(long maxBytes) { this.maxBytes = Math.max(0, maxBytes); }

    @Override
    public synchronized byte[] get(String sha256) {
        byte[] b = map.get(sha256);
        return b == null ? null : b.clone();
    }

    @Override
    public synchronized void put(String sha256, byte[] bytes) {
        if (bytes == null || bytes.length > maxBytes) return;
        byte[] old = map.put(sha256, bytes.clone());
        if (old != null) size -= old.length;
        size += bytes.length;
        var it = map.entrySet().iterator();
        while (size > maxBytes && it.hasNext()) {
            Map.Entry<String, byte[]> e = it.next();
            size -= e.getValue().length;
            it.remove();
        }
    }
}
