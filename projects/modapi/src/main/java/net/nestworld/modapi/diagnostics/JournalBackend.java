package net.nestworld.modapi.diagnostics;

import java.util.UUID;

/** <b>PLATFORM PROVIDER SPI — not part of the public Mod API.</b> Implemented by NestWorld Core; mods use
 *  {@link NestWorldJournal}. See docs/contracts/ItemJournal.md, section "Mod API facade". */
public interface JournalBackend {
    /** One volatile read: a journal subscriber is live. */
    boolean active();

    /** Same semantics as Core's ExternalJournal.offer (non-blocking, never throws). */
    void offer(String source, String kind, UUID player, String item, long requested, long accepted, String dim,
               long posAsLong, String target, String detail);

    long rejected();
}
