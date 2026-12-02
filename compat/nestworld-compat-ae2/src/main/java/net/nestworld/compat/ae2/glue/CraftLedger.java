package net.nestworld.compat.ae2.glue;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * AE2-UNPIN-001 CRAFT-LEDGER (with flag {@code ifaceLedger}, rig only): unit conservation of every crafting CPU inventory.
 * in = initial extraction at job submit + intermediate outputs returned into the CPU + NBT load;
 * out = inputs pushed into providers (successful pushPattern) + leftovers stored back into the network at job end.
 * Invariant: in − out − Σ(CPU inventories now) = 0. Per-call checks: executeCrafting changes the CPU inventory by exactly
 * −(units pushed in that call) (failed pushes are reinjected). Job end: CPU inventory empty after storeItems.
 */
public final class CraftLedger {
    private CraftLedger() {}

    static final LongAdder initial = new LongAdder(), intermediates = new LongAdder(), pushed = new LongAdder(), storedBack = new LongAdder(),
            loaded = new LongAdder(), execCalls = new LongAdder(), execMismatch = new LongAdder(), finishes = new LongAdder(),
            notEmptyAtEnd = new LongAdder(), submits = new LongAdder(), otherDelta = new LongAdder();
    private static final ThreadLocal<long[]> PUSHED_IN_CALL = ThreadLocal.withInitial(() -> new long[1]);
    private static final Map<Object, Boolean> CPUS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final java.util.List<String> SAMPLES = new java.util.ArrayList<>();

    public interface Inv { long nw$invSum(); }

    public static void seen(Object logic) { CPUS.put(logic, Boolean.TRUE); }
    public static void pushedUnits(long u) { pushed.add(u); PUSHED_IN_CALL.get()[0] += u; }
    public static long pushMark() { return PUSHED_IN_CALL.get()[0]; }
    public static long pushSince(long mark) { return PUSHED_IN_CALL.get()[0] - mark; }
    public static void submit(long d) { submits.increment(); initial.add(d); }
    public static void intermediate(long d) { intermediates.add(d); }
    private static final ThreadLocal<long[]> STORED_IN_CALL = ThreadLocal.withInitial(() -> new long[1]);
    public static void stored(long d) { storedBack.add(d); STORED_IN_CALL.get()[0] += d; }
    public static long storedMark() { return STORED_IN_CALL.get()[0]; }
    public static void load(long d) { loaded.add(d); }
    public static void other(long d) { otherDelta.add(d); }
    public static void exec(long invDelta, long pushedInCall) {
        execCalls.increment();
        if (invDelta != -pushedInCall) {
            execMismatch.increment();
            synchronized (SAMPLES) { if (SAMPLES.size() < 6) SAMPLES.add("exec invDelta=" + invDelta + " pushed=" + pushedInCall + " thread=" + Thread.currentThread().getName()); }
        }
    }
    public static void finished(long invAfter) {
        finishes.increment();
        if (invAfter != 0) notEmptyAtEnd.increment();
    }

