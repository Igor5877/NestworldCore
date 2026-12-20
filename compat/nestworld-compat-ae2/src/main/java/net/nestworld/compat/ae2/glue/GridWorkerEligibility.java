package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGridNode;
import appeng.me.Grid;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * AE2-GRID-DOMAIN-001 G1 / 0.10.10 WORKER-ALLOWLIST: which grids may run their phases on the grid worker. Until 0.10.9
 * this was a DENY list of simple class names (fail-open: an unknown machine class went to the worker). Since 0.10.10 it
 * is an ALLOW list of FULL class names, each with the role under which the addon audited it; a grid is eligible only
 * when every machine class (= every grid-node owner class) is on the list, its role's coverage is active (e.g. the
 * AdvancedAE crafting CPU only with the audited MAIN-service mixins applied, {@link MixinProof}), and none is on the
 * deny list. Exact class match: subclasses and packages are never implied. Anything else runs inline on MAIN.
 *
 * <p>No timer cache: the verdict is recomputed on every call from {@link Grid#getMachineClasses()} (a set of classes,
 * typically tens) with a per-class memo; a node replaced by another class without a size change is seen at the next
 * submission. Kill switch (back to the 0.10.9 deny-list): {@code -Dnestworld.compatAe2.workerAllowlist=false}.
 * MAIN only (called from {@link WorkerAdmission}).
 */
final class GridWorkerEligibility {
    static final boolean ALLOWLIST = !"false".equals(System.getProperty("nestworld.compatAe2.workerAllowlist"));
    /** Classes whose grid-tick work touches ENTITIES, the CHUNK SYSTEM or WORLD BLOCKS: never on the worker. */
    private static final Set<String> DENY = Set.of(
            "AnnihilationPlanePart", "FormationPlanePart", "IdentityAnnihilationPlanePart",
            "SpatialIOPortBlockEntity", "SpatialPylonBlockEntity", "SpatialAnchorBlockEntity",
            "PartActiveFormationPlane", "PartExFormationPlane", "PartExAnnihilationPlane"); // ExtendedAE

    enum Role {
        NO_TOUCH("node host / part that never touches a neighbour (GridOwnership NO_TOUCH lists)"),
        CABLE("cable / fiber / acceptor part: node only"),
        MAIN_SERVICED("device tick served on MAIN (MainServiced HOSTS/PARTS)"),
        GUARDED_INTERFACE("interface inventory under P(G) / local locks (InterfaceInvGuardMixin, ChestGuard)"),
        BUS("import/export bus: BusTransit (model A) or AE2 inline path under the domain lease (B)"),
        STORAGE_BUS("storage bus: NetworkStorage mount, class-2 rules of GridOwnership"),
        EMITTER("level emitter: reads network / energy state only"),
        P2P("P2P tunnel: forwards fail-closed (P2POwnership), ME tunnel = topology"),
        AE2_CPU("AE2 crafting CPU: provider calls MAIN-serviced (CraftingCpuMainServiceMixin)"),
        ADV_CPU("AdvancedAE crafting CPU: provider calls MAIN-serviced (AdvCraftingCpuMainServiceMixin)");
        final String what;
        Role(String what) { this.what = what; }
    }

