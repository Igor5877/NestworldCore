package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGridNode;
import appeng.me.Grid;
import appeng.parts.AEBasePart;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

/**
 * AE2-GRID-DOMAIN-001 model A (TZ §3″): which block entities PARTICIPATE in a grid and may therefore be owned by the AE2
 * domain while it runs that grid. Participants = every node host BE of the grid (all dimensions) + every BE adjacent to a
 * host (the NeighborAffinity scope: bus/interface/storage-bus/pattern-provider targets) + every member of a Core group
 * (e.g. a MasterfulMachinery multiblock) that such a neighbour belongs to, so a group never splits.
 *
 * <p>Fail-closed: a grid is NOT claimable (stays model B) when a non-host participant is type/mod-pinned to MAIN, a
 * participant chunk is not loaded, or the set exceeds {@link #MAX_PARTICIPANTS}. MAIN only.
 */
final class GridOwnership {
    static final int MAX_PARTICIPANTS = Integer.getInteger("nestworld.compatAe2.ownershipMax", 50_000);
    static final int RECHECK_TICKS = 200;

    record Participants(Map<ResourceKey<Level>, long[]> positions, Map<ResourceKey<Level>, String[]> types, String refusal,
                        Map<ResourceKey<Level>, BlockEntity[]> bes) {   // bes: identity at compute time (0.10.10 promotion check)
        /** Same claimable content (positions + expected types), regardless of object identity / recompute. */
        int size() { int n = 0; for (long[] a : positions.values()) n += a.length; return n; }

        boolean sameAs(Participants o) {
            if (o == null || !java.util.Objects.equals(refusal, o.refusal) || !positions.keySet().equals(o.positions.keySet())) return false;
            for (var e : positions.entrySet()) {
                if (!java.util.Arrays.equals(e.getValue(), o.positions.get(e.getKey()))) return false;
                if (!java.util.Arrays.equals(types.get(e.getKey()), o.types.get(e.getKey()))) return false;
            }
            return true;
        }
    }

