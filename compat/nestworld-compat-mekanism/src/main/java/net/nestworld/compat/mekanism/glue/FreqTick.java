package net.nestworld.compat.mekanism.glue;

import mekanism.common.lib.frequency.TileComponentFrequency;
import mekanism.common.tile.base.TileEntityMekanism;

/**
 * MEK-COST-001: exact fast path for {@code TileComponentFrequency.tickServer()} called from
 * {@code TileEntityMekanism.tickServer} (Mekanism 10.4.16.80 only, gated by jar + class SHA-256).
 *
 * <p>No-op proof (decompiled 10.4.16.80, docs/compat/MEK-COST-001.md): {@code supportedFrequencies} is a private final
 * map whose only mutation is {@code put} in {@code track(..)}. While it is empty the loop body never runs, and
 * {@code needsNotify}/{@code needsSave} can only become true through {@code setNeedsNotify(data)}, whose argument always
 * comes from that map (null from an empty map dereferences before any write). So for a tile whose component never saw
 * {@code track(..)} the original call reads and writes nothing observable. The tile flag is set at the HEAD of
 * {@code track(..)} (before the put), and the redirect skips the call only while the flag is clear. Every other call
 * runs the original unchanged. The check itself reads only the tile, never the separate component object.
 *
 * <p>Flags: {@code -Dnestworld.compatMek.frequencyTickFast=true} (default OFF: the mixins are not applied at all),
 * {@code -Dnestworld.compatMek.frequencyTickVerify=N} (every N-th skipped call per thread also runs the original on the
 * side and compares the component state before/after; any difference logs an ERROR and disables the fast path for
 * the rest of the run). TEST-ONLY negative control: {@code -Dnestworld.compatMek.testIgnoreTrack=true} (track() does not
 * mark the tile) with {@code -Dnestworld.compatMek.frequencyTickVerifyInvariant=false} (only the before/after state
 * comparison may detect it).
 */
public final class FreqTick {
    private FreqTick() {
    }

    /** Body of the redirect in TileEntityMekanism.tickServer. */
    public static void tick(TileComponentFrequency component, TileEntityMekanism tile) {
        int s = ((int) Thread.currentThread().getId() & (FreqStats.SLOTS - 1)) * FreqStats.STRIDE;
        if (((FreqTileFlag) tile).nestworld$freqTracked() || FreqStats.disabled) {
            FreqStats.COUNTS[s + FreqStats.PASS]++;
            component.tickServer();
            return;
        }
        long n = ++FreqStats.COUNTS[s + FreqStats.FAST];
        if (FreqStats.VERIFY_EVERY > 0 && n % FreqStats.VERIFY_EVERY == 0) verify(component, tile);
    }

    private static void verify(TileComponentFrequency component, TileEntityMekanism tile) {
        FreqComponentView view = (FreqComponentView) component;
        boolean empty = view.nestworld$frequenciesEmpty();
        String before = view.nestworld$observableState();
        component.tickServer();
        String after = view.nestworld$observableState();
        FreqStats.VERIFIED.increment();
        String why = null;
        if (FreqStats.VERIFY_INVARIANT && !empty) why = "INVARIANT: tracked frequencies on a tile without the tracked flag";
        else if (!before.equals(after)) why = "STATE: original call changed the observable state";
        if (why != null) {
            FreqStats.MISMATCHES.increment();
            FreqStats.disabled = true;
            if (FreqStats.LOGGED.sum() < 20) {
                FreqStats.LOGGED.increment();
                MekCompat.LOG.error("[NW-MEK] MEK-COST-001 verify MISMATCH ({}) tile={} pos={} before={} after={}; fast path DISABLED for this run",
                        why, tile.getClass().getName(), tile.getBlockPos(), before, after);
            }
        }
    }
}
