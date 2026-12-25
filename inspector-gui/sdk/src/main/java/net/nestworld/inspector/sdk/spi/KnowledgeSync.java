package net.nestworld.inspector.sdk.spi;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.knowledge.PackIndex;

/**
 * INS-014 / INS-021 level 2 transport seam: how the SDK gets knowledge packs (articles, images, command metadata) from a
 * server. Transport-independent on purpose: the network binding implements it over the Inspector v3 sections
 * {@code knowledge.index} and {@code knowledge.file}; tests and tools implement it directly. The server filters by the
 * user's permissions; the SDK validates everything again (hash, schema, paths, image limits) before use.
 */
public interface KnowledgeSync {
    /** The current index for this user. Completes exceptionally when the server does not offer knowledge packs. */
    CompletableFuture<PackIndex> index();

    /**
     * One file (or a part of it: {@code offset}, at most {@code maxBytes}); the SDK checks the sha256 of the assembled
     * file. {@code maxBytes} ≤ 256 KiB.
     */
    CompletableFuture<byte[]> file(String packId, String path, String sha256, long offset, int maxBytes);

    /** Optional: called with every new index the server pushes (subscription); default: no pushes. */
    default void onIndexChange(Consumer<PackIndex> listener) { }
}