    private static final Map<Grid, Object[]> CACHE = new WeakHashMap<>();   // {nodeCount, tick, Participants}
    static final LongAdder computed = new LongAdder(), refused = new LongAdder(), unloadedNeighbourRefusals = new LongAdder(),
            unloadedNeighbourSkipped = new LongAdder();
    static volatile String lastUnloadedNeighbourPart = "-";
    /** Last computed claimable set, by reason (owner request: claimedByReason=nodeHost / neighbor / MM-group). */
    static volatile int lastHosts, lastNeighbours, lastGroupMembers, lastTotal, lastForeign, lastTransitCovered, lastMainServiced, lastChestGuarded;
    /** Parts that never touch the block they face (fail-closed allowlist; everything else needs an adapter). */
    static final Set<String> NO_TOUCH_PARTS = Set.of("TerminalPart", "CraftingTerminalPart", "PatternEncodingTerminalPart",
            "PatternAccessTerminalPart", "PanelPart", "SemiDarkPanelPart", "DarkPanelPart", "ConversionMonitorPart", "StorageMonitorPart",
            // AE2-CUBEWARPER-MODEL-A-001 (2026-12-08, javap of AE2 15.4.10/15.4.12, ExtendedAE 1.4.22, merequester 1.2.1, AppliedFlux 1.3.7):
            // "TerminalPart" above never matched — the ME terminal class is ItemTerminalPart (15.4.10 too); no IGridTickable,
            // its only neighbour reaction is AbstractReportingPart.onNeighborChanged (light opacity, block callback)
            "ItemTerminalPart",
            // AbstractTerminalPart / AbstractDisplayPart subclasses without IGridTickable (same shape as the AE2 terminals above)
            "PartExCraftingTerminal", "PartExPatternAccessTerminal", "RequesterTerminalPart",
            // neighbour access only in IEnergyDistributor.distribute(), which runs in EnergyDistributeService.onLevelEndTick —
            // one synchronous MAIN call (AppFluxDistributeMainServiceMixin); the worker never touches the faced block
            "PartFluxAccessor");
    /** Whole-block hosts that never touch neighbouring block entities (fail-closed allowlist). */
    static final Set<String> NO_TOUCH_BLOCK_HOSTS = Set.of("DriveBlockEntity", "ControllerBlockEntity", "EnergyCellBlockEntity",
            "DenseEnergyCellBlockEntity", "CreativeEnergyCellBlockEntity", "CraftingBlockEntity", "CraftingMonitorBlockEntity",
            "QuantumBridgeBlockEntity", "SpatialPylonBlockEntity", "CableBusBlockEntity",
            // Fast-Live audit 2026-11-12 (tools beaudit.py): no direct neighbour access
            "EntropyCradleBE", "EntropyCradleCapacitorBE", "TileWirelessConnector", "TileWirelessHub", "TileExDrive",
            "ResearchPedestalTopBE",
            // own block-state setBlock only — covered by Core BlockMutationOp when run on the domain thread
            "AdvCraftingBlockEntity", "SuperAssemblerMatrixWallBlockEntity", "HybridCoreBlockEntity",
            // extendedae_plus 1.6.3: its only neighbour read (refreshLoadedFrameModels) is client-side only (onLoad isClientSide)
            "SuperAssemblerMatrixFrameBlockEntity",
            // whole onTick (neighbour random ticks + own storedPower) hops to MAIN: GrowthAcceleratorMainHopMixin
            // (same thread as before model A; the domain thread never touches the world for it)
            "GrowthAcceleratorBlockEntity",
            // AE2-UNPIN-001 stage 2 (bereach.py 2026-11-30): NO-TOUCH — crazyae2addons research-unit frame (node + controller
            // ref only); AE2 energy acceptor (no neighbour access; its FE ingress is the audited energy domain)
            "ResearchUnitFrameBE", "EnergyAcceptorBlockEntity",
            // AE2-CUBEWARPER-MODEL-A-001: AppliedFlux 1.3.7 flux accessor — not ticking; neighbour access only in distribute()
            // (MAIN-serviced, AppFluxDistributeMainServiceMixin); its FE capability is NetworkStorage ingress (P(G))
            "TileFluxAccessor");
    /** Node hosts whose grid-side API (MEStorage of an IStorageProvider, ICraftingProvider) reaches foreign mod state that
     *  is not serialised with the worker: a grid that contains one is never claimed (stays B = pinned-equivalent).
     *  AE2-CUBEWARPER-MODEL-A-001: Create Stock Bridge 0.2.0 — BridgeStorage.extract(MODULATE) issues a Create logistics
     *  request (GlobalLogisticsManager, packagers) and getAvailableStacks reads the summary its MAIN BE tick writes; on a
     *  claimed grid both would run on the AE2 worker concurrently with Create's own tickers (AE2-CREATESTOCKBRIDGE-AUDIT). */
    static final Set<String> REFUSE_BLOCK_HOSTS = Set.of("com.tom.stockbridge.ae.AEStockBridgeBlockEntity");
    static final LongAdder refusedForeignProvider = new LongAdder();
    /** TEST-ONLY negative control (rig): disable IFACE-PART-GUARD (the pre-0.10.0k registration hole). Never on live. */
    static final boolean TEST_NO_IFACE_PART_GUARD = net.nestworld.compat.ae2.glue.RigTools.flag("testNoIfacePartGuard");
    static final boolean SOUL_ADAPTER = Boolean.getBoolean("nestworld.compatAe2.soulAdapter");
    static final LongAdder soulAdapter = new LongAdder();
    static volatile String lastRefusal = "-";
    static final Set<String> TEST_ONLY_COVERED = Set.of(net.nestworld.compat.ae2.glue.RigTools.property("unpinTestCoveredTypes", "")
            .split(",")).stream().filter(x -> !x.isBlank()).collect(java.util.stream.Collectors.toUnmodifiableSet());

