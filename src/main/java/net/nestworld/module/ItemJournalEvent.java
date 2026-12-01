package net.nestworld.module;

import java.util.UUID;

/**
 * One observation for the item journal, copied by Core from the game state at the moment it was
 * seen. Only Java value types: a module never receives a Minecraft object through this record.
 *
 * <pre>
 * Responsibility:
 *   Carry a bounded, immutable copy of one item, packet, chunk, log or heartbeat observation.
 * Does NOT:
 *   - prove which thread MUTATED an item: SLOT rows are observed when the menu compares its slots,
 *     and {@code thread} names the thread that observed the change (see docs/contracts/ItemJournal.md)
 *   - contain raw NBT, chat, IP addresses or tokens; {@code nbtHash} is a truncated SHA-256
 * Threading:
 *   Created on whichever game, network or logging thread observed the event; immutable afterwards.
 * </pre>
 *
 * @param kind one of PACKET, SLOT, DROP, PICKUP, CRAFT, CHUNK, LOG, COMMAND, HEARTBEAT, MENU_OPEN, MENU_CLOSE,
 *             TX_START, TX_COMMIT, TX_ROLLBACK, RESYNC (Core click hook), MUTATE (block entity changed),
 *             MAILBOX_SEND, MAILBOX_RECEIVE (item entity ownership transfer between regions), or
 *             {@code <source>:<KIND>} for external observation-only events (see docs/contracts/ItemJournal.md)
 * @param txId Core transaction id when the row was observed inside a hooked click, else null
 * @param reason TX_ROLLBACK reason, or null
 * @param player the player the observation belongs to, or null for global rows (CHUNK, LOG, HEARTBEAT)
 * @param tick server tick counter when Core observed the event
 * @param thread name of the observing thread, at most 64 characters
 * @param source for external events ({@code <source>:<KIND>} rows offered through Core's ExternalJournal facade) the
 *               offering mod's source id ([a-z0-9_]{1,32}); null for every Core row
 * @param detail {@code key=value;key=value} text, at most 1000 characters: external events and MENU_OPEN / MENU_CLOSE
 *               ({@code menu=…;class=…;block=…;be=…;face=…}); null on other Core rows
 * Absent int fields hold {@link #NONE}; absent strings are null.
 */
public record ItemJournalEvent(String kind, UUID player, long tick, String thread,
                               String dim, int x, int y, int z, int chunkX, int chunkZ, String chunkState,
                               String container, int slot, String item, int before, int after, String nbtHash,
                               String packetType, int containerId, int stateId, int button, String clickType,
                               String level, String logger, String actor, String message,
                               String txId, String reason,
                               String source, String detail) {
    /** Sentinel for an absent int field. */
    public static final int NONE = Integer.MIN_VALUE;

    public boolean hasPosition() { return x != NONE && y != NONE && z != NONE; }
    public boolean hasChunk() { return chunkX != NONE && chunkZ != NONE; }
}
