package net.nestworld.compat.mekanism.foreign;

import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import mekanism.common.content.network.transmitter.Transmitter;
import mekanism.common.lib.transmitter.acceptor.AbstractAcceptorInfo;
import mekanism.common.lib.transmitter.acceptor.AcceptorCache;
import mekanism.common.tile.transmitter.TileEntityTransmitter;
import mekanism.common.util.WorldUtils;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.util.LazyOptional;
import net.nestworld.compat.mekanism.glue.MekCompat;
import net.nestworld.compat.mekanism.mixin.foreign.AcceptorCacheAccessor;
import net.nestworld.compat.mekanism.mixin.foreign.AcceptorInfoAccessor;

/**
 * MEK-REFRESH-FAST-001 (flag -Dnestworld.compatMek.refreshFast=true, verify every N-th fast exit:
 * -Dnestworld.compatMek.refreshFastVerify=N, default 64). Skips {@code Transmitter.refreshConnections(side)} when the
 * stock call provably changes nothing EXCEPT for one input it cannot see without re-querying the neighbour's capability
 * (a neighbour whose capability changed without invalidating its LazyOptional, or one that hands out a new LazyOptional
 * per call): those are exactly what the verify run detects; any difference disables the fast path for the run.
 * Preconditions of a fast exit (all read on the thread that holds the transmitter's L1 / G):
 * server side, not redstone-disabled, side connectable, acceptor bit set and transmitter bit clear for the side, the
 * cached acceptor of that side is an AcceptorCache entry whose tile IS the current neighbour block entity (identity,
 * not removed, not a transmitter) and whose source LazyOptional is still present.
 */
public final class RefreshFast {
    public static final boolean ENABLED = Boolean.getBoolean("nestworld.compatMek.refreshFast");
    static final int VERIFY = Integer.getInteger("nestworld.compatMek.refreshFastVerify", 64);
    static volatile boolean disabled;
    static final LongAdder calls = new LongAdder(), fastExits = new LongAdder(), verified = new LongAdder(), mismatches = new LongAdder();
    private static final ThreadLocal<int[]> CTR = ThreadLocal.withInitial(() -> new int[1]);

    private RefreshFast() {
    }

    /** @return true when the caller must NOT run the original (fast exit taken, or verified run already executed it) */
    public static boolean tryFast(Transmitter<?, ?, ?> t, Direction side, Runnable original) {
        if (!ENABLED || disabled) return false;
        calls.increment();
        Object info = state(t, side);
        if (info == null) return false;
        fastExits.increment();
        if (VERIFY > 0 && ++CTR.get()[0] % VERIFY == 0) {
            byte a0 = t.getAcceptorCache().currentAcceptorConnections, t0 = t.currentTransmitterConnections;
            LazyOptional<?> s0 = ((AcceptorInfoAccessor) info).nestworld$source();
            original.run();
            verified.increment();
            Object after = ((AcceptorCacheAccessor) t.getAcceptorCache()).nestworld$cachedAcceptors().get(side);
            boolean same = a0 == t.getAcceptorCache().currentAcceptorConnections && t0 == t.currentTransmitterConnections
                    && after == info && ((AcceptorInfoAccessor) info).nestworld$source() == s0;
            if (!same) {
                mismatches.increment();
                disabled = true;
                MekCompat.LOG.error("[NW-MEK] MEK-REFRESH-FAST-001 verify MISMATCH at {} side {}: acceptors {}->{} transmitters {}->{} infoSame={} "
                                + "sourceSame={} -- fast path DISABLED for this run", t.getTilePos(), side, a0, t.getAcceptorCache().currentAcceptorConnections,
                        t0, t.currentTransmitterConnections, after == info, ((AcceptorInfoAccessor) info).nestworld$source() == s0);
            }
            return true;
        }
        return true;
    }

    private static Object state(Transmitter<?, ?, ?> t, Direction side) {
        if (t.isRemote() || t.isRedstoneActivated() || !t.canConnect(side)) return null;
        if (!(t.getAcceptorCache() instanceof AcceptorCache<?>)) return null;
        if (!Transmitter.connectionMapContainsSide(t.getAcceptorCache().currentAcceptorConnections, side)) return null;
        if (Transmitter.connectionMapContainsSide(t.currentTransmitterConnections, side)) return null;
        Map<?, ?> cached = ((AcceptorCacheAccessor) t.getAcceptorCache()).nestworld$cachedAcceptors();
        Object info = cached.get(side);
        if (!(info instanceof AbstractAcceptorInfo ai) || !(info instanceof AcceptorInfoAccessor)) return null;
        BlockEntity nb = WorldUtils.getTileEntity(t.getTileWorld(), t.getTilePos().relative(side));
        if (nb == null || nb != ai.getTile() || nb.isRemoved() || nb instanceof TileEntityTransmitter) return null;
        LazyOptional<?> src = ((AcceptorInfoAccessor) info).nestworld$source();
        if (src == null || !src.isPresent()) return null;
        return info;
    }

    public static String report() {
        return "refreshFast{enabled=" + ENABLED + " disabled=" + disabled + " calls=" + calls.sum() + " fastExits=" + fastExits.sum()
                + " verified=" + verified.sum() + " mismatches(must be 0)=" + mismatches.sum() + "}";
    }
}