    private GridOwnership() {}

    static Participants participants(Grid grid, int tick) {
        // 0.10.10: keyed by the grid's topology generation (node add / remove, GridMixin), not by node count — a node replaced
        // by another without a size change is a new generation; the timer stays for neighbour changes (see §11)
        long n = ((NwGrid) grid).nw$topoGen();
        Object[] c = CACHE.get(grid);
        if (c != null && (long) c[0] == n && tick - (int) c[1] < RECHECK_TICKS) return (Participants) c[2];
        Participants p = compute(grid);
        CACHE.put(grid, new Object[] { n, tick, p });
        computed.increment();
        if (p.refusal != null) { refused.increment(); lastRefusal = p.refusal; }
        return p;
    }

    private static Participants compute(Grid grid) {
        OUT_BE.get().clear();
        Map<ResourceKey<Level>, Map<Long, String>> out = new HashMap<>();
        Set<Long> hostKeys = new HashSet<>();
        List<BlockEntity> hosts = new ArrayList<>();
        for (IGridNode node : grid.getNodes()) {
            Object o = node.getOwner();
            BlockEntity be = o instanceof BlockEntity b ? b : o instanceof AEBasePart part && part.getHost() != null ? part.getHost().getBlockEntity() : null;
            if (be == null || !(be.getLevel() instanceof ServerLevel)) continue;
            if (hostKeys.add(key(be))) hosts.add(be);
        }
        int mainServiced = 0, chestGuarded = 0;
        for (BlockEntity h : hosts) {
            if (REFUSE_BLOCK_HOSTS.contains(h.getClass().getName())) {
                refusedForeignProvider.increment();
                note("refused host " + h.getClass().getName());
                if (!census) return refuse("storage/crafting provider with foreign side effects: " + h.getClass().getName()
                        + " at " + h.getBlockPos().toShortString());
            }
        }
        for (BlockEntity h : hosts) {
            if (MainServiced.host(h)) { mainServiced++; continue; }   // MVP-001: not claimed, its BE tick stays on MAIN
            put(out, h);
        }
        int neighbours = 0, groupMembers = 0, foreignNeighbours = 0, transitCovered = 0, uncoveredHosts = 0;
        String lastForeignType = "-";
        for (BlockEntity h : hosts) {
            ServerLevel level = (ServerLevel) h.getLevel();
            boolean partHost = h instanceof appeng.api.parts.IPartHost;
            if (!partHost && MainServiced.host(h)) continue;                 // MVP-001: MAIN-serviced host (not claimed)
            if (!partHost && MainServiced.isInterface(h)) {                  // MVP-001: interface on the worker under P(G)
                if (registerInterface(h)) { chestGuarded++; continue; }
                return refuse("interface inventory not guardable: " + h.getClass().getName());
            }
            if (!partHost && !NO_TOUCH_BLOCK_HOSTS.contains(h.getClass().getSimpleName())) {
                note("block host " + h.getClass().getName());
                if (!census) return refuse("uncovered block host (no transit/snapshot adapter yet): " + h.getClass().getName());
                uncoveredHosts++;
                continue;
            }
            // IFACE-PART-GUARD (2026-12-02): every interface PART of a claimed host is guarded, whatever its neighbour is.
            // Registration used to happen only further down, after the neighbour-type filter: an interface part facing an
            // untyped neighbour (curvy_pipes) or air stayed UNGUARDED while its tick ran on the worker and a MAIN pipe wrote
            // the same inventory (IJ1-A: worker extract -5 / MAIN insert +5 interleaved, no lock; AE2 "extraction mismatch").
            if (partHost && !TEST_NO_IFACE_PART_GUARD) {
                for (Direction d : Direction.values()) {
                    var ip = ((appeng.api.parts.IPartHost) h).getPart(d);
                    if (ip != null && !MainServiced.part(ip) && MainServiced.isInterface(ip) && registerInterface(ip)) chestGuarded++;
                }
            }
            for (Direction d : Direction.values()) {
                BlockPos np = h.getBlockPos().relative(d);
                if (level.getChunkSource().getChunkNow(np.getX() >> 4, np.getZ() >> 4) == null) {
                    // AE2-UNPIN-001 (2026-11-30): an unloaded neighbour matters only if something executed by the worker can
                    // reach it from this side. Whole-block NO_TOUCH hosts never touch neighbours; a part host side with no
                    // part, a NO_TOUCH part or a MAIN-serviced device (its tick runs on MAIN) reaches nothing from the worker.
                    // A chunk loading later changes the grid size / is re-checked within RECHECK_TICKS like any other change.
                    if (!partHost) { unloadedNeighbourSkipped.increment(); continue; }
                    var up = ((appeng.api.parts.IPartHost) h).getPart(d);
                    if (up == null || NO_TOUCH_PARTS.contains(up.getClass().getSimpleName()) || MainServiced.part(up)) {
                        unloadedNeighbourSkipped.increment();
                        continue;
                    }
                    // AE2-UNPIN-001 LATE-STORAGE-BUS (flag): a storage bus holding NullInventory touches nothing until its target
                    // chunk ticks; that transition is guarded at runtime (LateNeighbours)
                    if (up instanceof appeng.parts.storagebus.StorageBusPart lsb && LateNeighbours.accept(lsb, level, np)) continue;
                    unloadedNeighbourRefusals.increment();
                    lastUnloadedNeighbourPart = up.getClass().getName();
                    return refuse("neighbour chunk not loaded at " + level.dimension().location() + " " + np.toShortString()
                            + " faced by part " + up.getClass().getSimpleName() + " at " + h.getBlockPos().toShortString() + " side " + d);
                }
                BlockEntity nb = level.getBlockEntity(np);
                if (nb == null || hostKeys.contains(key(nb))) continue;
                if (nb instanceof appeng.api.networking.IInWorldGridNodeHost) continue;   // another grid's host: its own owner
                String type = typeOf(nb);
                if (type == null) continue;
                long[] group = CoreGroupMembers.groupOf(level, np);
                if (group != null && CoreGroupMembers.wholeGroupClaimSafe(level, np)) {
                    // class 1′: an adapter-validated complete group (MasterfulMachinery) is owned whole
                    for (long m : group) {
                        BlockEntity gbe = level.getBlockEntity(BlockPos.of(m));
                        if (gbe == null || typeOf(gbe) == null) return refuse("claim-safe group member missing at " + BlockPos.of(m).toShortString());
                        if (put(out, gbe)) groupMembers++;
                    }
                    continue;
                }
                if (!partHost) continue;                        // whole-block NO_TOUCH host never touches neighbours
                var part = ((appeng.api.parts.IPartHost) h).getPart(d);
                if (part == null || NO_TOUCH_PARTS.contains(part.getClass().getSimpleName())) continue;
                if (MainServiced.part(part)) { mainServiced++; continue; }   // MVP-001: device served on MAIN
                if (MainServiced.isInterface(part)) {                         // MVP-001: interface on the worker under P(G)
                    if (registerInterface(part)) { chestGuarded++; continue; }
                }
                // MVP-001 (owner 2026-11-12): hot-grid storage bus on a radioactive waste barrel — chemical facade ops are
                // synchronous MAIN calls (MekanismChemicalFacadeMainServiceMixin); valve / IF fluid laser base — the tank
                // objects are P(G)-guarded by identity (Mekanism/Forge/Titanium tank guard mixins)
                if (part instanceof appeng.parts.storagebus.StorageBusPart sb2 && grid.size() >= ChestGuard.MIN_NODES) {
                    if ("mekanism:radioactive_waste_barrel".equals(type)) { mainServiced++; continue; }
                    // AE2-UNPIN-001 SOUL-ADAPTER: soul laser base facade ops are synchronous MAIN calls (SoulStorageMainServiceMixin);
                    // valid only while the laser base itself is ticked by MAIN
                    if (SOUL_ADAPTER && "industrialforegoingsouls:soul_laser_base".equals(type) && BusTransit.domainIsMain(level, np, type)) {
                        mainServiced++; soulAdapter.increment(); continue;
                    }
                    if (("mekanism:thermal_evaporation_valve".equals(type) || "industrialforegoing:fluid_laser_base".equals(type))
                            && registerTanks(nb, d.getOpposite(), sb2)) { chestGuarded++; continue; }
                }
                // MVP-001: chemical P2P input of a hot grid — ingress serialised by P(G) (ChemicalP2PInputGuardMixin)
                if (part.getClass().getName().equals("me.ramidzkh.mekae2.ae2.ChemicalP2PTunnelPart") && grid.size() >= ChestGuard.MIN_NODES) {
                    chestGuarded++;
                    continue;
                }
                // MVP-001 storage-bus option (1), owner-approved exception: Sophisticated handler mounted by a storage bus
                // of the hot grid ⇒ serialised by P(G) for EVERY accessor (ChestGuard) ⇒ covered
                if ((part instanceof appeng.parts.storagebus.StorageBusPart || part.getClass().getName()
                        .equals("net.pedroksl.advanced_ae.common.parts.AdvancedIOBusPart")) && grid.size() >= ChestGuard.MIN_NODES
                        && (nb.getClass().getName().startsWith("net.p3pp3rf1y.sophisticatedstorage.")
                            // AE2-UNPIN-001 stage 2: placed backpack — same sophisticatedcore InventoryHandler (guarded)
                            || nb.getClass().getName().equals("net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackBlockEntity"))) {
                    Object wrapper = sophisticatedWrapper(nb);
                    if (wrapper != null) {
                        if (part instanceof appeng.parts.storagebus.StorageBusPart sb) ChestGuard.register(wrapper, sb);
                        if (ChestGuard.isGuarded(wrapper)) { chestGuarded++; continue; }
                    }
                }
                // AE2-UNPIN-001 TEST-ONLY (rig benchmark, never on live): treat these class-2 target types as covered so the
                // B→A gain of the hot grid can be measured before the real adapter exists. Default empty.
                if (TEST_ONLY_COVERED.contains(type)) { transitCovered++; continue; }
                if (part instanceof appeng.parts.automation.IOBusPart bus && BusTransit.transitSafe(bus, type)) {
                    transitCovered++;                            // class 2 via transit: NOT claimed, owner executes
                    continue;
                }
                // class 2 reached by a host without a transit-safe adapter: the grid stays model B (fallback, class 4)
                note("part " + part.getClass().getName() + " -> " + type
                        + (part instanceof appeng.parts.automation.IOBusPart b2 && BusTransit.manages(b2)
                                ? " (managed bus: " + BusTransit.whyNotTransitSafe(b2, type) + ")" : ""));
                foreignNeighbours++;
                lastForeignType = part.getClass().getSimpleName() + "->" + type;
            }
        }
        if (uncoveredHosts > 0) return refuse("uncovered block hosts: " + uncoveredHosts);
        if (foreignNeighbours > 0) return refuse("uncovered class-2 ingress: " + foreignNeighbours + " (e.g. " + lastForeignType + ")");
        int total = 0;
        for (var m : out.values()) total += m.size();
        if (total > MAX_PARTICIPANTS) return refuse("too many participants: " + total);
        lastHosts = hosts.size(); lastNeighbours = neighbours; lastGroupMembers = groupMembers; lastTotal = total;
        lastForeign = foreignNeighbours;
        lastMainServiced = mainServiced;
        lastChestGuarded = chestGuarded;
        lastTransitCovered = transitCovered;
        Map<ResourceKey<Level>, long[]> pos = new HashMap<>();
        Map<ResourceKey<Level>, String[]> types = new HashMap<>();
        Map<ResourceKey<Level>, BlockEntity[]> bes = new HashMap<>();
        for (var e : out.entrySet()) {
            var sorted = new java.util.TreeMap<>(e.getValue());
            e.getValue().clear();
            e.getValue().putAll(sorted);
            long[] p = new long[e.getValue().size()];
            String[] t = new String[p.length];
            int i = 0;
            BlockEntity[] b = new BlockEntity[p.length];
            Map<Long, BlockEntity> lb = OUT_BE.get().getOrDefault(e.getKey(), Map.of());
            for (var pe : e.getValue().entrySet()) { p[i] = pe.getKey(); t[i] = pe.getValue(); b[i] = lb.get(pe.getKey()); i++; }
            pos.put(e.getKey(), p);
            types.put(e.getKey(), t);
            bes.put(e.getKey(), b);
        }
        return new Participants(pos, types, null, bes);
    }