    /** CPU census for the crafting-load fixture: where are the loaded CPU clusters and why are they not on a grid? */
    public static String cpuCensus() {
        StringBuilder sb = new StringBuilder();
        java.util.Set<Object> GRIDS_SHOWN = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        synchronized (CPUS) {
            for (Object o : CPUS.keySet()) {
                try {
                    var f = o.getClass().getDeclaredField("cluster");
                    f.setAccessible(true);
                    var c = (appeng.me.cluster.implementations.CraftingCPUCluster) f.get(o);
                    var n = c.getNode();
                    if (n != null && n.getGrid() != null && GRIDS_SHOWN.add(n.getGrid())) {
                        java.util.Map<String, Integer> h = new java.util.TreeMap<>();
                        StringBuilder links = new StringBuilder();
                        for (var gn : n.getGrid().getNodes()) {
                            Object ow = gn.getOwner();
                            String cn = ow == null ? "null" : ow.getClass().getSimpleName();
                            h.merge(cn, 1, Integer::sum);
                            if (cn.matches(".*(Wireless|Quantum|P2P|Connector|Tunnel|Hub|Link).*") && links.length() < 600) {
                                net.minecraft.world.level.block.entity.BlockEntity be = ow instanceof net.minecraft.world.level.block.entity.BlockEntity b0 ? b0
                                        : ow instanceof appeng.parts.AEBasePart ap && ap.getHost() != null ? ap.getHost().getBlockEntity() : null;
                                links.append(cn).append('@').append(be == null ? "?" : be.getBlockPos().toShortString()).append(' ');
                            }
                        }
                        sb.append("{grid ").append(n.getGrid().size()).append("n nodes=").append(h).append(" links=").append(links).append("} ");
                    }
                    // shell scan: what touches the CPU from outside (cables, connectors), and is it loaded?
                    var lvl = c.getLevel();
                    if (lvl != null) {
                        var mn = c.getBoundsMin(); var mx = c.getBoundsMax();
                        java.util.Map<String, Integer> shell = new java.util.TreeMap<>();
                        for (int x = mn.getX() - 1; x <= mx.getX() + 1; x++) for (int y = mn.getY() - 1; y <= mx.getY() + 1; y++) for (int z = mn.getZ() - 1; z <= mx.getZ() + 1; z++) {
                            boolean inside = x >= mn.getX() && x <= mx.getX() && y >= mn.getY() && y <= mx.getY() && z >= mn.getZ() && z <= mx.getZ();
                            if (inside) continue;
                            var bp = new net.minecraft.core.BlockPos(x, y, z);
                            var ch = lvl.getChunkSource().getChunkNow(x >> 4, z >> 4);
                            if (ch == null) { shell.merge("UNLOADED-chunk[" + (x >> 4) + "," + (z >> 4) + "]", 1, Integer::sum); continue; }
                            var st = ch.getBlockState(bp);
                            if (st.isAir()) continue;
                            String bn = String.valueOf(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(st.getBlock()));
                            if (st.hasBlockEntity() || bn.startsWith("ae2:") || bn.startsWith("expatternprovider:")) shell.merge(bn + "@" + bp.toShortString(), 1, Integer::sum);
                            else shell.merge(bn, 1, Integer::sum);
                        }
                        String sh = shell.toString();
                        sb.append("{shell dim=").append(lvl.dimension().location()).append(' ').append(sh.length() > 900 ? sh.substring(0, 900) : sh).append("} ");
                    }
                    sb.append("[min=").append(c.getBoundsMin().toShortString()).append(" destroyed=").append(c.isDestroyed())
                            .append(" active=").append(c.isActive()).append(" node=").append(n != null).append(" grid=")
                            .append(n == null || n.getGrid() == null ? "-" : n.getGrid().size() + "n").append("] ");
                } catch (ReflectiveOperationException | RuntimeException e) { sb.append("[?").append(e.getClass().getSimpleName()).append("] "); }
            }
        }
        return sb.toString();
    }

    public static String status() {
        long now = 0; int n = 0;
        synchronized (CPUS) { for (Object o : CPUS.keySet()) { now += ((Inv) o).nw$invSum(); n++; } }
        long in = initial.sum() + intermediates.sum() + loaded.sum(), out = pushed.sum() + storedBack.sum();
        String s; synchronized (SAMPLES) { s = SAMPLES.toString(); }
        return "craftLedger{cpus=" + n + " in{initial=" + initial.sum() + " intermediates=" + intermediates.sum() + " loaded=" + loaded.sum()
                + "} out{pushed=" + pushed.sum() + " storedBack=" + storedBack.sum() + "} cpuInvNow=" + now + " unattributedDelta=" + otherDelta.sum()
                + " invariant(in-out-now)=" + (in - out - now + otherDelta.sum()) + " submits=" + submits.sum() + " execCalls=" + execCalls.sum()
                + " execMismatch(must be 0)=" + execMismatch.sum() + " jobEnds=" + finishes.sum() + " notEmptyAtJobEnd=" + notEmptyAtEnd.sum()
                + " samples=" + s + "}";
    }

    public static long invariant() {
        long now = 0;
        synchronized (CPUS) { for (Object o : CPUS.keySet()) now += ((Inv) o).nw$invSum(); }
        return initial.sum() + intermediates.sum() + loaded.sum() - pushed.sum() - storedBack.sum() - now + otherDelta.sum();
    }
}
