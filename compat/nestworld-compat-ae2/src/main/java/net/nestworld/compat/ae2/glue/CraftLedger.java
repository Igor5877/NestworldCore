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

    public interface Inv {
        long nw$invSum();
        /** per-key contents (0.10.10 per-key balance; AdvancedAE CPU). */
        default void nw$invKeys(java.util.Map<appeng.api.stacks.AEKey, Long> out) {}
    }

    public static void seen(Object logic) { CPUS.put(logic, Boolean.TRUE); }

    // ---------------------------------------------------------------- 0.10.10: per CPU kind + per-key balance (AdvancedAE CPU)
    /** CPU logics of kind "adv" — STRONG references (rig only): a collected entry must never look like an item movement. */
    private static final java.util.Set<Object> ADV = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    static final java.util.Map<String, LongAdder[]> BY_KIND = new java.util.concurrent.ConcurrentHashMap<>();   // kind → {initial, intermediates, pushed, stored}
    /** per key: Σ in − Σ out over the "adv" CPUs (in = submit / intermediate / load deltas, out = pushed / stored). */
    private static final java.util.Map<appeng.api.stacks.AEKey, Long> KEY_FLOW = new java.util.HashMap<>();
    private static final ThreadLocal<java.util.List<java.util.Map<appeng.api.stacks.AEKey, Long>>> KEY_STORED =
            ThreadLocal.withInitial(java.util.ArrayList::new);
    /** TEST-ONLY negative controls (rig): book one unit too few / one too many / swap two keys in the per-key flow once. */
    static final String TEST_KEY_FAULT = RigTools.property("testCraftKeyFault", "");
    private static volatile boolean faultDone;

    private static LongAdder[] kind(String k) {
        return BY_KIND.computeIfAbsent(k, x -> new LongAdder[] { new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder() });
    }

    public static void seen(Object logic, String kind) { seen(logic); if ("adv".equals(kind)) ADV.add(logic); }
    public static void submit(long d, String kind) { submit(d); kind(kind)[0].add(d); }
    public static void intermediate(long d, String kind) { intermediate(d); kind(kind)[1].add(d); }
    public static void stored(long d, String kind) { stored(d); kind(kind)[3].add(d); }

    public static java.util.Map<appeng.api.stacks.AEKey, Long> keys(Object logic) {
        java.util.Map<appeng.api.stacks.AEKey, Long> m = new java.util.HashMap<>();
        ((Inv) logic).nw$invKeys(m);
        return m;
    }

    private static void flow(appeng.api.stacks.AEKey k, long v) {
        if (v == 0) return;
        synchronized (KEY_FLOW) { KEY_FLOW.merge(k, v, Long::sum); }
    }

    /** in += (after − before) per key, sign +1. */
    public static void keyDelta(java.util.Map<appeng.api.stacks.AEKey, Long> before, Object logic, int sign) {
        var after = keys(logic);
        java.util.Set<appeng.api.stacks.AEKey> all = new java.util.HashSet<>(before.keySet());
        all.addAll(after.keySet());
        for (var k : all) flow(k, sign * (after.getOrDefault(k, 0L) - before.getOrDefault(k, 0L)));
    }

    private static final ThreadLocal<int[]> INSERT_DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    /** enter an insert: storeItems inside it are remembered until {@link #keyUnstoreSince}. */
    public static long keyStoredMark() { INSERT_DEPTH.get()[0]++; return KEY_STORED.get().size(); }

    /** storeItems: out += (before − after) per key; remembered so that an enclosing insert can book its own part. */
    public static void keyStored(java.util.Map<appeng.api.stacks.AEKey, Long> before, Object logic) {
        var after = keys(logic);
        java.util.Map<appeng.api.stacks.AEKey, Long> d = new java.util.HashMap<>();
        for (var e : before.entrySet()) {
            long v = e.getValue() - after.getOrDefault(e.getKey(), 0L);
            if (v != 0) { d.put(e.getKey(), v); flow(e.getKey(), -v); }
        }
        if (INSERT_DEPTH.get()[0] > 0) KEY_STORED.get().add(d);
    }

    /** an insert whose call ran storeItems inside: the stored part reduced the insert's delta — add it back to "in". */
    public static void keyUnstoreSince(long mark) {
        INSERT_DEPTH.get()[0]--;
        var l = KEY_STORED.get();
        while (l.size() > mark) {
            for (var e : l.remove(l.size() - 1).entrySet()) flow(e.getKey(), e.getValue());
        }
    }

    /** out += pushed units per key (snapshot taken before the call, booked on success in the calling context). */
    public static void pushedKeys(java.util.Map<appeng.api.stacks.AEKey, Long> snap, String kind) {
        long u = 0;
        for (var e : snap.entrySet()) { flow(e.getKey(), -e.getValue()); u += e.getValue(); }
        kind(kind)[2].add(u);
        if (!TEST_KEY_FAULT.isEmpty() && !faultDone && snap.size() >= 1) {
            var k = snap.keySet().iterator().next();
            switch (TEST_KEY_FAULT) {
                case "lose" -> { flow(k, -1); faultDone = true; }        // one unit booked out that never left: lost
                case "dupe" -> { flow(k, +1); faultDone = true; }        // one unit appeared: duplicated
                case "swap" -> {                   // same total, two keys exchanged (once a second key is in the flow)
                    appeng.api.stacks.AEKey other = null;
                    synchronized (KEY_FLOW) { for (var kk : KEY_FLOW.keySet()) if (!kk.equals(k)) { other = kk; break; } }
                    if (other != null) { flow(k, +1); flow(other, -1); faultDone = true; }
                }
                default -> {}
            }
        }
    }

    /** Σ_key |flow − now| over the "adv" CPUs, the number of keys ≠ 0 and samples. */
    public static String keyBalance() {
        java.util.Map<appeng.api.stacks.AEKey, Long> now = new java.util.HashMap<>();
        synchronized (ADV) { for (Object o : ADV) ((Inv) o).nw$invKeys(now); }
        java.util.Map<appeng.api.stacks.AEKey, Long> diff = new java.util.HashMap<>();
        synchronized (KEY_FLOW) { diff.putAll(KEY_FLOW); }
        for (var e : now.entrySet()) diff.merge(e.getKey(), -e.getValue(), Long::sum);
        long abs = 0, net = 0; int bad = 0; StringBuilder s = new StringBuilder();
        for (var e : diff.entrySet()) {
            if (e.getValue() == 0) continue;
            bad++; abs += Math.abs(e.getValue()); net += e.getValue();
            if (s.length() < 300) s.append(e.getKey()).append('=').append(e.getValue()).append(' ');
        }
        return "advKeyBalance{cpus=" + ADV.size() + " keys=" + diff.size() + " nonZeroKeys(must be 0)=" + bad + " absSum=" + abs + " net=" + net
                + (TEST_KEY_FAULT.isEmpty() ? "" : " testFault=" + TEST_KEY_FAULT + " injected=" + faultDone) + " samples=[" + s.toString().trim() + "]}";
    }

    static String byKind() {
        StringBuilder sb = new StringBuilder("byKind{");
        BY_KIND.forEach((k, a) -> sb.append(k).append("{initial=").append(a[0].sum()).append(" intermediates=").append(a[1].sum())
                .append(" pushed=").append(a[2].sum()).append(" stored=").append(a[3].sum()).append("} "));
        return sb.append('}').toString();
    }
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
                + " samples=" + s + "} " + byKind() + " " + keyBalance();
    }

    public static long invariant() {
        long now = 0;
        synchronized (CPUS) { for (Object o : CPUS.keySet()) now += ((Inv) o).nw$invSum(); }
        return initial.sum() + intermediates.sum() + loaded.sum() - pushed.sum() - storedBack.sum() - now + otherDelta.sum();
    }
}