    /** Coverage census (read-only diagnostics): every uncovered (host/part → neighbour type) pair of the last
     *  computation, aggregated per grid size class. Fast-Live closes exactly the paths that appear here. */
    static final Map<String, java.util.concurrent.atomic.AtomicLong> COVERAGE = new java.util.concurrent.ConcurrentHashMap<>();
    static volatile boolean census;

    private static void note(String key) {
        if (census) COVERAGE.computeIfAbsent(key, k -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet();
    }

    static String coverage(int top) {
        var l = new ArrayList<>(COVERAGE.entrySet());
        l.sort((a, b) -> Long.compare(b.getValue().get(), a.getValue().get()));
        StringBuilder sb = new StringBuilder("ownership coverage census (uncovered paths, count = occurrences in computations):");
        for (int i = 0; i < Math.min(top, l.size()); i++) sb.append("\n  ").append(l.get(i).getValue().get()).append("  ").append(l.get(i).getKey());
        return sb.toString();
    }

    static Participants coverageOf(Grid grid) {
        census = true;
        try { return compute(grid); } finally { census = false; }
    }

    /** Identity-register the fluid tank object(s) behind a storage-bus target; false ⇒ not guardable (stays a blocker). */
    private static boolean registerTanks(BlockEntity be, Direction fromBus, appeng.parts.storagebus.StorageBusPart bus) {
        try {
            if (be.getClass().getName().startsWith("mekanism.")) {
                Object data = be.getClass().getMethod("getMultiblock").invoke(be);
                if (data == null) return false;
                Object in = data.getClass().getField("inputTank").get(data), out = data.getClass().getField("outputTank").get(data);
                if (in == null || out == null) return false;
                ChestGuard.register(in, bus);
                ChestGuard.register(out, bus);
                return true;
            }
            var h = be.getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.FLUID_HANDLER, fromBus).resolve().orElse(null);
            if (h instanceof net.minecraftforge.fluids.capability.templates.FluidTank tank) {
                ChestGuard.register(tank, bus);
                return true;
            }
            // Titanium MultiTankComponent$MultiTankCapabilityHandler: delegates to its FluidTankComponent list (each
            // guarded by TitaniumFluidTankGuardMixin) ⇒ register every inner tank by identity
            if (h != null && h.getClass().getName().equals("com.hrznstudio.titanium.component.fluid.MultiTankComponent$MultiTankCapabilityHandler")) {
                var f = h.getClass().getDeclaredField("tanks");
                f.setAccessible(true);
                java.util.List<?> tanks = (java.util.List<?>) f.get(h);
                if (tanks == null || tanks.isEmpty()) return false;
                for (Object t : tanks) {
                    if (!(t instanceof net.minecraftforge.fluids.capability.templates.FluidTank)) return false;
                }
                for (Object t : tanks) ChestGuard.register(t, bus);
                return true;
            }
            note("unguardable tank handler " + (h == null ? "null" : h.getClass().getName()) + " at " + be.getClass().getName());
            return false;
        } catch (ReflectiveOperationException | RuntimeException e) {
            note("tank registration failed " + be.getClass().getName() + ": " + e);
            return false;
        }
    }