    /** Full class name → audited role. Derived from GridOwnership NO_TOUCH_*, MainServiced HOSTS/PARTS, the bus transit /
     *  interface guard / storage-bus coverage and the AE2 / AdvancedAE CPU MAIN-service mixins. */
    static final Map<String, Role> ALLOWED;
    static {
        Map<String, Role> m = new HashMap<>();
        for (String c : new String[] {
                "appeng.blockentity.storage.DriveBlockEntity", "appeng.blockentity.networking.ControllerBlockEntity",
                "appeng.blockentity.networking.EnergyCellBlockEntity", "appeng.blockentity.networking.CreativeEnergyCellBlockEntity",
                "appeng.blockentity.crafting.CraftingMonitorBlockEntity", "appeng.blockentity.qnb.QuantumBridgeBlockEntity",
                "appeng.blockentity.networking.EnergyAcceptorBlockEntity", "appeng.blockentity.misc.GrowthAcceleratorBlockEntity",
                "com.glodblock.github.extendedae.common.tileentities.TileWirelessConnector",
                "com.glodblock.github.extendedae.common.tileentities.TileWirelessHub",
                "com.glodblock.github.extendedae.common.tileentities.TileExDrive",
                "com.glodblock.github.appflux.common.tileentities.TileFluxAccessor",
                "appeng.parts.reporting.ItemTerminalPart", "appeng.parts.reporting.CraftingTerminalPart",
                "appeng.parts.encoding.PatternEncodingTerminalPart", "appeng.parts.reporting.PatternAccessTerminalPart",
                "appeng.parts.reporting.PanelPart", "appeng.parts.reporting.SemiDarkPanelPart", "appeng.parts.reporting.DarkPanelPart",
                "appeng.parts.reporting.ConversionMonitorPart", "appeng.parts.reporting.StorageMonitorPart",
                "com.glodblock.github.extendedae.common.parts.PartExCraftingTerminal",
                "com.glodblock.github.extendedae.common.parts.PartExPatternAccessTerminal",
                "com.almostreliable.merequester.terminal.RequesterTerminalPart",
                "com.glodblock.github.appflux.common.parts.PartFluxAccessor",
                // EnderIO ME conduit: node owner is not a block entity; node lifecycle on the conduit BE's thread (topology gate)
                "com.enderio.conduits.common.integrations.ae2.AE2InWorldConduitNodeHost" })
            m.put(c, Role.NO_TOUCH);
        for (String c : new String[] { "appeng.parts.networking.GlassCablePart", "appeng.parts.networking.CoveredCablePart",
                "appeng.parts.networking.SmartCablePart", "appeng.parts.networking.CoveredDenseCablePart",
                "appeng.parts.networking.SmartDenseCablePart", "appeng.parts.networking.QuartzFiberPart",
                "appeng.parts.networking.EnergyAcceptorPart", "appeng.parts.misc.ToggleBusPart", "appeng.parts.misc.InvertedToggleBusPart" })
            m.put(c, Role.CABLE);
        for (String c : MainServiced.HOSTS) m.put(c, Role.MAIN_SERVICED);
        for (String c : MainServiced.PARTS) m.put(c, Role.MAIN_SERVICED);
        for (String c : new String[] { "appeng.parts.misc.InterfacePart", "appeng.blockentity.misc.InterfaceBlockEntity",
                "com.glodblock.github.extendedae.common.tileentities.TileExInterface",
                "com.glodblock.github.extendedae.common.parts.PartExInterface",
                "com.glodblock.github.extendedae.common.tileentities.TileOversizeInterface",
                "com.glodblock.github.extendedae.common.parts.PartOversizeInterface" })
            m.put(c, Role.GUARDED_INTERFACE);
        for (String c : new String[] { "appeng.parts.automation.ImportBusPart", "appeng.parts.automation.ExportBusPart",
                "com.glodblock.github.extendedae.common.parts.PartExExportBus", "com.glodblock.github.extendedae.common.parts.PartExImportBus" })
            m.put(c, Role.BUS);
        for (String c : new String[] { "appeng.parts.storagebus.StorageBusPart",
                "com.glodblock.github.extendedae.common.parts.PartPreciseStorageBus",
                "com.glodblock.github.extendedae.common.parts.PartTagStorageBus",
                "com.glodblock.github.extendedae.common.parts.PartModStorageBus" })
            m.put(c, Role.STORAGE_BUS);
        for (String c : new String[] { "appeng.parts.automation.StorageLevelEmitterPart", "appeng.parts.automation.EnergyLevelEmitterPart",
                "com.glodblock.github.extendedae.common.parts.PartThresholdLevelEmitter" })
            m.put(c, Role.EMITTER);
        for (String c : new String[] { "appeng.parts.p2p.MEP2PTunnelPart", "appeng.parts.p2p.ItemP2PTunnelPart",
                "appeng.parts.p2p.FluidP2PTunnelPart", "appeng.parts.p2p.FEP2PTunnelPart", "appeng.parts.p2p.RedstoneP2PTunnelPart",
                "appeng.parts.p2p.LightP2PTunnelPart", "me.ramidzkh.mekae2.ae2.ChemicalP2PTunnelPart" })
            m.put(c, Role.P2P);
        m.put("appeng.blockentity.crafting.CraftingBlockEntity", Role.AE2_CPU);
        m.put("net.pedroksl.advanced_ae.common.entities.AdvCraftingBlockEntity", Role.ADV_CPU);
        // TEST-ONLY (rig): treat these full class names as unknown, to force the MAIN fallback on a measured base
        for (String c : RigTools.property("testAllowlistRemove", "").split(",")) if (!c.isBlank()) m.remove(c.trim());
        ALLOWED = Map.copyOf(m);
        Map<String, String> rn = new HashMap<>();
        for (var e : ALLOWED.entrySet()) rn.put(e.getKey(), e.getValue().name());
        ROLE_NAMES = Map.copyOf(rn);
    }
    private static final Map<String, String> ROLE_NAMES;

