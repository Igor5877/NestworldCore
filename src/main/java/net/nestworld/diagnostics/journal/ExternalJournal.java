package net.nestworld.diagnostics.journal;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.nestworld.module.ItemJournalEvent;

/**
 * Facade for observation-only journal events offered by compat addons (bound reflectively, so an addon keeps loading
 * on Cores without this class). The row kind is namespaced by source: {@code "<source>:<kind>"}.
 *
 * <pre>
 * Threading: any thread. Non-blocking, never throws.
 * active():  one volatile read, the same condition JournalHooks uses (a journal subscriber is live).
 * offer():   invalid source/kind -> dropped, counted in rejected(); full queue -> dropped, counted in the
 *            JournalTap dropped counter (the normal offer path, no second queue).
 * Mapping:   item -> item, requested -> before, accepted -> after (both clamped to int), target -> container,
 *            dim -> dim, posAsLong -> x/y/z/chunkX/chunkZ (Long.MIN_VALUE = no position: NONE), source/detail.
 * </pre>
 * See docs/contracts/ItemJournal.md, section "External events".
 */
public final class ExternalJournal {
    private ExternalJournal() {}

    private static final Pattern SOURCE = Pattern.compile("[a-z0-9_]{1,32}");
    private static final Pattern KIND = Pattern.compile("[A-Z0-9_]{1,48}");
    private static final AtomicLong REJECTED = new AtomicLong();

    /** True iff an item journal subscriber is active. */
    public static boolean active() {
        return JournalObservers.active != null;
    }

    /** Events dropped because source or kind did not match the required format. */
    public static long rejected() {
        return REJECTED.get();
    }

    public static void offer(String source, String kind, UUID player, String item, long requested, long accepted,
                             String dim, long posAsLong, String target, String detail) {
        if (JournalObservers.active == null) return;
        try {
            if (source == null || kind == null || !SOURCE.matcher(source).matches() || !KIND.matcher(kind).matches()) {
                REJECTED.incrementAndGet();
                return;
            }
            JournalTap tap = JournalTap.current();
            if (tap == null) return;
            int none = ItemJournalEvent.NONE;
            int x = none, y = none, z = none, cx = none, cz = none;
            if (posAsLong != Long.MIN_VALUE) {
                x = BlockPos.getX(posAsLong);
                y = BlockPos.getY(posAsLong);
                z = BlockPos.getZ(posAsLong);
                cx = x >> 4;
                cz = z >> 4;
            }
            long tick = tap.server == null ? 0L : tap.server.getTickCount();
            tap.offer(new ItemJournalEvent(source + ":" + kind, player, tick, clip(Thread.currentThread().getName(), 64),
                    clip(dim, 200), x, y, z, cx, cz, null,
                    clip(target, 200), none, clip(item, 200), clampInt(requested), clampInt(accepted), null,
                    null, none, none, none, null, null, null, null, null, null, null,
                    source, cleanDetail(detail)));
        } catch (RuntimeException | LinkageError ignored) {
            // observation only
        }
    }

    private static int clampInt(long v) {
        if (v == Long.MIN_VALUE) return ItemJournalEvent.NONE;
        if (v > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        if (v <= Integer.MIN_VALUE) return Integer.MIN_VALUE + 1;
        return (int) v;
    }

    /** Removes control characters except tab; at most 1000 characters. */
    private static String cleanDetail(String value) {
        if (value == null) return null;
        StringBuilder out = new StringBuilder(Math.min(value.length(), 1000));
        for (int i = 0; i < value.length() && out.length() < 1000; i++) {
            char c = value.charAt(i);
            if (c == '\t' || (c >= 0x20 && c != 0x7f)) out.append(c);
        }
        return out.toString();
    }

    private static String clip(String value, int limit) {
        if (value == null) return null;
        return value.length() > limit ? value.substring(0, limit) : value;
    }
}