    /** Lazily (here, not at construction: ExtendedAE Oversize swaps its inventories after the InterfaceLogic ctor)
     *  identity-register the interface's storage + config inventories with the logic as node source. */
    private static boolean registerInterface(Object host) {
        if (!(host instanceof appeng.helpers.InterfaceLogicHost ih)) return false;
        var logic = ih.getInterfaceLogic();
        if (logic == null || logic.getStorage() == null || logic.getConfig() == null) return false;
        ChestGuard.register(logic.getStorage(), logic);
        ChestGuard.register(logic.getConfig(), logic);
        return true;
    }

    private static Object sophisticatedWrapper(BlockEntity be) {
        try { return be.getClass().getMethod("getStorageWrapper").invoke(be); } catch (ReflectiveOperationException e) { return null; }
    }

    private static Participants refuse(String why) {
        return new Participants(Map.of(), Map.of(), why, Map.of());
    }

    /** BE identity per claimed position of the computation in progress (MAIN only; compute() is not reentrant). */
    private static final ThreadLocal<Map<ResourceKey<Level>, Map<Long, BlockEntity>>> OUT_BE = ThreadLocal.withInitial(HashMap::new);

    private static boolean put(Map<ResourceKey<Level>, Map<Long, String>> out, BlockEntity be) {
        String t = typeOf(be);
        if (t == null) return false;
        OUT_BE.get().computeIfAbsent(be.getLevel().dimension(), k -> new HashMap<>()).put(be.getBlockPos().asLong(), be);
        return out.computeIfAbsent(be.getLevel().dimension(), k -> new HashMap<>()).put(be.getBlockPos().asLong(), t) == null;
    }