    static final LongAdder eligibleChecks = new LongAdder(), denied = new LongAdder(), unknownRefusals = new LongAdder(),
            coverageRefusals = new LongAdder();
    private static volatile String lastDenied = "-";
    /** Refused class → count (status, `gridcensus allowlist`). */
    static final Map<String, LongAdder> REFUSED_CLASSES = new ConcurrentHashMap<>();
    private static final Map<Grid, String> LAST = new WeakHashMap<>();   // MAIN only: grid → last refusal (null = eligible)
    private GridWorkerEligibility() {}

    /** null ⇒ eligible; otherwise the first refusal reason. MAIN only. */
    static String refusal(Grid grid) {
        eligibleChecks.increment();
        // memo keyed by EVERY input of the pure verdict: the grid's topology generation (machine classes change only with
        // node add / remove) and the coverage-proof version (applied mixins) — not a timer
        long gen = ((NwGrid) grid).nw$topoGen(), proof = MixinProof.version();
        Object[] m = MEMO.get(grid);
        if (m != null && (long) m[0] == gen && (long) m[1] == proof) { memoHits.increment(); return (String) m[2]; }
        String why = null;
        for (Class<?> cls : grid.getMachineClasses()) {
            why = classRefusal(cls);
            if (why != null) break;
        }
        MEMO.put(grid, new Object[] { gen, proof, why });
        LAST.put(grid, why);
        if (why != null) { denied.increment(); lastDenied = why; }
        return why;
    }

    private static final Map<Grid, Object[]> MEMO = new WeakHashMap<>();   // MAIN only: {topoGen, proofVersion, verdict}
    static final LongAdder memoHits = new LongAdder();

    /** null ⇒ this machine class may run on the worker now. Pure function of the class, the lists and coverage state. */
    static String classRefusal(Class<?> cls) {
        String why = AdmissionLogic.classVerdict(cls.getName(), cls.getSimpleName(), DENY, ROLE_NAMES, ALLOWLIST,
                role -> coverage(Role.valueOf(role)));
        if (why != null && !why.startsWith("denied")) {
            boolean unknown = why.startsWith("class not on");
            (unknown ? unknownRefusals : coverageRefusals).increment();
            REFUSED_CLASSES.computeIfAbsent((unknown ? "unknown " : "coverage ") + why, k -> new LongAdder()).increment();
        }
        return why;
    }

    /** Role-specific coverage that must be ACTIVE (applied mixins), not only intended. null ⇒ active. */
    static String coverage(Role r) {
        return switch (r) {
            case AE2_CPU -> MixinProof.ae2CpuCovered() ? null : "AE2 CraftingCpuMainServiceMixin not applied";
            case ADV_CPU -> MixinProof.advCpuCoverage();
            default -> null;
        };
    }

    static String status() {
        int on = 0, off = 0;
        for (String s : LAST.values()) if (s == null) on++; else off++;
        StringBuilder sb = new StringBuilder("gridWorker eligibility: allowlist=" + ALLOWLIST + " (" + ALLOWED.size() + " classes) grids eligible=" + on
                + " inline=" + off + " checks=" + eligibleChecks.sum() + " memoHits=" + memoHits.sum() + " refusedUnknown=" + unknownRefusals.sum() + " refusedCoverage="
                + coverageRefusals.sum() + " lastDenied=" + lastDenied);
        REFUSED_CLASSES.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum())).limit(12)
                .forEach(e -> sb.append("\n  refused ").append(e.getValue().sum()).append("× ").append(e.getKey()));
        return sb.toString();
    }

    /** `gridcensus allowlist`: every loaded grid's machine classes with role / verdict (MAIN, read-only). */
    static String census() {
        StringBuilder sb = new StringBuilder("allow-list census (" + ALLOWED.size() + " audited classes, allowlist=" + ALLOWLIST + ")");
        for (Grid g : appeng.hooks.ticking.TickHandler.instance().getGridList()) {
            String why = null;
            StringBuilder cl = new StringBuilder();
            for (Class<?> c : g.getMachineClasses()) {
                String w = classRefusal(c);
                Role r = ALLOWED.get(c.getName());
                cl.append("\n    ").append(w == null ? "ok   " : "NO   ").append(c.getName()).append(r == null ? "" : " [" + r + "]");
                if (w != null && why == null) why = w;
            }
            sb.append("\n grid nodes=").append(g.size()).append(" verdict=").append(why == null ? "eligible" : "MAIN: " + why).append(cl);
        }
        return sb.toString();
    }

    /** Unused helper kept for the audit command: does this node's owner class appear on the deny list? */
    static boolean denies(IGridNode node) {
        Object o = node.getOwner();
        return o != null && DENY.contains(o.getClass().getSimpleName());
    }
}
