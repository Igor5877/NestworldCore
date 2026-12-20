# AE2-CUBEWARPER-MODEL-A-001 — AE2 model A on the Cube Warper 1.15 pack

Addon `nestworld-compat-ae2` 0.10.6 (branch `ae2-next`), Core 47.4.619-core-integration-1206, pack "Cube Warper 1.15"
(MC 1.20.1, ~156 server-side mods). Test copy `/root/cube-warper/core-test` only; the owner's server was not touched.
Evidence root: `/root/cube-warper/ae2-rig/` (runs/<name>/: console.log, probes, stop lines, tracer count).
Labels: CONFIRMED / STRONGLY INDICATED / CORRELATED / HYPOTHESIS / UNKNOWN.


## 0. Verdict (2026-12-09)

* **0.10.6 in PINNED mode (the owner's current configuration): safe to deploy** — final jar
  `/root/perf1b-rig/gate/nestworld-compat-ae2-0.10.6-all.jar` sha256 `6104cee3f6ebcdae8ec39e06dffe3fb2196baefcbf1e6151b27ddf7c4749b8e2`
  (clean `gradlew clean build` incl. unit tests from commit 82974c6ed; class files identical to the gated dev12). Changes that act
  in pinned mode: F2 neighbour affinity (flux accessor, ME chest — CONFIRMED hazard for the accessor, fixed and released
  correctly), F3 dispenser fix (CONFIRMED with negative control). PIN-LIVE with the owner's exact flags: startup ELIGIBLE,
  self-pin as before, clean stop. Everything else is model-A-only or rig-only (inert).
* **Model A on this pack: NOT ready to recommend.** Correctness on the synthetic base is good after the MAIN-READ-SNAPSHOT fix
  (all ledgers / detector / leaf locks / Mekanism counters 0, 60-min soak clean), but (1) it does not reduce MAIN time on this
  base (§5.5) — ~90 levels multiply AppliedFlux distribution round trips and per-level phases; (2) the read-race fix makes an
  open ME terminal cost MAIN up to one worker phase per tick (§5.2); (3) nothing was measured on the owner's real base. Next
  step if wanted: a snapshot-based listing for terminals, then a pair series on a copy of the owner's world.


## 1. Findings that concern the owner's CURRENT (pinned) server

| # | finding | label | what changes in 0.10.6 |
|---|---|---|---|
| F1 | AppliedFlux 1.3.7 `EnergyDistributeService.onLevelEndTick(Level)` ignores its level argument; AE2 calls every grid's `onLevelEndTick` once per loaded level per server tick. On this pack (~90 levels) every flux accessor / induction-card distributor pushes FE ~90× per tick, on MAIN. | CONFIRMED (decompiled source; measured 111 959 calls / 1 244 ticks = 90.0 per tick in S1-A) | nothing (lead decision: this IS the pack's behaviour on stock Forge; reducing calls changes gameplay). Costs: §6.1 |
| F2 | Two whole-block AE2-ecosystem hosts did not keep their neighbours on MAIN: the AppliedFlux flux accessor (its FE capability = `NetworkFEPower` → `NetworkStorage.insert/extract` on the caller's thread) and the AE2 ME Chest (fluid capability writes the cell; item input slot read by its MAIN tick). A region-ticked neighbour in the region-managed overworld reached the AE2 network / cell unserialised. | CONFIRMED for the accessor (AF2-OFF: a Thermal dynamo on REGION#0 made 2 397 `NetworkStorage.insert` calls from the region thread in 120 s, pinned mode; AF2-ON: dynamo on MAIN, 0); ME chest: mechanism CONFIRMED (hopper REGION#0 → MAIN), the unserialised write itself by code only (the detector does not window MAIN BE-tick writes) | `HostNeighborAffinityMixin` (flux accessor) + new `PoweredHostNeighborAffinityMixin` (ME chest is an `AENetworkPowerBlockEntity`) pin the six neighbours; released on removal / unload (AF2-ON: `released=12` after removing both, both neighbours back on REGION#0) |
| F3 | Upstream AE2 15.4.12 bug: `appeng.hooks.IBlockTool` declares `useOn` (not reobfuscated; 15.4.11: `m_6225_`), implementers only have `m_6225_` → a dispenser firing an entropy manipulator or color applicator throws `AbstractMethodError` in a block tick. | CONFIRMED (javap of 15.4.11 / 15.4.12; runtime §5) | version-scoped bridge mixin (§3.4) |
| F4 | Forced chunks of a `hexahedron:*` level after a restart | NOT REPRODUCED: a plain `/forceload` chunk in `hexahedron:the_void` is loaded and ticking after a restart on Core 619 AND on stock Forge 47.4.23 alike (furnace BurnTime 15 510 → 13 509 → 8 708 over 6 min on both; runs FL2-CORE / FL2-STOCK). The S1-A observation (rig box chunks not loaded ~6 min after start) is not explained; the rig re-forces its boxes at start (`rigbase load`) | — |
| F5 | aewireless cross-dimension link lost after a restart | caused by the RIG, not aewireless (CONFIRMED by code): aewireless saves `placerId` only when non-null; the builder placed transceivers without a placer, so the reloaded slave link has no owner uuid and never finds its master. Player-placed transceivers carry the player's UUID. With `rigbase link` re-setting the placer the grids re-merge after every restart (P4-A: 158 nodes, hex host `ownedByWorker=1b`). Not reproduced through the GUI (no client) | rig only |

Not found on this pack: the §12 (AE2-UNPIN-PLAN) "packaged crafters on region threads" class — no Packaged mods, and the
addon's self-pin covers all 11 AE2-ecosystem namespaces loaded here (`ae2, ae2ct, ae2wtlib, aeinfinitybooster, aewireless,
appflux, createstockbridge, enderio, expatternprovider, merequester, polyeng`; startup line in every run). Player paths
(ae2wtlib restock / magnet / pickup) run on MAIN: Core's `nestworld.player*RegionExecution` flags all default to false and
the pack does not set them (src/main/java/net/nestworld/region/NestworldTuning.java:1035, 1058, 1132, 1143).


## 2. Census — every jar of the pack that references AE2

Method: every jar in `mods/` (nested jar-in-jar included) scanned for the byte string `appeng/` in class files
(scratch script `census/scan.py`; 12 jars hit); classes that host grid nodes / implement `IGridTickable`, `IStorageProvider`,
`ICraftingProvider`, `IInWorldGridNodeHost` or touch `MEStorage` were read with `javap -p -c` and, for the add-ons, a
ForgeFlower decompile (scratchpad `dec/`). Connector: no Fabric-only jar is loaded (only the Forgified Fabric API, which
has no AE2 reference) — CONFIRMED by the scan. KubeJS: AE2 appears only in recipe / loot scripts (`server_scripts/ae2/*`,
`dimensional_mining.js`, `blockdrops.js`), no event script touches an AE2 block entity — CONFIRMED (grep).

Model-A classes (plan §1/§3): **NO_TOUCH** = claimable, the worker never touches a neighbour for it; **MAIN-serviced host /
part** = not claimed (BE tick stays on MAIN), device tick served on MAIN; **guarded** = inventory serialised by P(G) / local
lock; **transit** = bus neighbour half executed by the neighbour's owner (busTransit); **refuse** = the grid stays B
(pinned-equivalent, on MAIN); **DENY** = the grid never runs on the worker (GridWorkerEligibility).

| mod (jar sha256 prefix) | class / path | what it does that matters | classification (0.10.6) | evidence |
|---|---|---|---|---|
| AE2 15.4.12 (b9c59288…) | all audited AE2 classes | = 15.4.11 + 4 changed classes (AEItemKey tag copy, IBlockTool naming) | as on the rig; registry descriptor `AE2_15412` (0.10.4) | jar diff 12-06 (previous agent), re-checked IBlockTool with javap |
| | `ItemTerminalPart` (ME terminal) | no IGridTickable; only `AbstractReportingPart.onNeighborChanged` (light opacity) | **NO_TOUCH** (new: the list said `TerminalPart`, which never matched — the class is `ItemTerminalPart` in 15.4.10 too) | javap AbstractTerminalPart / AbstractReportingPart |
| | `InscriberBlockEntity` | grid tick `pushOutResult` → `InternalInventory.wrapExternal` (neighbour) | **MAIN-serviced host** (new; same as ExtendedAE inscriber / AE2 charger) | javap |
| | `ChestBlockEntity` (ME chest) | IStorageProvider of its own cell; item / fluid capabilities reach the cell on the caller's thread | **refuse** (uncovered block host, unchanged) + pinned-mode neighbour affinity (F2) | javap getCapability / inputInventory |
| | `IOPortBlockEntity`, `VibrationChamberBlockEntity` | own-inventory machines, not audited deeper | **refuse** (unchanged, fail-closed) | runtime census (refused grid R5) |
| | `hooks.BlockToolDispenseItemBehavior` | dispenser → `IBlockTool.useOn` → AbstractMethodError (F3) | upstream fix mixin, 15.4.12 only | javap + runtime |
| ExtendedAE 1.4.22 (3689f700…) | `TileExMolecularAssembler` | crafting threads `pushOut` → `Level.getBlockEntity(neighbour)` | **MAIN-serviced host** (new; like AE2's assembler) | javap CraftingThread.pushOut |
| | `TileCrystalFixer` | grid tick reads + `setBlockAndUpdate` the block in front | **MAIN-serviced host** (new; on the worker this is a Core UNHANDLED deferred setBlock) | javap doWork |
| | `PartExCraftingTerminal`, `PartExPatternAccessTerminal` | AbstractTerminalPart / AbstractDisplayPart, no tick | **NO_TOUCH** (new) | javap |
| | ex interface / oversize interface (block + part), ex pattern provider (block + part), ex IO port, ex inscriber, circuit cutter, ex drive, wireless connector / hub, ex import / export buses, precise / tag / mod storage buses, threshold emitter, active formation plane | unchanged since 1.4.21 except 6 classes (connector/hub blocks, tools, CraftingMatrixThread) | as before (interfaces guarded, providers / IO port / inscriber / cutter MAIN-serviced, buses transit (AuditedExtendedBuses), storage buses refuse unless guarded target, plane DENY, connector deferMixin) | 1.4.21→1.4.22 diff (previous agent) |
| | `TileExCharger`, `TileCaner` | own inventories; Caner uses AE2 `Platform.getFakePlayer` | **refuse** (uncovered block host, fail-closed; not audited further) | runtime census |
| AppliedFlux 1.3.7 (7673b0e4…, = the jar the addon compiles against) | `TileFluxAccessor`, `PartFluxAccessor` | not ticking; neighbour access only in `distribute()`, called from `EnergyDistributeService.onLevelEndTick` (MAIN-serviced in model A by `AppFluxDistributeMainServiceMixin`); FE capability = NetworkStorage ingress (P(G) in model A) | **NO_TOUCH** host / part (new) + F2 neighbour affinity for the block | decompiled; F1 numbers §6.1 |
| | FE strategies `FEStackImport/ExportStrategy` | bus strategies for FluxKey | transit: sha-pinned no-op / cursor audit (unchanged, `ItemNoopStrategies`, `ImportStrategyCursor`) | same jar sha |
| | interface / provider mixins (induction card) | distribution via the same service | MAIN-serviced (service mixin) | |
| merequester 1.2.1 (490de12b…) | `RequesterBlockEntity` | grid tick crafts / exports; `insertCraftedItems` from the CPU (worker in A) mutates `StorageManager` buffers — serialised with its MAIN-serviced device tick by P(G); a GUI request change on MAIN (`requestChanged` → `computeKnownAmount` → `NetworkStorage.getAvailableStacks`) reads the network without P(G) — the read class of every open ME terminal (§7) | **MAIN-serviced host** (unchanged) | decompiled |
| | `RequesterTerminalPart` | AbstractDisplayPart, no tick | **NO_TOUCH** (new) | decompiled + javap |
| aewireless 1.3.7 (e983da2e…) | `WirelessConnectBlockEntity` | BE tick every 20 ticks: `WirelessLink.update` creates / destroys grid connections, across dimensions; reads the global `WirelessData`; setBlocks its own CONNECTED state. No IGridTickable. `JoinWorldWireless` (LevelTickEvent END, MAIN) and `PartPlacementMixin` (player placement, MAIN) also change topology | **MAIN-serviced host** (new): BE tick on MAIN as today; every topology change from MAIN goes through `GridPhaseGate.topology` (awaitAll + P(G) of the affected grids) | decompiled; runtime cross-dimension link + mid-run relink (§5) |
| aeinfinitybooster 2.1.0 (8382278e…) | mixins on `WirelessAccessPointBlockEntity` (`setChunkForced` in `onReady`, `saveChanges`, `setRemoved`) and on the terminal host range | chunk forcing from the WAP's own lifecycle (MAIN: WAP is pinned and MAIN-serviced) and from inventory changes (player GUI, MAIN) | WAP **MAIN-serviced host** (unchanged); the worker never runs these | decompiled |
| ae2wtlib 15.3.3 (39e5cede…) | `AE2wtlibEvents.restock / insertStackInME`, `MagnetHandler` (LivingEntityUseItemEvent.Finish, RightClickBlock, EntityItemPickupEvent, item inventory tick) | MEStorage insert / extract and `getCachedInventory()` reads from the PLAYER's thread = MAIN on this server | no host. Ingress serialised by P(G) in model A (`NetworkStorageGridMixin`); cached-inventory read = read class (§7) | decompiled; Core player flags default false |
| EnderIO 6.2.18 (9d1471e6…) | `AE2InWorldConduitNodeHost` (ME conduit) | node owner is NOT a block entity → not a claimed participant; node created on the conduit BE's first tick, destroyed on removal, exposed sides changed by the conduit graph — all on the conduit BE's thread (enderio is self-pinned → MAIN) → `GridPhaseGate.topology`. Ticker `tickGraph` is empty; no IGridTickable | transparent link (no classification needed); a part facing a conduit block is classified by the part | decompiled; runtime: the conduit carries the main grid (netdiag through 106,150,66) |
| Create Stock Bridge 0.2.0 (5eda896c…) | `AEStockBridgeBlockEntity` | `BridgeStorage.extract(MODULATE)` issues a Create logistics request; `getAvailableStacks` reads the summary its MAIN BE tick writes; ICraftingProvider. On a claimed grid these run on the worker | **refuse** — explicit (`GridOwnership.REFUSE_BLOCK_HOSTS`, reason "storage/crafting provider with foreign side effects"); 0.10.5 refused it implicitly as an uncovered block host. HOSTS would be WRONG (storage calls come from whichever thread runs the network) | AE2-CREATESTOCKBRIDGE-AUDIT + runtime refusal |
| polyeng 0.1.1 (595eeacf…) | menu mixins on crafting / pattern-encoding terminal menus | server menu code, MAIN, terminal-local inventories | none | mixin config + javap |
| ae2ct 1.1.1 (0996cd73…) | `AE2CraftingPlanSummary` mixin, screens | plan summary data / client GUI | none | mixin config |
| alltheleaks 1.1.4 (fb72063a…) | `UntrackedIssue001` | removes the level from AE2's static `FakePlayer.FAKE_PLAYERS` WeakHashMap on LevelEvent.Unload (MAIN) | none; note: that map is also written by `Platform.getFakePlayer` from grid ticks (e.g. ExtendedAE Caner in a G1 phase on the worker) — two writers only at first creation per level; LOW, recorded | javap |
| Immersive Portals 3.0.7, Mekanism, Thermal, IE, Create, Sophisticated Backpacks, Storage Drawers | no AE2 reference | targets of buses / storage buses: buses → transit (any non-linked type); storage buses → refuse unless Sophisticated / guarded tank target | §3 / §4 |


## 3. Changes in 0.10.6 (only audited ones)

1. `GridOwnership.NO_TOUCH_PARTS` += `ItemTerminalPart`, `PartExCraftingTerminal`, `PartExPatternAccessTerminal`,
   `RequesterTerminalPart`, `PartFluxAccessor`; `NO_TOUCH_BLOCK_HOSTS` += `TileFluxAccessor`.
2. `MainServiced.HOSTS` += `com.aewireless.block.WirelessConnectBlockEntity`, ExtendedAE `TileCrystalFixer`,
   `TileExMolecularAssembler`, AE2 `InscriberBlockEntity`.
3. `GridOwnership.REFUSE_BLOCK_HOSTS` = { Create Stock Bridge `AEStockBridgeBlockEntity` } (explicit refusal with reason,
   counter `refusedForeignProvider`).
4. AE2-IBLOCKTOOL-USEON-001: new mixin config `nestworld_compat_ae2_fixes.mixins.json`, plugin `glue.UpstreamFixes`,
   mixin `fixes.mixin.BlockToolDispenseUseOnMixin` (WrapOperation on the `IBlockTool.useOn` call in
   `BlockToolDispenseItemBehavior.m_7498_`: an `Item` tool gets `Item.useOn` = reobf `m_6225_`, exactly what 15.4.11's
   interface call dispatched to; anything else: the original call). Applied only when AE2 = 15.4.12 AND the shipped
   `IBlockTool` has `useOn` and no `m_6225_` (bytecode probe at mixin-config load); independent of the startup gate and of
   every flag; kill switch `-Dnestworld.compatAe2.upstreamFixes=false`; status `nwcompatae2 upstreamfixes`.
   `StartupGate.UPSTREAM_FIX_TARGETS` lets exactly this mixin target this one changed AE2 class.
5. F2: `HostNeighborAffinityMixin` also pins the six neighbours of AE2 `ChestBlockEntity` and AppliedFlux
   `TileFluxAccessor` (pinned mode and model A alike; released on `setRemoved` / `onChunkUnloaded`).
6. MAIN-READ-SNAPSHOT (gridWorker only): `CraftCalcSnapshotIngressMixin` (CraftingService.beginCraftingCalculation) and a
   `getAvailableStacks` wrap in `NetworkStorageGridMixin` take P(G) for non-owner callers (§5.2); kill switch
   `-Dnestworld.compatAe2.mainReadSnapshot=false`.
7. Test fixed: `RegistryEquivalenceTest` now expects the 0.10.4 admissions (it had failed since f93f0fd39).
8. Rig only (inert without `rigTools=true`): `glue.RigBase` + `nwcompatae2 rigbase …` (base builder, tracer count);
   `CraftPushCensusMixin` counts pushed units before the call (a molecular assembler drains the input KeyCounters — the
   CPU ledger read 0 pushed units and reported execMismatch on a base whose crafting goes through assemblers: instrument
   bug, not a model A finding; S1-A vs P1-B0); `ReadRaceProbe` (`testReadRaceProbe`, `testReadRaceProbeLevel`);
   `rigbase link` re-sets the aewireless placer (F5).

Jars used in the gate (all from ae2-next, `/root/cube-warper/ae2-rig/jars/`): dev6 = classification + F3 (series 1); dev9/dev10
= + F2 affinity (accessor; dev10 also ME chest) + rig fixes; dev11 = + MAIN-READ-SNAPSHOT; dev12 = + probe variant = the
released class files.

## 4. The test base (`/root/cube-warper/ae2-rig/`)

Built by `build-base.sh` (RCON) on a fresh copy of the test world with the 0.10.6 jar and `rigTools=true`; code
`glue/RigBase.java` (AE2's own API: `PartHelper.setPart`, `PatternDetailsHelper.encode*` — each crafting pattern is decoded
by AE2 before use, drives / cells, interface / bus configs; modded blocks by registry id; EnderIO conduit and the
Sophisticated backpack by a fake player's item use). Snapshot `world-snapshot.tgz` (sha256 in `world-snapshot.sha256`);
every run restores it to `/dev/shm/ae2cw/world`. Channel mode infinite. Chunks force-loaded by the builder (and again by
`rigbase load` after start, §6.3).

| grid | where | contents → classification exercised |
|---|---|---|
| **main** (expected CLAIMABLE) | overworld (region-managed) 64 150 64 .. 108 | controller, creative energy cell, drive (creative cell oak log + cobblestone, 2×64k, fluid 64k, AppliedFlux creative FE cell), ExtendedAE ex drive (64k); export-bus → vanilla chest → hopper → ME interface (pipe ingress, interface lock); export/import-bus loops on a barrel, a Mekanism bin, an IE crate, a Sophisticated backpack (all **transit**), ExtendedAE ex export/import buses on a chest (transit), export bus → Mekanism logistical transporter → chest → import bus (region-ticked transmitter, Mekanism `fine`); interface part / ex interface block / oversize interface block / ex interface part / oversize interface part (stocking the tracer: **guarded**); AE2 pattern provider + molecular assembler (5 crafting patterns) and ExtendedAE ex provider + ex assembler (5 patterns) (**MAIN-serviced**); cable pattern providers / ex provider part → Mekanism crusher, Thermal pulverizer, EnderIO SAG mill (processing cobblestone → gravel; FE from AppliedFlux accessor block / part (**NO_TOUCH**); import bus back); ME terminal, crafting terminal, requester terminal, ex crafting terminal, ex pattern access terminal each facing a barrel (**NO_TOUCH**); ME Requester (keeps 64 sticks: crafting on demand), WAP + infinity booster card, charger + AE2 inscriber, ex IO port, ex inscriber, circuit cutter, crystal fixer with fuel and quartz blocks (**MAIN-serviced**); threshold level emitter; EnderIO ME conduit as a link to an energy cell; aewireless master transceiver (**MAIN-serviced**, topology) |
| **hex** | `hexahedron:the_void` (not region-managed, ticks on MAIN) 0 100 0 | creative energy cell, drive, export/import loop on a chest, ME interface, pattern provider + assembler, provider → Mekanism crusher with flux accessor, export bus → chest → hopper → interface PART (MAIN writer of an interface part: the IFACE-PART-GUARD negative control), aewireless slave → linked into **main** (one grid across two dimensions, ~142 nodes) |
| **refused** R1–R7 | overworld 64 150 96 | R1 storage bus → vanilla chest, R2 storage bus → Storage Drawers, R6 ExtendedAE tag storage bus → chest (**refuse**: uncovered class-2); R3 Create Stock Bridge + packager + chest (**refuse**: foreign provider); R4 formation plane (**DENY**); R5 ME chest, IO port, vibration chamber, ex charger (**refuse**: uncovered hosts); R7 dispenser with a charged entropy manipulator facing water (F3) |
| **affinity** (built per F2 run) | overworld 64 150 130 | flux accessor fed by a Thermal stirling dynamo (region-ticked, pushes FE into it), ME chest with a 64k cell fed by a region-ticked hopper |

Conservation tracer: 50 000 iron ingots put into **main** by `rigbase fill`; no pattern uses iron; only the loops move it.
`rigbase freeze` clears every export bus config, 90 s later `rigbase count` sums network (`getAvailableStacks`) + every
item handler in the stations + interface storages (+ transit heldNow). Exact at quiescence: build session 50 000 (delta 0,
pinned, after the freeze). Mekanism transporter contents in flight are not counted (they arrive within the 90 s).

Crafting load: `testCraftLoad=8x64` (CraftLoad fixture: 8 two-block CPUs placed once on the largest grid, 8 plannable jobs
re-submitted continuously; chosen on this base: chest, gravel (processing via machines), cobblestone slab / stairs / wall,
crafting table, lever, oak planks).

What the base is NOT: a real player base. It is small (~142 nodes vs 4 000 on the WP3B rig), has no player, no open
terminals, no storage bus on a guarded target (this pack has no Sophisticated Storage), no AE2 P2P, no spatial IO.


## 5. Gate (Core 47.4.619, Mekanism addon 0.3.3 `fine`, test copy, tmpfs world restored from the snapshot per run)

Arms: **B0** = the owner's current flags (no AE2 flag at all = pinned AE2) + rig instruments (`rigTools`, `ifaceLedger`,
`writeDetector`, `stallDump`) + craft load; **A** = B0 + `args/modelA.txt` (§8). One JVM at a time, CPUs 16-23, 420 s steady
per pair run. Columns from `summarize.py`; evidence `/root/cube-warper/ae2-rig/runs/<run>/`. MAIN mspt and worker/tick from
`gridcensus worker` (domainTick, whole run); "jobs" = CraftLoad jobs finished; tracer = `rigbase count` delta after freeze
(two counts 60 s apart where two values are shown).

| run | jar | MAIN mspt mean / p95 | worker/tick | transit ledger | iface ledger | detector CONFLICTS/OVERLAPS | CPU ledger / execMismatch | jobs fin. | leafLocks inlineUnderLock/flushSkipped | Mek upgradeAttempts/l1NestedBlocking | tracer | bad log lines | main grid |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| P1-B0 | dev6 | 5.15 / 7.57 | — | — | 0 | 0/0 | 0/0 | 543 | — | 0/0 | −1 | 0 | B (buses w/o transit) |
| P1-A | dev6 | 4.90 / 6.60 | 21.4 | 0 | 0 | 0/0 | 0/0 | 432 | 0/0 | 0/0 | −1 | 0 | CLAIMABLE, worker |
| P2-A (mid-run relink) | dev6 | 4.81 / 6.39 | 21.1 | 0 | 0 | 0/0 | 0/0 | 471 | 0/0 | 0/0 | −1 | 0 | CLAIMABLE |
| P2-B0 | dev6 | 4.64 / 6.28 | — | — | 0 | 0/0 | 0/0 | 542 | — | 0/0 | −1 | 0 | B |
| P3-B0 | dev6 | 4.69 / 6.66 | — | — | 0 | 0/0 | 0/0 | 435 | — | 0/0 | −1 | 0 | B |
| P3-A | dev6 | 4.72 / 6.16 | 20.7 | 0 | 0 | 0/0 | 0/0 | 436 | 0/0 | 0/0 | −1 | 0 | CLAIMABLE |
| P4-B0 (JFR) | dev9 | 5.85 / 8.42 | — | — | 0 | 0/0 | 0/0 | 450 | — | 0/0 | −1, −1 | 0 | B |
| P4-A (JFR) | dev10 | 6.62 / 9.61 | 15.4 | 0 | 0 | 0/0 | 0/0 | 550 | 0/0 | 0/0 | 0, 0 | 0 | CLAIMABLE, 158 nodes incl. hex (`ownedByWorker=1b` at the hex host) |
| NF-B0 / NF-B02 (no flux accessors) | dev10 | 4.29 / 6.14, 4.29 / 5.82 | — | — | 0 | 0/0 | 0/0 | 570, 450 | — | 0/0 | −1 | 0 | B |
| NF-A / NF-A2 (no flux accessors) | dev10 | 5.06 / 6.61, 5.20 / 7.73 | 2.6, 3.1 | 0 | 0 | 0/0 | 0/0 | 607, 531 | 0/0 | 0/0 | −1 | 0 | CLAIMABLE |
| NC-A (negative controls) | dev6 | 4.69 / 6.42 | 21.1 | **1** (testLost=1) | **1/1** | 0/0 (see below) | 0/0 | 429 | 0/0 | 0/0 | −2 | 1 = AbstractMethodError | CLAIMABLE |
| OLD-A (0.10.5 jar, A flags) | 0.10.5 | 4.72 / 6.61 | 0 | 0 | — | — | — | — | 0/0 | 0/0 | — | 1 = AbstractMethodError | **B: uncovered block hosts: 6** |
| LIVE-A (exact live flags, no rig) | dev6 | 4.00 / 5.28 | 10.7 | 0 (stop line) | — | — | — | — | 0/0 | 0/0 | — | 0 | CLAIMABLE |
| LIVE-A2 (exact live flags, no rig) | dev10 | 4.15 / 5.62 | 10.8 | 0 (stop line, heldNow 32 sealed) | — | — | — | — | 0/0 | 0/0 | — | 0 | CLAIMABLE |
| SOAK-A 60 min | dev10 | 4.56 / 7.53 | 12.5 | 0 | 0 | 0/0 | **−6** / 0 | 4 942 | 0/0 | 0/0 | −1, −1 | **1 tick skipped** (§5.2) | CLAIMABLE |
| RP-OFF / RP-ON (probe 20 listings + 1 calc at tick END, snapshot fix off / on) | dev11 | 5.20 / 7.61, **18.36** / 20.23 | 14.0, 18.1 | 0 | 0 | 0/0 | 0/0 | 351, 438 | 0/0 | 0/0 | −1 | 0, 0 | CLAIMABLE |
| RPL-OFF (probe at every level tick start, fix OFF) | dev12 | 6.38 / 8.02 | 13.3 | 0 | 0 | 0/0 | 0/0 | — | 0/0 | 0/0 | −1 | **5**: 4 × worker `job failed` (Ticking GridNode), 1 × `bus transit commit step failed` (IllegalStateException in `NetworkStorage.flushQueuedOperations`) | CLAIMABLE |
| RPL-ON (same, fix ON) | dev12 | **22.55** / 25.04 | 15.8 | 0 | 0 | 0/0 | 0/0 | — | 0/0 | 0/0 | −1 | 0 | CLAIMABLE |
| LIVE-A3 / LIVE-A4 (exact live flags, no rig) | dev11 / dev12 | 4.12 / 5.27, 4.27 / 5.64 | 10.9, 10.6 | 0 (stop lines) | — | — | — | — | 0/0 | 0/0 | — | 0 | CLAIMABLE |
| **SOAK2-A 60 min** (+ probe 20 at END, fix ON) | dev11 | 18.33 / 20.09 (probe cost) | 17.9 | 0 | 0 | 0/0 | **0/0** | 4 963 | 0/0 | 0/0 | −1, −1 | 0; no crash report | CLAIMABLE, hex owned |
| **PIN-LIVE** (owner's exact current flags, final jar, pinned) | dev12 | 4.09 / 5.41 | — | — | — | — | — | — | — | 0/0 | — | 0 | B (pinned; self-pin of 11 namespaces logged) |


Every run: startup `compatibility manifest ELIGIBLE`; clean stop (`pre-stop save done`, `All dimensions are saved`); crash
reports none except SOAK-A's.

### 5.1 Negative controls
- Transit and interface ledgers: NC-A (`testTransitLoseOne`, `testIfaceLoseOne`) → transit invariant 1 (`testLost=1`, "one
  unit of minecraft:iron_ingot lost at 68, 150, 65"), iface invariant 1/1 — detected.
- Write detector (`testNoIfacePartGuard`): **not reproducible on this base** — the hole needs an interface part that faces an
  UNTYPED neighbour while a MAIN writer fills it (rig: curvy_pipes); every writer this pack offers is a typed block entity,
  so the part is registered through the neighbour scan anyway (CONFLICTS 0 in NC-A). The detector's working negative
  control remains the WP3B rig's X1-NC (1 254 conflicts, plan §11b).
- Classification (0.10.6 additions): OLD-A with the 0.10.5 jar refuses the main grid; its coverage census lists exactly the
  classes added in 0.10.6 (flux accessor block ×2, AE2 inscriber ×2, ex crafting terminal, ex pattern access terminal,
  requester terminal, ME terminal `ItemTerminalPart`, aewireless transceiver, crystal fixer, ex molecular assembler, part
  flux accessor) — with 0.10.6 the same grid is CLAIMABLE.
- F3: NC-A (`upstreamFixes=false`) and OLD-A: `AbstractMethodError: Receiver class appeng.items.tools.powered.EntropyManipulatorItem
  does not define or inherit an implementation of …` in a region-thread scheduled tick, water stays water; every 0.10.6 run:
  water → ice, `bridged=1`.
- Neighbour affinity: AF2-OFF (`neighborAffinityOff=true`) vs AF2-ON (§1 F2); AF2-OFF also shows 13 region-vs-MAIN window
  conflicts on interface storage (`ConfigInventory`) fed by region hoppers — the existing interface affinity at work.

### 5.2 Finding in the soak: MAIN reads of the network while the worker rebuilds it (MAIN-READ-SNAPSHOT)
SOAK-A, 00:25:29: `Exception in server tick loop … NullPointerException: key at KeyCounter.add ← NetworkCraftingSimulationState.<init>
← CraftingCalculation.<init> ← CraftingService.beginCraftingCalculation ← CraftLoad.tick` (crash report
`tick-skipped-2026-12-09_00.25.29-server.txt`; Core skipped the tick). CONFIRMED by bytecode: the simulation state iterates
`IStorageService.getCachedInventory()` on the CALLER's thread; a player's craft request does the same on MAIN while the
worker's grid phase rebuilds that KeyCounter. Same class: every open ME terminal lists `NetworkStorage.getAvailableStacks()`
on MAIN each broadcast (`MEStorageMenu.broadcastChanges`) — iterating mounted cells the worker changes. **Effect: wrong
display and possibly an exception (a skipped tick or a failed menu update), not a wrong transfer**: every terminal / craft
transfer goes through `NetworkStorage.extract / insert` (`StorageHelper.poweredExtraction / poweredInsert`), which already
take P(G) for non-owner callers and return the amount really moved. Pinned mode: not affected (one thread).
The SOAK-A CPU ledger −6 is CORRELATED with that skipped tick (the only run with a skipped tick and the only one ≠ 0).
**Fix (0.10.6, model A only):** `CraftCalcSnapshotIngressMixin` and a `getAvailableStacks` wrap in `NetworkStorageGridMixin`
take P(G) for non-owner callers (MAIN services parked worker calls while it waits, as for insert/extract). Cost: MAIN may wait
for the worker's current phase of that grid — once per craft request and once per listing of an open terminal (≤ one
worker phase, here ≤ ~15 ms; typically 0 when the worker is between phases). Kill switch / negative control
`-Dnestworld.compatAe2.mainReadSnapshot=false`. Proof: RPL-OFF (MAIN probe listing the network and starting a crafting calculation at every level-tick start, 3.3 M
listings / 663 k starts in 300 s, fix OFF) → 4 worker `job failed` ("Ticking GridNode") and 1 `bus transit commit step failed`
(`IllegalStateException` in AE2's `NetworkStorage.flushQueuedOperations`: the unguarded MAIN listing broke the reentrancy
counter the worker's own operation relies on — so without the fix the race also disturbs the worker's device ticks, not only
the display; the transit kept the record pending and its ledger stayed 0). RPL-ON (fix ON, same probe) → 0. The probe at
server-tick END (RP-OFF/RP-ON) hits no failure either way (the worker is between phases there). SOAK2-A (final code, probe
on, 60 min): 0 failures, no crash report, CPU ledger 0. **Cost, measured:** with the fix a MAIN listing waits for the
worker's running phase — 20 listings per tick add ~13 ms/tick MAIN on this base (RP-ON 18.4 vs RP-OFF 5.2 ms); AE2 terminals
list the whole network on every broadcast, so ONE open terminal on a worker-owned grid may cost MAIN up to one worker phase
per tick. A cheaper equivalent (a snapshot of the listing published at the end of each grid phase) is the next step, not done.

### 5.3 Tracer −1
TR-B0 froze the loops at startup (pinned) and counted −1 twice: the −1 is already in the snapshot (the exact build-session
count was taken before the last thaw / save). Runs show −1 (same as the snapshot) or 0 (P4-A: one more than the snapshot).
STRONGLY INDICATED: one ingot inside the Mekanism logistical transporter (not counted by the tracer; delivered in P4-A).
No run lost a tracer relative to the snapshot except NC-A (−2: the deliberate transit lose-one).

### 5.4 Crafting throughput A vs B0
Jobs finished per 420 s run: A 432, 471, 436, 550, 607, 531 (median 501); B0 543, 542, 435, 450, 570, 450 (median 496.5).
The difference changes sign between pairs (also on the WP3B rig) — no systematic loss (CORRELATED with world state at the
snapshot / CPU placement). Without the flux accessors (NF pairs) the worker load falls from 15–21 to 2.6–3.1 ms/tick
(the F1 round trips are 85 %+ of the worker's time), and throughput is A 607 / 531 vs B0 570 / 450.

### 5.5 MAIN cost: model A does not pay off on this base
MAIN mspt A vs B0 (same pair): 4.90/5.15, 4.81/4.64, 4.72/4.69, 6.62/5.85, NF 5.06–5.20 / 4.29. On a ~150-node base model A
does not reduce MAIN time; with ~90 levels it adds the per-level phase submission and (with flux accessors) ~90–180
synchronous MAIN calls per tick (P1-A: 1 783 889 calls / 9 976 ticks = 179 per tick, 19.1 ms/tick worker wait; P4-A merged
grid: 92 per tick, 12.3 ms/tick). The WP3B rig result (MAIN −25 % on a 4 000-node grid) is NOT transferable to this pack
without a measurement on a copy of the owner's real world.


## 6. Pack-specific interplay

### 6.1 Many dimensions (F1 and the model A fixed cost)
This pack loads ~90 levels (`forge tps` lists 90). AE2 calls `Grid.onLevelStartTick / onLevelEndTick` once per level per grid
per server tick. AE2's own services filter by level; AppliedFlux's `EnergyDistributeService.onLevelEndTick(level)` does not
(decompiled: the loop over `activeNodes` never reads `level`), so each active distributor runs `distribute()` + `charge()`
~90× per tick — on stock Forge exactly as on Core, so this is the pack's gameplay (FE throughput per accessor), not
something to "fix" (lead decision 12-08). Costs measured on the test base (3 distributors on one grid):

| measure | value | evidence |
|---|---|---|
| distribute calls per tick, one grid with 3 distributors | 90.0 (= number of loaded levels) | S1-A 111 959 / 1 244 ticks |
| pinned MAIN share of `EnergyDistributeService` | 1.65 % of MAIN samples (13 / 786) ≈ 0.1 ms/tick at 5.85 ms MAIN | P4-B0 JFR (120 s) |
| model A worker wait for these MAIN calls | 12.3 ms/tick (merged grid) – 19.1 ms/tick (two grids) | P4-A, P1-A |
| model A worker without flux accessors | 2.6–3.1 ms/tick | NF-A, NF-A2 |

Model A adds a fixed per-level cost too: with `overlapStart` the worker gets a START and an END job per level per grid
(S1-A: 2 426 420 owned jobs / 13 332 ticks = 182 per tick for one claimed grid).
**Behaviour-preserving cheaper path (not implemented):** the N per-level `onLevelEndTick` calls of one tick are interleaved
with AE2's per-level device ticks of the same grid (TickManagerService ticks the nodes of level L in L's end phase), which
can change the network's FE between two distributions; serving all N in one MAIN round trip would reorder FE
distribution against those device ticks — the same calls, not provably the same sequence of capability calls and amounts
when the FE stock is finite. Therefore left as a documented cost. A provably equivalent variant would need a per-tick
check that no other device of the grid touches FE keys between the calls (not attempted).

### 6.2 Immersive Portals
Grids may span dimensions (aewireless, quantum bridge, ExtendedAE wireless connector). Model A participants are kept per
level (`GridOwnership` positions map per `ResourceKey<Level>`); Core claims and diverts BE tickers in `Level.tickBlockEntities`
of every level (Level.java patch lines 525/553/568), which runs for region-managed and non-managed levels alike. CONFIRMED on
the base: the main grid spans the overworld (region-managed) and `hexahedron:the_void` (MAIN) and is claimed (§5). IP's
remote-view chunk loading loads / unloads chunks of other dimensions near portals: a grid part in such a chunk changes the
grid's node count → ownership recompute; a touching part facing a not-loaded chunk refuses the grid until it loads
(late-storage-bus rule for storage buses). Effect: promotions / demotions (cost), not correctness — HYPOTHESIS (no client,
no portal in the test). Entity sync of IP does not reach AE2 code.

### 6.3 Forced chunks in `hexahedron:*` after a restart (F4)
Same on Core and stock Forge: forced, loaded and ticking after a restart (FL-CORE/FL-STOCK, FL2-CORE/FL2-STOCK; throwaway
stock copy `/root/cube-warper/forceload-check`, hardlinked mods without the nestworld addons, ports 25571/25579). No Core
issue found. The rig still re-forces its own boxes at start.

### 6.4 Create 6 logistics
Create's frequency-linked logistics (stock links, packagers, the bridge's network summary) crosses regions by design and is
not an AE2 question; recorded only. The stock bridge itself is refused for model A (§2) and its six neighbours are pinned
to MAIN (0.10.5) — the grid containing it stays exactly as today.

### 6.5 Sinytra Connector / KubeJS
No Fabric mod touches AE2 (§2). KubeJS scripts: recipes / loot only.


## 7. What the synthetic base proves — and what it does not

Proves (on this pack's mod set, this Core, these flags): the 0.10.6 classification of every AE2-ecosystem class present (a
grid built from all of them is CLAIMABLE; the deliberate refusals stay B; 0.10.5 refuses it); conservation in every
ledgered path (bus transit, ~49 interface inventories, crafting CPUs) and of the iron tracer across all loops; no MAIN⇄worker
write conflict on instrumented inventories; leaf locks with Mekanism `fine` (0 nested blocking); model A works across a
region-managed and a non-region-managed level in one grid (hex host owned by the worker); no deadlock or hang in ~3 h of
model A runs incl. 60 min soaks; clean stop with `CONSERVATION at stop … invariant 0`.
Does NOT prove: performance on a real base (this base is ~150 nodes; §5.5); block combinations not in the base (storage
buses on guarded targets, P2P, spatial, planes on claimed grids, players' terminals and GUIs, ae2wtlib, Immersive Portals
portals); behaviour with players online; the write-detector negative control on this pack (§5.1); read races other than the
two closed in §5.2 (e.g. GUI writes of bus / interface configs while the worker reads them).

## 8. Flags, kill switch, first hour (for the lead; owner's "так" required)

**Pinned mode (what the owner runs today), 0.10.6:** no flag change. Gains: F2 neighbour affinity (flux accessor, ME chest),
F3 dispenser fix, explicit stock-bridge refusal (no effect without model A). The model-A-only changes are inert without
`gridWorker`.

**Model A on this pack — NOT recommended yet (§9).** If the owner still wants it, the exact lines (args/modelA.txt):
```
-Dnestworld.compatAe2.busTransit=true
-Dnestworld.compatAe2.busImportCursor=true
-Dnestworld.compatAe2.gridWorker=true
-Dnestworld.compatAe2.gridOwnership=true
-Dnestworld.compatAe2.overlapStart=true
-Dnestworld.compatAe2.asyncMainService=true
-Dnestworld.compatAe2.craftCalcOffMain=true
-Dnestworld.compatAe2.pYieldUs=200
-Dnestworld.domains.exclusiveFirst=true
-Dnestworld.compatAe2.guardLocalLocks=true
-Dnestworld.compatAe2.interfaceLocalLocks=true
-Dnestworld.compatAe2.inlineUnownedGrids=true
-Dnestworld.compatAe2.transitCrafting=true
-Dnestworld.compatAe2.soulAdapter=true
-Dnestworld.compatAe2.lateStorageBus=true
-Dnestworld.compatAe2.ifaceBatchLock=true
-Dnestworld.compatAe2.guardLockField=true
-Dnestworld.compatAe2.blockCallbackQueue=true
```
(`busTransit` + `busImportCursor` are new for this server: without them every import / export bus facing a block entity
refuses its grid.) Never: `rigTools`, `test*`, `writeDetector`, `ifaceLedger`, `mainReadSnapshot=false`, `upstreamFixes=false`.
**Kill switch:** stop, remove all of the lines above (or at least `gridWorker` + `gridOwnership`), start — today's pinned
behaviour, same jar.
**First hour:** as plan §16 (`gridcensus worker`: failures 0, kernelRefused 0, refusedOps 0, `leafLocks inlineUnderLock 0`,
`mainCalls` — expect large `appflux distribute` counts on grids with flux accessors; `gridcensus coverage`; `nwcompatmek
foreign`: upgradeAttempts 0, l1NestedBlocking 0); additionally `nwcompatae2 upstreamfixes` (`applied=true`) and no
`tick-skipped-*` crash report; at stop `CONSERVATION at stop … invariant(in-out-held)=0`, `LEAF-LOCKS at stop … inlineUnderLock 0`.

## 10. 0.10.9 — AppliedFlux round trips, crafting-ingress guard, open terminals (AE2-CUBEWARPER-PERF-001, 2026-12-19/20)

Everything here acts only with `-Dnestworld.compatAe2.gridWorker=true` (gridworker mixin config). Pinned mode / model A off:
no code path changes (PIN-B0, PIN-B0b). Evidence: `/root/cube-warper/ae2-rig/runs/<run>/`, Core 47.4.619, CPUs 0-7
(`run-af.sh` / `gate-af.sh`; the §5 runs used 16-23 — compare within this section), args base + modelA + instr + craft,
world restored from the snapshot per run. Host load differed between days: compare runs of the same block.

| flag | default | what |
|---|---|---|
| `appFluxCoalesce` | ON with gridWorker + gridOwnership (`=false` kills it) | §10.1 |
| `craftIngressGuard` | ON with gridWorker (`=false` kills it) — correctness fix, also for 0.10.8 model A | §10.2 |
| `terminalSnapshot` | **OFF** (opt-in `=true`, needs gridWorker + gridOwnership) — no measurable gain here | §10.3 |

### 10.1 APPFLUX-COALESCE — same AppliedFlux calls, same order, fewer MAIN hand-offs (§6.1, §9 item 2)
* MAIN (`GridWorker.submitLevelEnd / submitLevelStart / flushHeld`): owned level START/END phases are held and handed to the
  domain as ONE job running them in the original FIFO order. Handed over before any real domain submission, in `awaitAll`,
  before a level with claimed positions ticks (`ServerLevel.tick` / `Level.tickBlockEntities` HEAD — Core submits diverted
  owned BE ticks and awaits the domain for chunk unloads there), at server tick start/end, before `saveAllChunks` /
  `stopServer` (before Core's `awaitAllDomains`), and right after an END phase of a level the grid has nodes in.
* Worker (`glue/DistBatch`): inside such a job the AppliedFlux `onLevelEndTick` at the tail of an END phase is recorded
  instead of hopping; the worker keeps that grid's P(G). A later sub-phase is checked at its outer start (P(G) held): with
  nothing queued for the grid (block callbacks, DeferredTickOps, tunnel tax, bus-transit records), no TickManager queue for
  the level and no other level service, it skips its (empty) drains; otherwise the recorded calls are flushed first. A
  flush = one MAIN call (`MainService.callBatch`) running them in order, MAIN acting for every grid whose P the parked
  worker holds (`HeldSet` delegation).
* Equivalence (STRONGLY INDICATED, by construction): from a recorded call to its flush the worker does nothing else on any
  grid and holds P of the grids concerned — each grid's operation sequence is unchanged; only the hand-over time moves
  (a slightly later worker, T1). Deliberately NOT done: batching across queued bus-transit records (would reorder transit
  commits against FE moves; cell bytes / AE power interact). On this base (busy bus loops) that caps the gain: 38–51
  hand-offs per tick instead of ~100.
* Residual risk (not observed): an AE2 topology change triggered from inside a distribution on a grid retained in the same
  batch hits the existing nested-barrier refusal (fail-closed) for more grids than before.

### 10.2 CRAFT-INGRESS-GUARD — finding and fix (correctness)
**Finding (CONFIRMED by stack + bytecode).** With batching on, 120 s runs with the craft load showed
`ExecutionDomain 'ae2': job failed — ConcurrentModificationException at HashMap$ValueIterator ← Collection.removeIf ←
CraftingService.onServerEndTick(:148)` (= `craftingLinks.values().removeIf`) on NestWorld-Domain-ae2 (FX-TERM3, FX-TSOFF1),
and the crafting-CPU ledger ≠ 0 at stop: FX-TERM −290, FX-TERM3 −195, FX-TSOFF1 −68 (FX-TERM2, FX-TSOFF2, FX-BOTHOFF,
FX-NOTERM: 0). Not caused by the terminal snapshot (FX-TSOFF1 had it off). Cause: `CraftingService.submitJob` and the other
crafting writes had NO P(G) guard in model A (only `beginCraftingCalculation` had one, §5.2); the rig CraftLoad submits on
MAIN at `ServerTickEvent END` — the event in which AE2 hands the grid's server END phase to the worker — and a player's craft
confirm takes the same path. Before 0.10.9 the worker was usually still parked in MAIN round trips at that moment, so the
race rarely opened (never seen in §5); with batching it does. Every non-zero stop value came with a high `storedBack`
(119–406 vs 16–24 in clean runs).

**Audit — MAIN-side entries that write CraftingService / crafting-CPU state outside the grid's phase (AE2 15.4.12):**

| entry | reached from (outside the phase) | writes | 0.10.9 |
|---|---|---|---|
| `CraftingService.submitJob` | craft confirm (terminal menus, MAIN), requesters serviced on MAIN, rig CraftLoad | `craftingLinks`, CPU job / inventory | guarded |
| `CraftingService.addLink` | `ExecutingCraftingJob` (inside submitJob / CPU NBT load) | `craftingLinks` | guarded |
| `CraftingService.insertIntoCpus` | `CraftingServiceStorage` (a network-storage mount: already inside guarded NetworkStorage insert) | CPU inventories | guarded (owner pass-through) |
| `CraftingCPUCluster.cancelJob` | `CraftingCPUMenu` cancel (player), `CraftingBlockEntity` removal | CPU logic, links, stores items back | guarded |
| `CraftingCPUCluster.submitJob` | `CraftingService.submitJob` | CPU job | guarded |
| `CraftingCPUCluster.insert` | direct inserts into a CPU | CPU inventory | guarded |
| `CraftingLink.cancel` | requesters (interfaces, export buses, merequester, …) cancelling their job | link nexus flags read by the phase | guarded (grid of the CPU / requester node; unresolvable ⇒ as before) |
| `CraftingService.addNode / removeNode`, `CraftingCPUCluster.destroy / breakCluster / updateStatus` | topology / cluster formation | CPU set | already serialised by `GridPhaseGate.topology` (P(G)) and the teardown coordinator |
| `CraftingService.refreshNodeCraftingProvider` | pattern changes | providers | already wrapped (`CraftingServiceMixin`) |
| `CraftingService.beginCraftingCalculation` | craft request | (reads cached inventory) | already guarded (MAIN-READ-SNAPSHOT, §5.2) |
| `CraftingCPUCluster` config (selection mode, name) | CPU menu | single field writes | not guarded (no structure; read once per CPU choice) |

**Fix:** `gridworker/mixin/CraftIngressGuardMixin`, `CraftCpuIngressGuardMixin`, `CraftLinkIngressGuardMixin` →
`GridWorker.craftGuard`: the owner (P(G) held, or MAIN acting for the parked worker) passes straight through; any other
thread takes P(G) (MAIN services parked-worker calls while it waits). It never skips: a caller already holding another
grid's P (cross-grid rule) or inside a kernel section runs the call as before, unguarded, counted
(`unguarded(cross-grid/kernel)`, 0 in every run). Result and exceptions are the original call's.

**Proof (120 s, batching on, terminal snapshot off, probe 3 menus):**

| run | guard | craft ledger at stop | storedBack | job failed | crafting writes guarded / owner pass-through |
|---|---|---|---|---|---|
| CG-ON1..4 | on | 0, 0, 0, 0 | 16–22 | 0 | ~245 / ~11 600 per run |
| CG-OFF1..4 (negative control) | off | 0, 0, 0, **−257** | 18–22, **339** | 0 | — |
| before the fix (FX-TERM/TERM2/TERM3/TSOFF1/TSOFF2, dev5) | absent | −290, 0, −195, −68, 0 | 406, 18, 217, 119, 20 | 0,0,1,1,0 | — |

Guard on: 6/6 runs clean (CG-ON1..4 + GA-1/2 below); without it: 4 of 9 runs ≠ 0 (2 with the CME). The CME itself did not
recur in the 4 guard-off runs (rare race); the ledger defect did (CG-OFF4). Label: STRONGLY INDICATED (small run counts;
consistent with the code).

### 10.3 TERMINAL-SNAPSHOT — opt-in, OFF by default (`-Dnestworld.compatAe2.terminalSnapshot=true`)
While a terminal of the grid was listed within 3 ticks, the worker publishes `NetworkStorage.getAvailableStacks` at the end of
the grid's server END phase; an `MEStorageMenu.broadcastChanges` listing copies it instead of taking P(G), only if it was
computed after the SAME menu's previous broadcast started (first broadcast / stale: live as before). Bound: what stock shows
at broadcast i is shown by broadcast i+1 (≤ 1 tick); display only. **No measurable gain on this base:** 3 open terminals,
99.9 % of broadcasts served from the snapshot, 28 µs per broadcast vs 30–32 µs without (~10 µs/tick for 3 terminals), MAIN
mspt TM-ON 5.18 / 5.07 vs TM-NC 5.00 / 4.97 — within noise. Why: with batching the worker's phases are short and the network
listing here is tiny. Value on a large real base: HYPOTHESIS, unmeasured. Therefore off by default; the code stays. dev4 bug
(fixed): the "never listed" demand value overflowed, so every worker-run grid published each tick (~6 µs/tick worker;
FX-NOTERM after the fix: `published=0`). Rig probe: `testTerminalProbe=N` (fake-player `MEStorageMenu`s, broadcast each tick
at overworld START).

### 10.4 Performance results (300 s)

| run | jar / flags | MAIN mspt mean / p95 | worker ms/tick | hand-offs / tick | ledgers (transit / iface / craft), detector, leaf, Mek | tracer | bad |
|---|---|---|---|---|---|---|---|
| AF-BEFORE | 0.10.8 | 5.26 / 9.07 | 13.09 | ~100 | 0/0/0, 0/0, 0/0, 0/0 | −1,−1 | 0 |
| AF-BEFORE2 | 0.10.8 | 5.40 / 9.60 | 13.05 | ~100 | 0/0/0, 0/0, 0/0, 0/0 | −1,−1 | 0 |
| AF-AFTER | dev4 | 5.05 / 7.09 | 9.56 | 47.6 | 0/0/0, 0/0, 0/0, 0/0 | −1,−1 | 0 |
| AF-AFTER2 | dev4 | 4.90 / 6.54 | 8.48 | 37.8 | 0/0/0, 0/0, 0/0, 0/0 | −1,−1 | 0 |
| AF-NC | dev4, appFluxCoalesce=false | 5.15 / 9.25 | 13.64 | off | 0/0/0, 0/0, 0/0, 0/0 | −1,−1 | 0 |
| TM-ON / TM-ON2 | dev4 + term, snapshot on | 5.18 / 6.92, 5.07 / 6.81 | 9.85, 9.74 | 49.9, 49.5 | all 0 | −1,−1 | 0 |
| TM-NC / TM-NC2 | dev4 + term, snapshot off | 5.00 / 6.77, 4.97 / 7.16 | 8.55, 9.66 | 38.2, 51.4 | all 0 | −1,−1 | 0 |
| PIN-B0 | dev4, model A off | 4.90 / 6.70 | — | inert | all 0 | −1,−1 | 0 |
| GA-1 / GA-2 (day 2) | 0.10.9 final code (batching + guard, snapshot off) | 6.13 / 8.43, 6.00 / 8.29 | 9.69, 10.26 | ~48 | all 0 | −1,−1 | 0 |
| PIN-B0b (day 2) | same code, model A off | 5.63 / 7.89 | — | inert | all 0 | −1,−1 | 0 |

Every run: startup ELIGIBLE, clean stop, no new crash report (newest still 12-09), `callFailures` / `refused` /
`kernelRefused` / `nestedLockRefused` / `refusedOps` 0.
* **AppliedFlux batching: worker time −27..−35 % (13.1 → 8.5–9.7 ms/tick), old cost returns with the kill switch (AF-NC
  13.64)** — CONFIRMED. MAIN mean −0.2..−0.5 ms, p95 −2..−3 ms — CORRELATED. With the guard (GA-1/2) the worker stays at
  9.7–10.3 ms/tick; MAIN 6.0–6.1 vs PIN-B0b 5.63 on the same (busier) day.
* PIN-B0 / PIN-B0b (model A off): all ledgers 0, both features report `on=false`; code paths with the flags off are unchanged
  by construction (gridworker mixin config not loaded; `flushHeld` returns on an empty list).
* Crafting jobs finished per run vary between runs as in §5.4 (AF 402–435, TM 346–404); not attributed.

Jar: `/root/perf1b-rig/gate/nestworld-compat-ae2-0.10.9-all.jar` (sha256 next to it), clean build from the commit adding this
section.

## 9. Open items
1. Model A value on this pack is unmeasured on a real base; on the synthetic base it costs MAIN time (§5.5). Next step if
   wanted: a coverage census + pair series on a COPY of the owner's world (read-only copy, tmpfs).
2. F1 round-trip cost in model A (AppliedFlux per-level distribution): 0.10.9 APPFLUX-COALESCE batches the calls (§10);
   batching across queued bus-transit records is not done (not provably equivalent).
3. Model A per-level overhead with ~90 levels (182 owned jobs per tick per grid): candidate optimisation = skip per-level
   phases for levels where the grid has no node and no service uses the level (needs an AE2 service audit).
4. Write-detector negative control not reproducible with this pack's blocks (§5.1).
5. Sophisticated ledger still without a working negative control (plan §18, unchanged; this pack has no Sophisticated
   Storage, only backpacks).
6. MAIN-READ-SNAPSHOT cost for open terminals (§5.2): 0.10.9 TERMINAL-SNAPSHOT (§10.3), opt-in; no measurable gain on this
   base, value on a large real base unmeasured.
8. CRAFT-INGRESS-GUARD (§10.2): the guard-off CME recurred 0 times in 4 runs (ledger defect 1/4) — a longer guard-off/on soak
   would strengthen the proof. Wireless / ae2wtlib craft paths call the same `CraftingService.submitJob` (covered).
7. extendedae_plus is NOT in the owner's pack (`_src/Cube Warper-version 1.15/mods`): not needed.