    private static long key(BlockEntity be) {
        return be.getBlockPos().asLong() ^ ((long) System.identityHashCode(be.getLevel()) << 1);
    }

    private static String typeOf(BlockEntity be) {
        var k = BlockEntityType.getKey(be.getType());
        return k == null ? null : k.toString();
    }

    /** MAIN (NetDiag): the cached participant verdict of this grid — "claimable", the refusal text, or null (not computed). */
    static String verdictFor(Grid grid) {
        Object[] c = CACHE.get(grid);
        if (c == null) return null;
        Participants p = (Participants) c[2];
        return p.refusal() == null ? "claimable positions=" + p.size() : p.refusal();
    }

    /** MAIN: drop the cached participant set (LATE-STORAGE-BUS: a target chunk became FULL again). */
    static void invalidate(Grid grid) { CACHE.remove(grid); }

    static String status() {
        return "ownership participants: computed=" + computed.sum() + " refused=" + refused.sum() + " lastRefusal=" + lastRefusal
                + " | last claimable set: positions=" + lastTotal + " claimedByReason{nodeHost=" + lastHosts + " MM-group=" + lastGroupMembers
                + "} class-2 via transit (not claimed)=" + lastTransitCovered + " MAIN-serviced (MVP-001)=" + lastMainServiced + " P(G)-guarded chests=" + lastChestGuarded + " uncovered class-2 (keeps grid B)=" + lastForeign
                + " | unloadedNeighbour{refusals=" + unloadedNeighbourRefusals.sum() + " lastPart=" + lastUnloadedNeighbourPart
                + " skippedNoTouchSides=" + unloadedNeighbourSkipped.sum() + "} " + LateNeighbours.status() + " refusedForeignProvider=" + refusedForeignProvider.sum() + " soulAdapter{on=" + SOUL_ADAPTER + " accepted=" + soulAdapter.sum() + " testOnlyCovered=" + TEST_ONLY_COVERED + "}";
    }
}
