package net.nestworld.module;

import java.util.List;

/**
 * Receives item journal observations in batches on Core's journal delivery thread, never on a
 * game thread. A slow sink only makes Core drop observations (counted in {@code dropped}); it
 * cannot delay a tick. An exception from {@link #deliver} fails the subscribing module.
 */
@FunctionalInterface
public interface ItemJournalSink {
    /**
     * @param batch observations in the order Core queued them
     * @param dropped observations Core discarded since the previous batch because the bounded queue was full
     */
    void deliver(List<ItemJournalEvent> batch, long dropped);
}
