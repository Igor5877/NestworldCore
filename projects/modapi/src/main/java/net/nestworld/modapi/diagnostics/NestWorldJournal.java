package net.nestworld.modapi.diagnostics;

import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Item journal — observation-only rows a mod adds to NestWorld's item-movement journal (docs/contracts/ItemJournal.md,
 * "External events" and "Mod API facade"). Status: INTERNAL-FIRST DRAFT.
 *
 * <pre>
 * NestWorldJournal
 * Responsibility:
 *   Typed entry point to Core's external journal events: active() check, then event(...).field(...).offer().
 * Does:
 *   - active(): cheap (registry volatile read + Core's one volatile read); build events only when true;
 *   - offer(): the Core maps fields to a journal row of kind "&lt;source&gt;:&lt;kind&gt;".
 * Does NOT:
 *   - change gameplay; guarantee delivery; deduplicate; let a mod write Core kinds (always namespaced by source).
 * Threading: any thread; offer never blocks and never throws.
 * Delivery: best effort — inactive journal: dropped silently; full queue: dropped and counted in Core's dropped counter;
 *   invalid source ([a-z0-9_]{1,32}) or kind ([A-Z0-9_]{1,48}): dropped, counted in rejected().
 * Temporal: the row carries the server tick and the calling thread's name at offer time; rows of one thread keep their
 *   order, no order across threads.
 * Limits: item/dim/target 200 characters, detail 1000 (control characters removed); requested/accepted clamped to int.
 * Stock Forge (no backend): active() = false, offer() does nothing, rejected() = 0.
 * </pre>
 */
public final class NestWorldJournal {
    private static final Pattern SOURCE = Pattern.compile("[a-z0-9_]{1,32}");
    private static final Pattern KIND = Pattern.compile("[A-Z0-9_]{1,48}");

    private NestWorldJournal() {}

    /** True iff an item journal subscriber is live. Check this before building an event. */
    public static boolean active() {
        JournalBackend b = DiagnosticsBackendRegistry.journal();
        return b != null && b.active();
    }

    /** Events dropped by the Core for an invalid source/kind format (0 on stock Forge). */
    public static long rejected() {
        JournalBackend b = DiagnosticsBackendRegistry.journal();
        return b == null ? 0 : b.rejected();
    }

    /** Start an event. {@code source}: [a-z0-9_]{1,32} (usually your mod id); {@code kind}: [A-Z0-9_]{1,48}. */
    public static Event event(String source, String kind) {
        return new Event(source, kind);
    }

    /** True when the format would be accepted (the Core checks again and counts rejections). */
    public static boolean validNames(String source, String kind) {
        return source != null && kind != null && SOURCE.matcher(source).matches() && KIND.matcher(kind).matches();
    }

    /** One journal event; fill what you know, then {@link #offer()}. Not thread-safe; use once. */
    public static final class Event {
        private final String source, kind;
        private UUID player;
        private String item, dim, target, detail;
        private long requested = Long.MIN_VALUE, accepted = Long.MIN_VALUE, pos = Long.MIN_VALUE;

        private Event(String source, String kind) {
            this.source = source;
            this.kind = kind;
        }

        public Event player(UUID p) { player = p; return this; }
        /** Item id (e.g. "minecraft:iron_ingot") or any short item description. */
        public Event item(String i) { item = i; return this; }
        /** Amount the mod asked to move ("before" column). */
        public Event requested(long n) { requested = n; return this; }
        /** Amount actually moved ("after" column). */
        public Event accepted(long n) { accepted = n; return this; }
        public Event level(ResourceKey<Level> l) { dim = l == null ? null : l.location().toString(); return this; }
        public Event dim(String d) { dim = d; return this; }
        public Event pos(BlockPos p) { pos = p == null ? Long.MIN_VALUE : p.asLong(); return this; }
        /** Container / network / target description ("container" column). */
        public Event target(String t) { target = t; return this; }
        /** "key=value;key=value", ≤ 1000 characters. */
        public Event detail(String d) { detail = d; return this; }

        /** Hand the event to the Core journal (no-op when inactive or on stock Forge). Never throws. */
        public void offer() {
            JournalBackend b = DiagnosticsBackendRegistry.journal();
            if (b == null) return;
            try {
                b.offer(source, kind, player, item, requested, accepted, dim, pos, target, detail);
            } catch (RuntimeException | LinkageError ignored) {
                // observation only
            }
        }
    }
}
