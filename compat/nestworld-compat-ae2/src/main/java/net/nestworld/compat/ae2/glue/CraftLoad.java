package net.nestworld.compat.ae2.glue;

import appeng.api.config.Actionable;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.me.Grid;
import com.google.common.collect.ImmutableSet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;

/**
 * AE2-UNPIN-001 TEST-ONLY crafting load (flag {@code testCraftLoad=<jobs>x<amount>}, rig only, never on live). Submits real
 * crafting jobs on the largest grid through AE2's own server API — the same calls a player's crafting terminal makes on
 * MAIN (CraftingService.beginCraftingCalculation → submitJob with a machine action source and a requester) — and keeps
 * them running for the whole run by re-submitting each finished job. Chooses up to {@code jobs} craftable keys whose plans
 * need no missing items, preferring diverse pattern targets (molecular assembler / Mekanism / MasterfulMachinery / other).
 * <p>Delivery check: for every finished job, the final output offered to the requester (MODULATE) equals the requested
 * amount; the requester accepts nothing, so AE2 stores the output in the network exactly as for a requester-less job.
 */
public final class CraftLoad implements ICraftingRequester, ICraftingSimulationRequester {
    static final String SPEC = net.nestworld.compat.ae2.glue.RigTools.property("testCraftLoad", "");
    public static final boolean ON = !SPEC.isBlank();
    static final int START_TICK = net.nestworld.compat.ae2.glue.RigTools.integer("testCraftLoadStartTick", 400);

    private static CraftLoad INSTANCE;
    final int jobs; final long amount;
    Grid grid;
    IActionSource src;
    final List<Slot> slots = new ArrayList<>();
    final Map<ICraftingLink, long[]> links = new ConcurrentHashMap<>();   // link -> {requested, delivered}
    final Map<String, LongAdder> submitFail = new ConcurrentHashMap<>();
    final LongAdder started = new LongAdder(), finished = new LongAdder(), cancelled = new LongAdder(), calcFail = new LongAdder(),
            deliveredMismatch = new LongAdder(), deliveredUnits = new LongAdder(), requestedUnits = new LongAdder(),
            expectedUnits = new LongAdder(), shortDelivery = new LongAdder();
    String selection = "-", phase = "waiting", gridInfo = "-", placedInfo = "-";
    boolean placed;
    static final int CPUS_TO_PLACE = net.nestworld.compat.ae2.glue.RigTools.integer("testCraftLoadCpus", 8);
    List<Object[]> probing;                                              // {key, future}
    final List<String> mismatchSamples = new ArrayList<>();

    static final class Slot {
        final AEKey key; final String targets;
        Future<ICraftingPlan> calc; ICraftingLink link; int cooldownUntil;
        Slot(AEKey key, String targets) { this.key = key; this.targets = targets; }
    }

    private CraftLoad(int jobs, long amount) { this.jobs = jobs; this.amount = amount; }

    public static void init() {
        if (!ON) return;
        String[] p = SPEC.split("x");
        INSTANCE = new CraftLoad(Integer.parseInt(p[0]), Long.parseLong(p[1]));
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ServerTickEvent e) -> {
            if (e.phase == TickEvent.Phase.END) INSTANCE.tick(e.getServer());
        });
    }

    // ------------------------------------------------------------------ AE2 requester surface
    @Override public IGridNode getActionableNode() { return grid == null ? null : grid.getPivot(); }
    @Override public IActionSource getActionSource() { return src; }
    @Override public ImmutableSet<ICraftingLink> getRequestedJobs() { return ImmutableSet.copyOf(links.keySet()); }

    @Override
    public long insertCraftedItems(ICraftingLink link, AEKey what, long amount, Actionable mode) {
        if (mode == Actionable.MODULATE) {
            long[] r = links.get(link);
            if (r != null) synchronized (r) { r[1] += amount; }
            deliveredUnits.add(amount);
        }
        return 0;   // accept nothing: AE2 stores the output in the network (same as a requester-less job)
    }

    @Override
    public void jobStateChange(ICraftingLink link) {
        long[] r = links.remove(link);
        if (r == null) return;
        if (link.isCanceled()) { cancelled.increment(); return; }
        if (link.isDone()) {
            finished.increment();
            requestedUnits.add(r[2]);
            expectedUnits.add(r[0]);
            if (r[1] < r[2]) shortDelivery.increment();
            if (r[0] != r[1]) {
                deliveredMismatch.increment();
                synchronized (mismatchSamples) { if (mismatchSamples.size() < 6) mismatchSamples.add("requested=" + r[2] + " expected=" + r[0] + " delivered=" + r[1]); }
            }
        }
    }

    // ------------------------------------------------------------------ driver (MAIN, server tick end)
    private void tick(MinecraftServer server) {
        int t = server.getTickCount();
        if (t < START_TICK) return;
        if (grid == null) {
            // the largest grid that has a crafting CPU (log the top grids for the report)
            StringBuilder top = new StringBuilder();
            var all = new ArrayList<Grid>();
            for (Grid g : appeng.hooks.ticking.TickHandler.instance().getGridList()) all.add(g);
            all.sort((x, y) -> Integer.compare(y.size(), x.size()));
            for (int i = 0; i < Math.min(8, all.size()); i++)
                top.append(all.get(i).size()).append("n/").append(all.get(i).getCraftingService().getCpus().size()).append("cpu ");
            // the largest grid must be the one with CPUs; if it has none (rig world: the owner's CPUs are not in the loaded
            // area), the fixture places single-block CPUs (256k crafting storage + accelerator) next to free cable sides of
            // the largest grid once — the same as a player placing CPU blocks; the world is restored from the snapshot per run
            if (!all.isEmpty() && all.get(0).getCraftingService().getCpus().isEmpty() && !placed) {
                placed = true;
                placedInfo = placeCpus(all.get(0), CPUS_TO_PLACE);
                Ae2Compat.LOG.info("[nestworld-compat-ae2] CRAFT-LOAD placed CPUs: {}", placedInfo);
                return;
            }
            if (!all.isEmpty() && !all.get(0).getCraftingService().getCpus().isEmpty()) grid = all.get(0);
            if (grid == null || grid.getPivot() == null) { grid = null; if (t % 200 == 0) Ae2Compat.LOG.info("[nestworld-compat-ae2] CRAFT-LOAD no grid with a CPU yet: {} loadedCpus={}", top, CraftLedger.cpuCensus()); return; }
            gridInfo = "grid nodes=" + grid.size() + " cpus=" + grid.getCraftingService().getCpus().size() + " largestGrids[nodes/cpus]=" + top;
            Ae2Compat.LOG.info("[nestworld-compat-ae2] CRAFT-LOAD {}", gridInfo);
            src = IActionSource.ofMachine(this);
            phase = "probing";
        }
        ServerLevel level = server.overworld();
        var cs = grid.getCraftingService();
        if (probing == null) {
            var keys = new ArrayList<>(cs.getCraftables(k -> true));
            keys.sort((a, b) -> a.toString().compareTo(b.toString()));
            probing = new ArrayList<>();
            for (int i = 0; i < keys.size() && probing.size() < 120; i += Math.max(1, keys.size() / 120))
                probing.add(new Object[] { keys.get(i), cs.beginCraftingCalculation(level, this, keys.get(i), amount, CalculationStrategy.REPORT_MISSING_ITEMS) });
            return;
        }
        if (slots.isEmpty()) {
            for (Object[] p : probing) if (!((Future<?>) p[1]).isDone()) return;
            // choose diverse: greedy by new target classes
            java.util.Set<String> seen = new java.util.HashSet<>();
            List<Object[]> ok = new ArrayList<>();
            for (Object[] p : probing) {
                try {
                    ICraftingPlan plan = ((Future<ICraftingPlan>) p[1]).get();
                    if (plan == null || plan.simulation()) continue;
                    ok.add(new Object[] { p[0], targetsOf(cs, plan) });
                } catch (Exception e) { calcFail.increment(); }
            }
            for (Object[] o : new ArrayList<>(ok)) {                     // one molecular-assembler (crafting pattern) job first
                if (((String) o[1]).contains("crafting-pattern")) { ok.remove(o); for (String x : ((String) o[1]).split(",")) seen.add(x); slots.add(new Slot((AEKey) o[0], (String) o[1])); break; }
            }
            while (slots.size() < jobs && !ok.isEmpty()) {
                Object[] best = null; int bestNew = -1;
                for (Object[] o : ok) {
                    int n = 0;
                    for (String s : ((String) o[1]).split(",")) if (!seen.contains(s)) n++;
                    if (n > bestNew) { bestNew = n; best = o; }
                }
                ok.remove(best);
                for (String s : ((String) best[1]).split(",")) seen.add(s);
                slots.add(new Slot((AEKey) best[0], (String) best[1]));
            }
            StringBuilder sb = new StringBuilder();
            for (Slot s : slots) sb.append(s.key).append("->[").append(s.targets).append("] ");
            selection = "probed=" + probing.size() + " plannable=" + (ok.size() + slots.size()) + " chosen=" + sb;
            Ae2Compat.LOG.info("[nestworld-compat-ae2] CRAFT-LOAD selection: {}", selection);
            phase = "running";
            return;
        }
        for (Slot s : slots) {
            if (s.link != null) {
                if (s.link.isDone() || s.link.isCanceled()) { s.link = null; s.cooldownUntil = t + 20; }
                continue;
            }
            if (t < s.cooldownUntil) continue;
            if (s.calc == null) { s.calc = cs.beginCraftingCalculation(level, this, s.key, amount, CalculationStrategy.REPORT_MISSING_ITEMS); continue; }
            if (!s.calc.isDone()) continue;
            ICraftingPlan plan;
            try { plan = s.calc.get(); } catch (Exception e) { calcFail.increment(); s.calc = null; s.cooldownUntil = t + 100; continue; }
            s.calc = null;
            if (plan == null || plan.simulation()) { submitFail.computeIfAbsent("missingItems", k -> new LongAdder()).increment(); s.cooldownUntil = t + 100; continue; }
            var r = cs.submitJob(plan, this, null, false, src);
            if (r.successful() && r.link() != null) {
                // expected final output = what the plan's patterns produce of the final key (AE2 rounds up to whole crafts)
                long expect = 0;
                for (var e : plan.patternTimes().entrySet())
                    for (var o : e.getKey().getOutputs()) if (o.what().equals(plan.finalOutput().what())) expect += o.amount() * e.getValue();
                links.put(r.link(), new long[] { Math.max(expect, plan.finalOutput().amount()), 0, plan.finalOutput().amount() });
                s.link = r.link();
                started.increment();
            } else {
                submitFail.computeIfAbsent(String.valueOf(r.errorCode()), k -> new LongAdder()).increment();
                s.cooldownUntil = t + 40;
            }
        }
    }

    /** Place {@code n} two-block CPUs (256k storage + accelerator, a valid 1x1x2 cluster) on free sides of cables of grid g. */
    private static String placeCpus(Grid g, int n) {
        var storage = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(new net.minecraft.resources.ResourceLocation("ae2", "256k_crafting_storage"));
        var accel = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(new net.minecraft.resources.ResourceLocation("ae2", "crafting_accelerator"));
        StringBuilder sb = new StringBuilder();
        java.util.Set<Long> used = new java.util.HashSet<>();
        int done = 0;
        for (var node : g.getNodes()) {
            if (done >= n) break;
            if (!(node.getOwner() instanceof appeng.parts.AEBasePart part) || part.getHost() == null) continue;
            var host = part.getHost();
            if (host.getPart(null) == null) continue;                      // needs the centre cable
            var be = host.getBlockEntity();
            if (!(be.getLevel() instanceof ServerLevel lvl)) continue;
            for (var d : net.minecraft.core.Direction.values()) {
                if (d.getAxis() == net.minecraft.core.Direction.Axis.Y || host.getPart(d) != null) continue;
                var p1 = be.getBlockPos().relative(d);
                var p2 = p1.relative(d);
                if (used.contains(p1.asLong()) || used.contains(p2.asLong())) continue;
                if (lvl.getChunkSource().getChunkNow(p2.getX() >> 4, p2.getZ() >> 4) == null) continue;
                if (!lvl.getBlockState(p1).isAir() || !lvl.getBlockState(p2).isAir()) continue;
                // keep the 2-block cluster isolated from other crafting blocks
                boolean clash = false;
                for (var q : new net.minecraft.core.BlockPos[] { p1, p2 }) for (var d2 : net.minecraft.core.Direction.values()) {
                    var nb = lvl.getBlockState(q.relative(d2)).getBlock();
                    if (nb instanceof appeng.block.crafting.CraftingUnitBlock && !q.relative(d2).equals(p1) && !q.relative(d2).equals(p2)) clash = true;
                }
                if (clash) continue;
                lvl.setBlock(p1, storage.defaultBlockState(), 3);
                lvl.setBlock(p2, accel.defaultBlockState(), 3);
                for (var q : new net.minecraft.core.BlockPos[] { p1, p2 }) for (var d2 : net.minecraft.core.Direction.values()) used.add(q.relative(d2).asLong());
                used.add(p1.asLong()); used.add(p2.asLong());
                sb.append(lvl.dimension().location()).append(' ').append(p1.toShortString()).append(' ');
                done++;
                break;
            }
        }
        return "placed=" + done + " at " + sb;
    }

    private static String targetsOf(appeng.api.networking.crafting.ICraftingService cs, ICraftingPlan plan) {
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (var details : plan.patternTimes().keySet()) {
            if (details instanceof appeng.crafting.pattern.AECraftingPattern) out.add("crafting-pattern");
            if (!(cs instanceof appeng.me.service.CraftingService svc)) continue;
            for (var prov : svc.getProviders(details)) {
                out.add(prov.getClass().getSimpleName());
                try {
                    var f = appeng.helpers.patternprovider.PatternProviderLogic.class.getDeclaredField("host");
                    f.setAccessible(true);
                    if (prov instanceof appeng.helpers.patternprovider.PatternProviderLogic ppl) {
                        var host = (appeng.helpers.patternprovider.PatternProviderLogicHost) f.get(ppl);
                        var be = host.getBlockEntity();
                        for (var d : host.getTargets()) {
                            var nb = be.getLevel().getBlockEntity(be.getBlockPos().relative(d));
                            if (nb != null) {
                                var k = net.minecraft.world.level.block.entity.BlockEntityType.getKey(nb.getType());
                                if (k != null) out.add(k.getNamespace().equals("appliedenergistics2") || k.getNamespace().equals("ae2") ? k.toString() : k.getNamespace() + ":*");
                            }
                        }
                    }
                } catch (ReflectiveOperationException ignored) {}
            }
        }
        return String.join(",", out);
    }

    public static String status() {
        if (INSTANCE == null) return "craftLoad{off}";
        CraftLoad c = INSTANCE;
        Map<String, Long> sf = new TreeMap<>();
        c.submitFail.forEach((k, v) -> sf.put(k, v.sum()));
        String ms; synchronized (c.mismatchSamples) { ms = c.mismatchSamples.toString(); }
        return "craftLoad{spec=" + SPEC + " phase=" + c.phase + " started=" + c.started.sum() + " finished=" + c.finished.sum()
                + " cancelled=" + c.cancelled.sum() + " inFlight=" + c.links.size() + " calcFail=" + c.calcFail.sum() + " submitFail=" + sf
                + " requestedUnitsFinished=" + c.requestedUnits.sum() + " expectedUnitsFinished=" + c.expectedUnits.sum() + " deliveredUnits=" + c.deliveredUnits.sum()
                + " SHORT-DELIVERY(must be 0)=" + c.shortDelivery.sum() + " DELIVERY-MISMATCH(expected!=delivered, must be 0)=" + c.deliveredMismatch.sum() + " samples=" + ms + " " + c.gridInfo + " selection=" + c.selection + "}";
    }
}
