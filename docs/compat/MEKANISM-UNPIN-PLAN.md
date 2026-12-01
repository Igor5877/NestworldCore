# MEKANISM-UNPIN-PLAN-001 — staged plan for taking Mekanism off the main thread (2026-12-01)

Analysis and design only. Nothing was built, deployed or run on a test server for this document; the only inputs are
existing JFR recordings, the decompiled Mekanism 10.4.16.80 classes, the world census of 2026-11-30 and one read-only
read of the owner's pin list. Yardstick: `docs/NESTWORLD-VISION.md` — small, separately shippable milestones, chosen by
the measured main-thread (MAIN) share; no big-bang rewrite.

Predecessors: `MEKANISM-UNPIN-AUDIT-2026-11-30.md` (why `mekanism` is pinned, census, first-step evaluation),
`MEK-COST-001.md` (exact fast path for `TileComponentFrequency.tickServer`, addon 0.2.0, flag default off),
`AE2-UNPIN-PLAN.md` (branch ae2-next; model A and its lessons).

Evidence dir for every number below: `/root/perf1b-rig/mek-unpin/plan-001/`
(`live.txt`, `pJ1-B.txt`, `pJ5-B.txt`, `pJ1-A.txt` = classifier output; `tools/` = classifier and helpers;
`decomp/src` = ForgeFlower 2.0.629 output of the Mekanism/MekanismGenerators 10.4.16.80 jars, sha256 `3b0d191f…`).
File:line references `X.java:N` are lines of that decompiled output (classes not in `plan-001/decomp/src` —
`TileEntityMekanism`, `TileComponentFrequency`, `FrequencyManager` — are in `cost-001/decomp/src`).
Labels: CONFIRMED / STRONGLY INDICATED / CORRELATED / HYPOTHESIS / UNKNOWN.

---------------------------------------------------------------------------------------------------------------------

## 0. Short answer

- On the owner's server Mekanism is **9.1 % of MAIN ≈ 3.7 ms/tick** of MAIN CPU (live JFR 2026-11-30, one player at
  the base). On the rig (copy of the live world) it is 10.0–10.8 % ≈ 4.8–4.9 ms/tick. It is the largest non-AE2 item,
  but it is a third of what AE2 was. The biggest single pieces: network tick 2.06 % (0.85 ms), ejectors 1.43 %
  (0.59 ms), machine work 1.42 % (0.58 ms), frequency component 0.96 % (0.39 ms), transmitter BE ticks 0.82 % (0.34 ms).
- **Mekanism cannot leave MAIN piecemeal.** The transmitter-network tick is one Forge `ServerTickEvent` handler that
  ticks every network of every dimension on MAIN (`TransmitterNetworkRegistry.java:134-145`) and writes into every
  acceptor's tanks / energy containers. Whatever touches a network must be on the network's thread. The useful unit is
  therefore a **dependency island**: a set of networks + their transmitters + their acceptor machines + the multiblocks
  they feed, executed by ONE owner. That is principle 2 of the vision, applied to Mekanism.
- **There is no safe "first unpin" milestone without a new mechanism.** Uncoupled single-block machines are worth
  ≈ 0.1 ms/tick (§3, M-X). The first milestones are therefore (M0) close the correctness hole that exists TODAY and
  (M1) make the same work cheaper, then (M2) measure how many islands qualify, then (M3) run qualifying islands as
  actors on an execution domain — which the existing internal `ExecutionDomains` backend can already host on one
  thread (no new Core primitive for the first version), and (M4) the keyed pool that both the AE2 line and this line
  need so that no single funnel thread remains.
- **Live risk (§5): yes, there is a real cross-thread write path today, CONFIRMED by samples.** Not only the add-ons
  named in the audit: (1) every `mekanism_extras` transmitter ticks on a region thread while its network is ticked on
  MAIN (380 region samples inside `pullFromAcceptors`/buffer code, live); (2) add-on machines/tanks on region threads
  push into MAIN-ticked network buffers; (3) **SolarFlux panels on region threads insert energy into Mekanism energy
  containers and network buffers** (`BasicEnergyContainer.insert` reached from `SolarPanelTile.normTick`, live) and
  (4) SolarFlux / Titanium (Industrial Foregoing) tiles trigger `Transmitter.refreshConnections` on pinned `mekanism:`
  transmitters from region threads (1 627 region samples, 75 of them in the writing branch). No Mekanism stack trace
  in any live log since the pin (2026-11-24 … 2026-12-01). Expected outcome: rare crashes (CME / ISE), silent small
  energy/chemical drift, and — through logistical transporters (`mekanism_extras` on regions handing stacks to
  `mekanism:` transporters on MAIN) — possible item loss/dupe. Configuration-only mitigation and its cost: §5.3.

---------------------------------------------------------------------------------------------------------------------

## 1. Measured breakdown of Mekanism's MAIN cost

### 1.1 Method (reproducible)

`jfr print --events jdk.ExecutionSample --stack-depth 160 <recording> | python3 -I tools/mekplan.py 'Server thread' 'NestWorld-Region'`.
Every sample of the selected thread group with at least one Mekanism-family frame (class starts with `mekanism.` or
the class name contains `mekanism`/`mekmm`, case-insensitive — this includes `com.jerry.mekanism_extras`,
`fr.iglee42.evolvedmekanism`, the appmek bridge `me.ramidzkh.mekae2`) goes into exactly ONE bucket, first matching rule:

1. stack contains `TransmitterNetworkRegistry.onTick` → (b1) network tick, kind by the first
   `content.network.{BoxedChemical,Energy,Fluid,Heat,Inventory}Network.` frame, else registry housekeeping;
2. `TileEntityTransmitter.tickServer` → (b2) transmitter BE tick (namespace by frames);
3. `TileEntityMekanism.tickServer` → by its direct callee: `TileComponentFrequency` → (e1); comparator → (f1);
   `sendUpdatePacket` → (f2); other non-`onUpdateServer` callee → (h) bookkeeping; `onUpdateServer` → (d) when the
   class or inner frames are multiblock code, (c1) when `TileComponentEjector` is on the stack, else (a) machine work by
   family/namespace of the `onUpdateServer` class;
4. multiblock manager code elsewhere → (d); 5. `CommonWorldTickHandler`/`FrequencyManager`/`QIOFrequency` → (e2);
   `RadiationManager` → (e3); 6. `BlockTransmitter.onNeighborChange`/`refreshConnections` → (b3);
7. chunk save → (f3), packet/container sync → (f2); 8. outermost Mekanism frame called by another mod → (i) by
   caller namespace; 9. rest → (z).

Recordings: LIVE `/root/perf1-evidence/live-20261130-player/player-long.jfr` (1 200 s, 19:30–19:50, 1 player);
rig pinned `pJ1-B` = `WP3B-MINING-20261111/comparison-20261201-111340/1-on/profile.jfr`, `pJ5-B` = `…-122621`, model A
`pJ1-A` = `…-112145` (all 180 s).

ms/tick basis (MAIN CPU, not wall): LIVE 41.0 ms/tick = `jdk.ThreadCPULoad` of "Server thread" mean 2.00 % of
36 CPUs (115 events) = 0.72 core ÷ mean TPS 17.54 (`tps-timeline.txt`, 40 points; MSPT mean 57 ms) → **1 % of MAIN ≈
0.41 ms/tick**. Rig: `collector.txt` MAINcpuMsPerObservedTick = 44.4 (pJ1-B), 49.0 (pJ5-B), 32.7 (pJ1-A).
Converting a share to ms assumes samples are proportional to CPU time (STRONGLY INDICATED for a busy thread).

### 1.2 Table — MAIN ("Server thread")

| subsystem | LIVE % (samples) | LIVE ms/tick | rig pJ1-B % (ms) | rig pJ5-B % (ms) |
|---|---|---|---|---|
| **total Mekanism-family** | **9.08 (12 417 / 136 824)** | **3.73** | 10.81 (4.80) | 10.00 (4.90) |
| (a) machine `onUpdateServer` work, single-block `mekanism:` (infuser, SNA, centrifuge, oxidizer, dissolution, separator, rotary, PRC…) | 1.03 (1 412) | 0.42 | 0.96 (0.43) | 1.06 (0.52) |
| (a) factories `mekanism:` | 0.15 (207) | 0.06 | 0.19 (0.09) | 0.26 (0.13) |
| (a) factories/machines of add-ons that tick on MAIN (extras factories, evolved) | 0.23 (309) | 0.09 | 0.18 (0.08) | 0.16 (0.08) |
| (a) storage blocks (energy cube, chemical/fluid tank, waste barrel) / bins | 0.01 (14) | 0.004 | 0.03 | 0.01 |
| (a) generators (single-block), QIO, teleporter / QE | 0 | 0 | 0 | 0 |
| (b1) network tick — chemical (`BoxedChemicalNetwork`) | 1.19 (1 634) | 0.49 | 1.40 (0.62) | 1.29 (0.63) |
| (b1) network tick — energy (`EnergyNetwork`) | 0.64 (878) | 0.26 | 0.56 (0.25) | 0.69 (0.34) |
| (b1) network tick — fluid | 0.08 (116) | 0.03 | 0.19 (0.08) | 0.11 (0.05) |
| (b1) network tick — heat | 0.04 (50) | 0.02 | 0.05 | 0.06 |
| (b1) network tick — logistical (`InventoryNetwork`; transporters do their work in BE ticks) | 0.00 (1) | 0 | 0 | 0 |
| (b1) registry housekeeping (commitChanges, orphans, invalid) | 0.10 (140) | 0.04 | 0.04 | 0.02 |
| (b2) transmitter BE ticks (`pullFromAcceptors`, transporter movement), `mekanism:` / extras | 0.79 / 0.03 (1 075 / 45) | 0.34 | 1.16 (0.51) | 1.10 (0.54) |
| (b3) transmitter neighbour callbacks (`onNeighborChange` → `refreshConnections`) | 0.25 (347) | 0.10 | 0.04 | 0.06 |
| (c) ejector component (`TileComponentEjector` → `ChemicalUtil/FluidUtils/CableUtils.emit` into neighbours) | 1.43 (1 953) | 0.59 | 1.73 (0.77) | 1.48 (0.73) |
| (d) multiblocks: master `MultiblockData.tick` / part tick / structure+formation | 0.06 / 0.07 / 0.05 (77/91/62) | 0.07 | 0.25 (0.11) | 0.28 (0.14) |
| (e1) per-BE frequency component (`TileComponentFrequency.tickServer`; MEK-COST-001 target) | 0.96 (1 314) | 0.39 | 1.66 (0.74) | 0.85 (0.42) |
| (e2) `FrequencyManager` / QIO / world tick handler | 0.01 (20) | 0.01 | 0.03 | 0.02 |
| (e3) radiation | 0.04 (49) | 0.02 | 0 | 0 |
| (e4) security / transporter manager (outside BE ticks) | 0 | 0 | 0 | 0 |
| (f1) comparator / redstone level (`notifyComparatorChange`) | 0.32 (441) | 0.13 | 0.07 | 0.08 |
| (f2) packets / sync (`sendUpdatePacket`, container sync) | 0.13 (184) | 0.05 | 0.17 (0.08) | 0.19 (0.09) |
| (f3) chunk save (BE `saveAdditional`) | 0.01 (7) | 0.004 | 0.12 | 0 |
| (h) per-BE bookkeeping in `tickServer` (`updateRadiationScale`, `persists(HEAT)`, `LastEnergyTracker.received`, upgrades) | 0.49 (670) | 0.20 | 0.68 (0.30) | 1.07 (0.52) |
| (i) Mekanism code called by other mods: AE2 + appmek | 0.33 (456) | 0.14 | 0.37 | 0.38 |
| (i) … fluxnetworks (its MAIN `ServerTickEvent`) | 0.33 (448) | 0.13 | 0.43 | 0.39 |
| (i) … powah cables | 0.23 (321) | 0.10 | 0.42 | 0.37 |
| (i) … other | 0.03 (40) | 0.01 | 0.03 | 0.03 |
| (z) other | 0.04 (56) | 0.02 | 0.04 | 0.05 |

Model A (pJ1-A, AE2 on its worker): Mekanism 14.4 % of 32.7 ms = 4.7 ms — **the same absolute cost**; model A does not
touch Mekanism (its share grows because MAIN shrinks). Neighbour/capability lookups (`WorldUtils.getTileEntity`,
`CapabilityCache`, `getCapability`) appear in 0.98 % of rig MAIN samples across buckets (overlapping).

Acceptors reached by the MAIN network emit (live, `tools/acceptors.py`): Mekanism tile proxies
(`ProxyChemicalHandler` 240, `ProxyStrictEnergyHandler` 87, `ForgeStrictEnergyHandler` 72, `ProxyFluidHandler` 4) and
foreign acceptors (MM ports `io.ticticboom` 85, NuclearCraft 8, Titanium/IF 8, appmek 7, AE2 2) — so networks write both
into Mekanism machines and into other mods' BEs.

### 1.3 What already runs on region threads on the owner's server (live JFR, "NestWorld-Region*", 51 992 samples)

Only the `mekanism` namespace is pinned (pin list §5.1). Mekanism-family frames: **24.6 % of region-thread samples
(12 790)**, 6 965 of the multiblock/frequency ones on `NestWorld-Region-0-mining`, 252 on `NestWorld-Region-0`.

| bucket (region threads, LIVE) | samples | % of region | MAIN-equivalent if moved to MAIN (= samples / 136 824 × 41 ms) |
|---|---|---|---|
| (e1) frequency component (generators fission/turbine parts, extras/evolved casings) | 6 718 | 12.92 | 2.01 ms |
| (h) bookkeeping (`persists` 1 112+53, `LastEnergyTracker` 1 023, radiation scale 352, …) | 2 769 | 5.33 | 0.83 ms |
| (d) multiblock part / master / structure | 461 / 138 / 28 | 1.21 | 0.19 ms |
| (b2) `mekanism_extras` transmitter BE ticks | 408 (+10) | 0.80 | 0.13 ms |
| (a)+(c) add-on machines/factories/tanks (compact fission/wind, extras tanks/factories, evolved) | 111 | 0.21 | 0.03 ms |
| **subtotal: add-on BEs' own ticks** | **10 633** | **20.45** | **3.18 ms** |
| (b3) neighbour callbacks into `mekanism:` transmitters triggered by foreign region tiles (SolarFlux 1 393, Titanium 81, …) | 1 627 | 3.13 | (follows the caller) |
| (i) SolarFlux panels calling Mekanism capabilities / inserting energy | 374 | 0.72 | (follows the caller) |
| (e3) radiation `onLivingTick` | 91 | 0.18 | — |
| rest | 55 | 0.1 | — |

Rig region threads show the same shape (pJ1-B 28.2 %, pJ5-B 24.0 % of region samples).

---------------------------------------------------------------------------------------------------------------------

## 2. Shared state and exact cross-thread hazards (if Mekanism BEs ran off MAIN, and where it already happens)

### 2.1 Who writes a machine's tanks / energy containers besides the machine

| writer | code path | thread today |
|---|---|---|
| the network tick (all networks, all dimensions) | `TransmitterNetworkRegistry.onTick` `:134-145` (`ServerTickEvent` END; `net.onUpdate()` `:141-142`) → `BoxedChemicalNetwork.onUpdate :214` → `tickEmit :194` → `EmitUtils.sendToAcceptors :211` → `ChemicalHandlerTarget` → `ProxyChemicalHandler` → `BasicChemicalTank.insert :68-81` (`stored.grow` `:81`); `EnergyNetwork.onUpdate :148` → `tickEmit :126` → acceptors, `energyContainer.extract :159`; `FluidNetwork.onUpdate :162` → `sendToAcceptors :159` | MAIN |
| neighbour machines' ejectors | `TileComponentEjector.tickServer :114` → `eject :133-184` → `ChemicalUtil.emit :179` / `FluidUtils.emit :181` / `CableUtils.emit :184` into neighbour capabilities | the neighbour's BE thread |
| transmitters pulling | `BoxedPressurizedTube`/`MechanicalPipe`/`UniversalCable.pullFromAcceptors` (BE tick) → `extract` from the machine's tank | transmitter's BE thread (MAIN for `mekanism:`, region for `mekanism_extras` — CONFIRMED live) |
| other mods | AE2 import/export/storage buses via appmek and `ProxyItemHandler` (MAIN, pinned), fluxnetworks (MAIN tick event), powah cables (MAIN on live), MM ports (MAIN on live), **SolarFlux / PneumaticCraft (region threads, CONFIRMED live)** | caller's thread |
| players | menu slot clicks / container sync (`MekanismContainer`), GUI buttons | player-handling thread |
| side effect of an insert | `TileEntityMekanism.java:936` (`lastEnergyTracker.received` inside `insertEnergy`) | inserter's thread |

Container code is unsynchronised read-modify-write: `BasicChemicalTank.insert :68-81` checks `isEmpty`/type then
`stored.grow` (the 2026-11-23 ISE "Can't modify the empty stack" is this window); `extract :96-104` `stored.shrink`;
`BasicEnergyContainer.insert :82-90` `stored = stored.plusEqual(..)` and `extract :101-105` `minusEqual` mutate a
**mutable `FloatingLong` in place** — two threads can tear the value (energy created or lost, no exception).

### 2.2 Network buffers (one object shared by all transmitters of a network)

`EnergyNetwork.energyContainer :32`, `BoxedChemicalNetwork.chemicalTank :47`, fluid tank: written by the network tick
(MAIN), by every member transmitter's `pullFromAcceptors` (BE thread), by foreign inserts into a cable/tube capability
(proxied to the network buffer — live: SolarFlux → `BasicEnergyContainer.insert` → `EnergyNetwork.onContentsChanged`),
by merges `EnergyNetwork.java:63-65, 75-78` (`absorbBuffer`), `BoxedChemicalNetwork.java:108, 134-150`, and by
`BufferedTransmitter.recheckConnectionPrechecked :91-115` (network merge: `adoptTransmittersAndAcceptorsFrom`,
`deregister`, `commit`, `clampBuffer`) which runs inside `refreshConnections` on whatever thread delivers the neighbour
callback.

### 2.3 Transmitter connection state and acceptor caches

`Transmitter.refreshConnections(Direction) :483-504` writes `currentTransmitterConnections` and
`acceptorCache.currentAcceptorConnections`; `isValidAcceptor` → `AcceptorCache.isAcceptorAndListen :75` →
`updateCachedAcceptorAndListen :24-45` writes the per-transmitter `cachedAcceptors` EnumMap and calls
`markDirtyAcceptor :556-558` → `NetworkAcceptorCache.acceptorChanged` (covered by addon M-A lock, 0.1.1) →
`registerChangedNetwork` (covered by M-A). Triggered by `BlockTransmitter.onNeighborChange :96-101` on the thread that
changed the neighbour. Registry state (`TransmitterNetworkRegistry.java:41-47`: `transmitters` multimap,
`networks`, `newOrphanTransmitters`, `invalidTransmitters`, `changedTicketChunks`) is MAIN-only except the two sets
M-A guards.

### 2.4 Logistical transporters (items)

`LogisticalTransporterBase.onUpdateServer :110` iterates its own `transit` map `:138` and hands a stack to the next
transporter with `transmitter.entityEntering(stack, …) :161` → `addStack :342-343` (`Int2ObjectOpenHashMap.put` on the
OTHER transporter's map) — a cross-BE write. Statics: `TransporterManager.flowingStacks :19` (C1, fixed by the
production coremod), `PathfinderCache.cachedPaths :14` (fixed only in the offline oracle `mod_compound_races.js`,
NOT in production). If two adjacent transporters tick on different threads: CME, a lost entry (item vanishes) or a
stack in two maps (dupe).

### 2.5 Multiblocks

Every part runs `structure.tick` (`TileEntityMultiblock.onUpdateServer :92-96`); the master runs the shared
`MultiblockData` tick (`:100-139`). `MultiblockManager.managers` static `:18`; per-type `caches` HashMap `:23`
written by `trackCache :39-40`, `replaceCaches :76-78`, read+synced by `handleDirtyMultiblock :84-92` on the master's
thread. Structure validation explores across chunks (`Structure.validate :216`, `FormationProtocol`). Consequences:
(1) all parts of ONE structure must tick on one thread (a structure spanning a border band has parts on MAIN and parts
on a region today); (2) the per-type manager is global: two structures of the same type on two threads race on
`caches` — fission parts tick on BOTH `NestWorld-Region-0-mining` and `NestWorld-Region-0` on live (STRONGLY INDICATED
hazard, no error seen); (3) ports/valves (`fission_reactor_port`, turbine valve, induction port, boiler valve…) are
network acceptors whose capability proxies write the multiblock's shared tanks — so a multiblock is part of the island
of every network that touches its ports; (4) mixed-namespace structures exist (`mekanism_extras:reinforced_induction_casing`
in a `mekanism:` induction matrix — parts on two threads today).

### 2.6 Global managers

| state | code | rule |
|---|---|---|
| frequencies (security, teleporter, QE, QIO, inventory) | `FrequencyManager.managers` static `:22`, `frequencies` LinkedHashMap `:23`; `tick :48` (MAIN, `CommonWorldTickHandler.serverTick`); `validateAndUpdate :84-85` (`computeIfAbsent`, from every tracked tile's `TileComponentFrequency.tickServer`) | global; QE/teleporter/QIO share inventories/tanks across arbitrary positions and dimensions ⇒ **stay on MAIN** (or one owner for all users of a frequency) |
| QIO | `QIOFrequency` `:51-62` (`driveMap`, `itemDataMap`, lookup maps, `playersViewingItems`) | global per frequency ⇒ MAIN |
| radiation | `RadiationManager.radiationTable :83`, `meltdowns :85`, player maps `:86-87`; `radiate :181/196`, `dumpRadiation :209/220` (on BE removal / venting), `tickServer(player) :355`; `onLivingTick` already on region threads on live (91 samples) | global ⇒ writes must be owned by one thread; reads from other threads need a snapshot |
| recipe input caches | `AbstractInputRecipeCache.initCacheIfNeeded :27-29` sets `initialized` before filling; `clear :23-24` on reload | lazy-init race: one lookup can see an empty cache (visible: a recipe not found once) |
| chunk loader upgrade | `TileEntityMekanism.java:447` → `TileComponentChunkLoader.tickServer` (forced tickets) | global ⇒ MAIN |
| per-tile capability caches | `CapabilityCache.capabilityResolvers :23` (IdentityHashMap), `semiDisabled :26`; `EnergyHandlerManager.handlers/cachedCapabilities` `computeIfAbsent :70-71` | lazily populated by the FIRST caller of `getCapability` on any thread: concurrent first lookups corrupt a HashMap. Live: SolarFlux (region) runs `EnergyHandlerManager.resolve` `computeIfAbsent` on MAIN-owned tiles (CONFIRMED, 69 samples) |
| world side effects of a tile tick | `setBlockAndUpdate` active state `TileEntityMekanism.java:453`, comparator `:375/:468`, `sendUpdatePacket` | Core generic rules (owner routing / world-op queue) |
| neighbour reads | `WorldUtils.getTileEntity :149-164`, `isBlockLoaded :75` (ejector, transmitters, structure validation) | cross-region reads use Core's read protection; writes do not |

### 2.7 Other mods' BEs that are pinned to MAIN and reach into Mekanism

AE2 + appmek (storage/import/export buses, interfaces; `ae2` pinned): 0.33 % of live MAIN; 36 of 275 machines (13 %)
have an AE2 neighbour (census). fluxnetworks pushes energy from its MAIN `ServerTickEvent` (0.33 %); powah cables
(0.23 %, on MAIN on live); MM Mekanism ports (on MAIN on live: 4/4 samples). Any Mekanism BE these reach must stay
on the same thread as the caller, or the crossing must become a typed transfer (§4 CR-4).

---------------------------------------------------------------------------------------------------------------------

## 3. Staged plan

Ordering = (measured gain) / (risk × effort). All MAIN gains are LIVE estimates from §1.2 (1 % ≈ 0.41 ms/tick CPU);
"HYPOTHESIS until measured" applies to every gain until an A/B series on the rig confirms it.

| # | milestone | leaves MAIN (live est.) | needs Core? | public Mod API? | size |
|---|---|---|---|---|---|
| M0 | LIVE-RISK: close today's cross-thread hole (config + small addon) | **adds** MAIN load (option-dependent, §5.3) | no | no | 1–5 d |
| M1 | COST-001 (+COST-002): same work cheaper | −0.25…0.4 ms (+ ≈ −0.1 ms COST-002); region −1.1…−1.8 ms-equiv | no | no | 0.5 d + 2–3 d |
| M2 | ISLAND-CENSUS: offline count of qualifying islands | 0 (decides M3's value) | no | no | 1–2 d |
| M3 | ISLAND-ACTOR v1: qualifying islands as actors on one `mekanism` execution domain | ceiling ≈ 2.8 ms (+ add-on load moved by M0) × F (fraction qualifying, M2) | no new primitive; existing internal `ExecutionDomains` + 2 small internal hooks | no | 3–4 weeks |
| M4 | KEYED domains: one actor per island on a pool (shared with AE2 M4) | 0 MAIN; removes the single funnel thread | **yes**: CR-1 | internal-first; facade later | Core 1–2 w + addon 1 w |
| M5 | BOUNDARY transfers: islands that touch AE2/flux/foreign owners | remaining (i)/(c) parts of islands refused in M3 | **yes**: CR-4 (internal typed message) | no (not a bounded primitive, §4) | 2–3 w |
| M-X | (evaluated, rejected) uncoupled standalone machines on their region | ≈ 0.1 ms | no | no | — |

### M-X (evaluated honestly, rejected) — "standalone machines tick on their region"
Census: 216/275 machines (79 %) neighbour a Mekanism transmitter, 36 (13 %) an AE2 BE, 22 (8 %) other mods only, 1 none.
Even if ALL machine work moved, (a) is 1.42 % ≈ 0.58 ms; the uncoupled 1–8 % of machines are ≈ 0.01–0.05 ms, and
the one-tick window when a cable is placed next to one (network emits into it on MAIN while it ticks on a region)
remains. Not worth a release. **No first milestone of the "unpin a class of machines" kind exists.** The only class
whose external interactions all go through guarded capabilities would have to exclude every network acceptor; that
is the same uncoupled set.

### M0 — MEK-LIVE-RISK-001 (correctness first; ships alone within days)
- What: remove the cross-thread writes that exist TODAY (§5). Recommended composition (owner chooses, §5.3):
  M0-A pin the Mekanism add-on namespaces; M0-B neighbour-affinity position pins for foreign ticking BEs adjacent to
  MAIN-ticked Mekanism BEs (SolarFlux panels etc.); M0-C addon routes `Transmitter.onNeighborTileChange` arriving on a
  non-owner thread to the transmitter's BE domain.
- Leaves MAIN: nothing; it ADDS load (M0-A ≈ +3.2 ms/tick now, ≈ +1.5 ms after M1/COST-002; M0-B ≈ the adjacent panels'
  ticks only; M0-C ≈ +0.5 ms-equiv of refresh checks only when routed — see §5.3 for the cheaper "detect on caller,
  apply on owner" variant, ≈ 0).
- Mechanism: M0-A pin file (`/nestworld pinmod <ns>`); M0-B existing Core `BlockEntityExecutionDomain.pinPositionToMain`
  (CORE-PINZONE-001, ref-counted) from an addon chunk-load/neighbour hook (same pattern as the AE2 neighbour affinity);
  M0-C existing internal `BlockEntityExecutionDomain.enqueueForBlockEntityDomain` (Core-internal compat primitive).
- Proof: on the island clone (same jar), a mixed fixture (extras tubes/cables/transporters + `mekanism:` ones +
  extras tanks + a SolarFlux panel on an energy cable) with the conservation counters of M3 (§3.4) in "diagnostic"
  mode: **foreign-access counter** (container mutations of a Mekanism object from a thread that is not the object's
  BE domain) must be > 0 before (negative control = today's config) and 0 after; closed-loop totals exact over 30 min;
  MAIN ms/tick in 3 alternating pairs (cost measurement).
- Kill switch: unpin / release pins (runtime commands); M0-C behind `-Dnestworld.compatMek.neighborRoute`.
- Player-visible: M0-A/B none (single-thread stock semantics restored). M0-C: a transmitter's connection to a changed
  neighbour is recomputed at its owner's next safe point instead of inside the neighbour's `setChanged` — ≤ 1 tick
  later; with the "detect on caller, apply on owner" variant only REAL changes are deferred (a newly placed acceptor
  gets connected ≤ 1 tick later). Owner to accept or reject.

### M1 — MEK-COST-001 deploy (+ COST-002)
- What: deploy addon 0.2.0 with `-Dnestworld.compatMek.frequencyTickFast=true` (already implemented and proven:
  verify 0 mismatches over 6.4 M checks, negative control detects, island A/B −56…−60 % of the target); then COST-002:
  the same pattern for `TileEntityMekanism.persists(HEAT)` (per-tile constant) and `LastEnergyTracker.received(t, ZERO)`
  (no-op when nothing was received and the tracker already rolled) — live MAIN 0.15 + 0.11 %, region 2.24 + 1.97 %.
- Gain (live est.): MAIN −0.25…−0.4 ms (COST-001), −≤ 0.1 ms (COST-002); region threads −≈ 3 700 samples (COST-001)
  and up to −2 100 (COST-002) — this directly lowers the cost of M0-A.
- Mechanism: addon-only mixins, exact no-op conditions, verify 1/N against the original, auto-disable on mismatch.
- Proof: as MEK-COST-001 §4 (equivalence verify + TEST-ONLY negative control + ≥ 3 alternating pairs).
- Kill switch: the startup flag (default off). Player-visible: nothing (skipped calls are proven no-ops).

### M2 — MEK-ISLAND-CENSUS (read-only, offline)
- What: extend `tools/becensus.py` into an island census on the 2026-11-30 world copy: graph = Mekanism-family BEs;
  edges = transmitter↔transmitter of a compatible type, transmitter↔acceptor (any BE with a capability on that side),
  machine↔machine adjacency (ejector reach), multiblock part↔part (contiguous structure blocks of one multiblock
  type), QE/teleporter/QIO frequency (all users of a frequency are one node). Per island: size, namespaces, whether it
  touches a "MAIN-bound" BE (AE2 family, fluxnetworks point/plug, powah, MM ports, any pinned type, a chunk-loader
  upgrade, a QE/teleporter/QIO), whether it spans region border bands (from `nestworld-regions-*.dat`), and its sampled
  cost (join with JFR by class).
- Output: F = cost share of MAIN Mekanism work that lives in islands with no MAIN-bound neighbour (M3 gain), and the
  refusal reasons ranked by cost (M5 order).
- Why first: if the main base is one island that touches AE2 in one place, M3 gains ≈ 0 until M5 — this must be known
  before 3–4 weeks of work. Size 1–2 days. No proof needed beyond spot checks in-game on the clone.

### M3 — MEK-ISLAND-ACTOR-001 v1 (the real unpin; addon-internal on the existing domain backend)
- What leaves MAIN: for every CLAIMED island: its transmitters' BE ticks, its acceptor machines' BE ticks (incl.
  ejectors, bookkeeping, comparators), its multiblocks' part/master ticks, and its networks' `onUpdate` — all executed
  by one domain thread in stock order. Live ceiling (b1 0.85 + b2 0.34 + a 0.58 + c 0.59 + d 0.07 + f 0.19 + h 0.20 +
  e1-after-M1 ≈ 0.05) ≈ **2.8 ms/tick × F**, plus the add-on load M0-A moved to MAIN (≈ 1.5 ms after M1) for islands
  that contain add-on BEs. Stays on MAIN: networks/members of refused islands, (i) foreign callers (0.38 ms),
  frequencies/QIO/teleporters/QE, chunk-loader tiles, radiation manager.
- Mechanism (existing Core, as used by AE2 model A): `ExecutionDomains.open("mekanism")` handle;
  `claim(level, positions, beTypeIds)` for every member position of an island ⇒ the patched BE loop diverts those
  tickers to the domain (`keepOnMain` / `flushDiverted`) before the pin/region decision; MAIN's
  `TransmitterNetworkRegistry.onTick` (addon mixin) submits `network.onUpdate()` of each claimed network as an owned
  job on the same handle at the stock point (server tick END) instead of running it inline ⇒ FIFO per handle gives
  "all member BE ticks of tick T, then the island's networks of tick T" = stock order inside the island; unclaimed
  networks run inline on MAIN as today (exactly once: the mixin skips a network on MAIN only after the submit returned
  true; a false return runs it inline). Claim decisions only at the domain barrier (`applyRequests`), the same epoch
  machinery AE2 uses.
  Claim rule (fail-closed, recomputed on every topology event: network merge/split, `acceptorChanged`, multiblock
  formed/unformed, chunk load/unload, pin change): every member is a Mekanism-family BE or an acceptor whose type is on
  an audited allowlist; no member and no member's neighbour is MAIN-bound (§2.7), a QE/teleporter/QIO, a chunk loader,
  or in a chunk below FULL; no foreign TICKING BE adjacent to a member (it could call in from its own thread); island
  size ≤ cap. Anything else ⇒ refused ⇒ stays on MAIN (pinned) = today's behaviour.
  Two small Core-internal hooks (no new primitive; both exist in narrower form): (1) `beforeForeignAccess(level,pos)`
  = the existing `ExecutionDomains.beforeBlockChange` bounded owner-idle wait, called from menu open / slot click /
  block break on claimed positions (players are the remaining foreign accessor); (2) neighbour callbacks into claimed
  members queued to the island's next job start (AE2 BLOCK-CB-QUEUE pattern, addon-side).
  Global managers: radiation writes from members (`radiate`/`dumpRadiation`) → addon routes to MAIN as a typed
  deferred op (≤ 1 tick, radiation is already applied with chunk-level granularity); `FrequencyManager.validateAndUpdate`
  for SECURITY → addon lock on the manager map (audit item D); recipe-cache init → addon synchronized init (audit G);
  `MultiblockManager.caches` → addon lock per manager (a structure's manager calls happen only on master ticks and
  formation; uncontended in practice).
- What must be proven and HOW (design the ledgers; model: AE2 transit ledger):
  1. **Foreign-access sensor = 0** (the safety invariant). The addon stamps each claimed island with its executing
     thread for the duration of a job; every mutation entry of a member's containers (`BasicEnergyContainer.insert/
     extract/setEnergy`, `BasicChemicalTank.insert/extract/setStack/grow/shrink`, `BasicFluidTank.*`,
     `BasicInventorySlot.insertItem/extractItem/setStack`, `LogisticalTransporterBase.addStack/remove`, network
     buffers) checks "current thread == island executor, or island idle and caller is its fallback owner". Counter
     `foreignAccess` per resource type, with the stack of the first 16 hits. Gate: 0 in every run. Negative control:
     TEST-ONLY `-Dnestworld.compatMek.testNetworkOnMain=true` (members claimed, networks left on MAIN = today's add-on
     situation) must make it > 0 within the fixture.
  2. **Energy ledger** (per island, exact at quiescence): `Σ stored(member containers + network buffers)` at claim =
     E0; at demotion/stop E1; `E1 − E0 = produced − consumed + inBoundary − outBoundary`, where produced/consumed are
     counted at the only internal source/sink calls (generator production inserts, machine recipe energy use via
     `MachineEnergyContainer.extract(…, INTERNAL)`), boundary = transfers with non-members (zero in M3 by the claim
     rule; M5 adds them through the transit ledger). Mismatch tolerance: 0 (FloatingLong is exact).
  3. **Fluid / chemical ledgers**: the same per substance type (`FluidStack` by fluid, `ChemicalStack` by chemical);
     sources/sinks = recipe input consumption and output production in `CachedRecipe` (counted at its `finishProcessing`
     hooks) and dumping/venting (`dumpRadiation`, gas burning, flare) counted as sinks.
  4. **Item ledger** (transporters, bins, machine slots): per island Σ items in member slots + transporter `transit`
     maps; sources/sinks = recipe outputs/inputs and boundary; plus the transporter invariant "every TransporterStack id
     is in exactly one `transit` map" checked at each job end in verify mode (catches the §2.4 dupe/loss directly).
  5. **Replay equivalence** (the strongest check, cheap because islands are deterministic inside): a fixture layout
     (creative sources → cables/tubes/pipes/transporters → machines and factories with ejectors → a dynamic tank /
     induction matrix / small fission reactor → creative sinks with counters) started from the same world snapshot,
     run N = 6 000 ticks pinned (B) and claimed (A); dump every member container at ticks 1 200 / 3 000 / 6 000 by tick
     number: **must be identical**. Negative controls: TEST-ONLY `testSkipOneNetworkTick` (one network `onUpdate`
     skipped at tick 1 000) must produce a diff; `testNetworkOnMain` must produce foreign accesses.
  6. **Exactly-once network tick**: per network per tick `onUpdate` count = 1 (counter on both paths), gate.
  7. Validity counters as AE2: 0 job failures, 0 CME, 0 watchdog, 0 auto-pin events, claims stable (no flapping).
  Rig scenario: (a) island clone (CPUs 20-23, same Mekanism jar, tmpfs world) for fixtures 1–6, each with its negative
  control; (b) WP3B rig (copy of the live world) for engagement (`/nwcompatmek islands`: claimed / refused by reason,
  vs. the M2 census) and ≥ 5 alternating pairs of MAIN cpu ms/tick and p95; (c) ≥ 60 min soak with churn (cable
  place/break, machine break, chunk unload/reload of an island edge, multiblock unform/reform) — ledgers exact at stop.
- Kill switch: `-Dnestworld.compatMek.islands=false` (default) ⇒ mixins not applied, stock bytecode;
  runtime `/nwcompatmek islands off` ⇒ every island released at the next barrier (fail-closed, = pinned behaviour).
- Player-visible differences (target nothing; list for the owner): T1 neighbour/comparator notifications and the
  machine active-state block change (`TileEntityMekanism.java:453`) issued from the domain thread are applied by MAIN
  after the job (Core world-op queue) — a comparator next to a Mekanism machine and the on/off texture update ≤ 1 tick
  later (removed by CR-3); T2 a neighbour callback into an island member is applied at the island's next job start
  (≤ 1 tick; a cable connects to a newly placed machine ≤ 1 tick later); T3 a player's click on a claimed machine waits
  (bounded) until the island job is idle — latency only. No resource is ever moved later or earlier inside an island.
- Size: 3–4 weeks of agent work including fixtures and proof (AE2 model A took ~3 weeks to a clean series and still
  had a loss bug found only by its ledger — the ledgers above are therefore part of v1, not an afterthought).

### M4 — MEK-KEYED-001 (one actor per island; no single funnel thread)
- What: replace the single `mekanism` domain thread by the keyed pool (CR-1), key = island id; independent islands
  (and independent AE2 grids) run concurrently. MAIN gain 0 by itself; worker parallelism and the owner's "no single
  thread for everything" principle. Proof: two islands in different places, both claimed, ledger 0, foreign-access 0,
  worker time split across threads; plus the CR-1 contract tests. Kill switch: `-Dnestworld.domains.keyed=false`
  (falls back to one FIFO per handle = M3 behaviour). Size: Core 1–2 weeks (shared with AE2 M4) + addon ≤ 1 week.

### M5 — MEK-BOUNDARY-001 (islands that touch other owners)
- What: islands refused in M3 only because they touch AE2 (13 % of machines), fluxnetworks, powah, MM ports: the
  crossing becomes a typed, ORDERED, loss-free transfer with the resource held in a transit record (CR-4), so the
  island can be claimed while the foreign BE stays with its owner. Gain: the cost of those islands (from M2).
  Proof: transit ledger per resource (in − out − held = 0 at stop), TEST-ONLY lose-one negative control, plus M3's
  ledgers. Player-visible: a transfer across the boundary lands ≤ 1 tick later than stock (stock: inside the caller's
  call) — owner decision; AE2 model A already carries the same class of difference (its T1/T3).

---------------------------------------------------------------------------------------------------------------------

## 4. Core requirements (written for a Core agent; follows `NESTWORLD_API_ARCHITECTURE.md`, `ExecutionDomainPrimitive.md`, GMEIL vocabulary)

Per milestone: M0, M1, M2 need nothing from Core. M3 needs no new primitive (existing internal `ExecutionDomains`
handle: `open`, `submit`/`submitOwned`, `claim`/`release`/`owns`, `isDomainThread`; `BlockEntityExecutionDomain`;
`pinPositionToMain`) plus two narrow internal hooks (CR-2, CR-3). M4 needs CR-1. M5 needs CR-4. **No milestone needs
public Mod API**: everything is addon-internal, at the level compat addons already use (internal-first, as the
ExecutionDomain draft itself is). Nothing below puts a Core type (region, mailbox, thread, `WorldRegion`) into a
public signature; `ResourceKey<Level>`/`BlockPos` longs are vanilla types, as in the existing draft.

Why the network-as-actor is NOT expressed as "run a closure on another owner's thread": the job submitted to a domain
is the mod's OWN tick work on state the domain owns by claim (the ExecutionDomain contract's purpose: "a bounded piece
of its own server-tick work"), not code sent into an owner it does not hold. Every crossing into state owned by
someone else (another key, MAIN, a region) is either refused by the claim rule (M3) or a closed typed transfer (CR-4).

### CR-1 Keyed execution domains — extension of `ExecutionDomainPrimitive` (shared with AE2 M4; one primitive, not two)

The AE2 line needs "one worker per grid"; this line needs "one worker per island". Same shape ⇒ one primitive.

Internal backend: `net.nestworld.region.ExecutionDomains` (Domain.loop → per-key FIFO queues + bounded pool);
facade: `net.nestworld.modapi.domain` (draft).

```java
// facade (projects/modapi, zero Core deps; inline backend on stock Forge)
KeyedDomainHandle h = NestWorldDomains.openKeyed("mekanism", /*maxParallel*/ 0 /* 0 = Core decides */);
DomainKey k = h.key(islandIdentity);                        // opaque; identity = the addon's object (==)
boolean queued = h.submit(k, touchedLevels, job);           // MAIN only; false ⇒ caller runs job inline NOW
boolean owned  = h.submitOwned(k, touchedLevels, job);      // model-A job: touches only k's claims
h.claim(k, level, long[] positions, String[] beTypeIds);    // takes effect at the next barrier (epoch)
h.release(k, level, long[] positions);
boolean h.owns(k, level, long pos);  DomainKey h.currentKey();   // null off-domain
void h.awaitAll();  void h.awaitKey(k);  String h.stats();       // per-key jobs/ms/await/failures
```

What changes in the contract (guarantee numbering of `ExecutionDomainPrimitive.md`):
- **Ordering** "FIFO per handle" → **FIFO per key**; jobs of different keys may run concurrently on different pool
  threads; no order across keys (GMEIL `DEFERRABLE_COMMAND`: per-owner order only).
- **G1 Exclusion**: unchanged in meaning — MAIN does not start level L's BE phase / chunk tasks / save / stop while an
  EXCLUSIVE job of ANY key touching L is queued or running. NEW: claims are per key and disjoint (a position belongs to
  at most one key; `claim` of a position held by another key is refused at the barrier, counted).
- **G2 Lease** — the one that genuinely changes: today one thread holds the acting-main lease for its levels; with
  keys, several threads can hold leases on the same level at once. New rule: a keyed job may (a) access block entities
  only at positions claimed by its own key (`getBlockEntity` on any other position returns the read-only snapshot path
  or empty — enforced by an owner assertion counted as `keyedForeignBeAccess`, gate 0), (b) read loaded chunks only via
  `leaseLoadedChunk`/`emptyChunk` (published snapshot), (c) write world state only through the typed world-op queue
  (`domainSetBlock`/`domainNeighbor`/`domainScheduleTick`, applied by MAIN in request order). Exclusive (non-owned) jobs
  keep today's full lease but run one at a time per level.
- **G3 No new deadlock**: unchanged, plus "a job of key K never waits for a job of key K′"; `callMain` stays
  (synchronous MAIN service per BARRIER_MAIN_SERVICE) but the MAIN-side service loop must handle several parked
  requesters (one per pool thread) — today it assumes one serial worker (AE2 plan M4 item 1).
- **G4 Fallback**: unchanged — no NestWorld Core / domains disabled / pool unavailable / non-MAIN submit ⇒ `submit`
  returns false and the caller runs inline; the stock-Forge inline handle runs every job on MAIN in submission order
  (= today's single-thread behaviour, claims are no-ops).
- `awaitAll` waits for every key; `flushDiverted` hands diverted tickers to their key's queue (one job per key per
  level, not one per level).

Invariants: (I1) one key never runs on two threads at once; (I2) claims disjoint across keys; (I3) a keyed job
touches only its key's claims + snapshot reads + typed world ops; (I4) per key FIFO; (I5) MAIN level barriers wait only
for exclusive jobs; (I6) every submitted job has one terminal outcome (`SUCCESS`, `FAILED_CONTAINED` …, FAILURE_MODEL);
a job failure demotes the key (claims released at the next barrier, the addon falls back to MAIN) — never retried.

Definition of Done: contract `docs/contracts/ExecutionDomainPrimitive.md` v2 (keyed section, the guarantee diff
above); unit tests (FIFO per key; I1 under contention; disjoint-claim refusal; `awaitAll`/`awaitKey`; inline fallback
on stock Forge; failure ⇒ demotion); integration test (two keys claimed in one level, concurrent; negative: a job
touching another key's claim trips `keyedForeignBeAccess`); failure semantics per FAILURE_MODEL; telemetry in
`/nestworld domains`.

### CR-2 Owner-idle gate for foreign accessors of claimed positions (internal hook, not API)

Generalise `ExecutionDomains.beforeBlockChange(level,pos)` (bounded wait until the owner is idle,
`LIFECYCLE_WAIT_MS`) to `beforeForeignAccess(level, pos, Kind)` with Kind ∈ {BLOCK_CHANGE, MENU_OPEN, MENU_CLICK,
MENU_SYNC}; called by Core's menu/interaction dispatch when the target position is claimed. Timeout ⇒ the access is
NOT performed and the interaction is refused visibly (same as a busy-server click), never run concurrently; counter.
DoD: section in `ExecutionDomainPrimitive.md`; tests for wait, timeout-refusal, no deadlock with `callMain` servicing.

### CR-3 CORE-WORLDOPS-SAME-DOMAIN (already proposed by the AE2 plan)

When every BE affected by a neighbour/comparator notification belongs to the current key (or has no BE), apply it
inline instead of queueing for MAIN. Removes Mekanism T1 (comparators / active state ≤ 1 tick late) for island-internal
neighbours. DoD: contract note + test that the inline path is taken only when all affected positions are owned.

### CR-4 Boundary resource transfer — closed typed message (Core-internal compat primitive; NOT public API)

Why not a public Bounded Mutation Primitive: the receiving side is the target BE's capability handler, i.e. opaque mod
code (Mekanism proxy → container → `onContentsChanged` → network/registry), so Core cannot enumerate its mutation
boundary ("Primitives vs semantic orchestration"); it becomes public only after a per-handler-type certification model
exists (GMEIL CERTIFICATION_RULES, version-pinned like MekGate). Until then it is an internal, closed, typed message
used by compat addons, with Core owning delivery, ownership resolution and accounting:

```
ResourceTransfer(kind ∈ {ENERGY_FE_OR_J, FLUID, CHEMICAL(gas|infusion|pigment|slurry), ITEM},
                 level, targetPos, side, amount ≤ declared bound, payload type, transitId)
```
- Ownership contract: mutates exactly (target BE's handler on `side`) on the target's BE execution domain
  (`BlockEntityExecutionDomain` resolution, re-resolved immediately before apply); the sender's held amount is owned by
  the sender's transit record.
- Delivery contract: `DEFERRABLE_COMMAND`, at-least-attempted-once, never duplicated (transitId), reroute on owner change
  within the bounded redelivery limit; terminal = SUCCESS(accepted, remainder) | FAILED_CONTAINED(TARGET_REMOVED,
  NO_CAPABILITY, REDELIVERY_LIMIT, HANDLER_THREW) — every terminal returns the remainder to the sender.
- Temporal contract: `ORDERED_COMMAND` per (sender, target) pair; loss-free: the resource is at every moment in exactly
  one of {sender container, transit record, target container}; on timeout nothing is replayed after the receiver
  claimed the message (WAIT_MODEL); the remainder is credited back at the sender's next safe point; ledger
  in − out − held = 0 at quiescence (the AE2 transit ledger generalised per resource kind).
- Visibility contract: execution-path timing is not contractual (same-owner fast path = synchronous, otherwise next
  safe point); the sender must not assume the target saw the resource when the call returns.
- Stock Forge inline behaviour: direct handler call on the caller's thread, synchronous, remainder returned immediately
  (= stock).
- DoD: `docs/contracts/ResourceTransferMessage.md`; tests per kind (accept all / partial / none / target removed /
  owner moved / handler throws), ledger exact incl. a TEST-ONLY lose-one negative control; failure semantics as above.

### Statement on sharing with AE2
CR-1 is exactly the AE2 plan's M4 proposal (`registerKeyedDomain`/`submitKeyed`/per-key claims/`currentKey`), with the
G2 lease restriction made explicit. Build it once; both addons consume it; key = opaque identity supplied by the addon
(grid object / island object). CR-3 is the AE2 plan's §6 proposal. CR-4 generalises the AE2 bus transit to a
Core-delivered message so neither addon owns cross-owner delivery logic.

---------------------------------------------------------------------------------------------------------------------

## 5. Live risk today — re-checked against current code and the current pin list

### 5.1 Pin state (read-only, `world/data/nestworld-pinned-mods.txt`, namespaces only)

Pinned mods: advanced_ae, ae2, ae2omnicells, aeallpattern, appflux, botania, botanicalextramachinery,
botanicalmachinery, crazyae2addons, expatternprovider, extendedae_plus, libx, mae2, megacells, **mekanism**,
molecularmanipulator, mythicbotany, neoecoae, packagedauto. BE type pins (`nestworld-be-pins.txt`): none Mekanism-related
(voidminers:solar_panel_base, flowline:pipe, mm:auto_sieve_controller, …). NOT pinned: `mekanism_extras`,
`mekanismgenerators`, `evolvedmekanism`, `compactmekanismmachines`, `solarflux`, `industrialforegoing`/titanium,
`pneumaticcraft`. Live addon: `nestworld-compat-mekanism-0.1.1` (M-A: registry + acceptor-cache publication only).

### 5.2 Paths that exist today (all LIVE JFR 2026-11-30 unless noted)

| # | path | evidence | resource | label |
|---|---|---|---|---|
| L1 | `mekanism_extras` transmitter BE ticks on region threads (`pullFromAcceptors` → network buffer) while EVERY network is ticked on MAIN (`TransmitterNetworkRegistry.java:134-145`) — true for extras-only networks too | 380 region samples under `TileEntityTransmitter.tickServer` in extras `pullFromAcceptors`/buffer code; region `BasicFluidTank/BasicChemicalTank.insert` into network buffers from `TileEntityTransmitter` (4+3+1 samples) and `extract` from machine tanks (3+2) | fluid, chemical, energy | CONFIRMED (both sides sampled) |
| L2 | add-on machines/tanks (extras chemical tanks, compact machines) on regions push into MAIN-ticked network buffers / pinned machines | region `TileEntityMekanism` → `BasicChemicalTank.insert` into a network buffer 9 samples; into tile containers 14 | chemical, energy | CONFIRMED |
| L3 | SolarFlux panels (region) insert FE into Mekanism energy containers and cable network buffers; first-time `getCapability` populates `EnergyHandlerManager` maps (`computeIfAbsent :70-71`) of MAIN-owned tiles | `SolarPanelTile.normTick` → `ForgeEnergyIntegration.receiveEnergy` → `BasicEnergyContainer.insert` (26 tile + 12 network-buffer samples); `EnergyHandlerManager.resolve` 69 | energy | CONFIRMED |
| L4 | foreign tiles' `setChanged` on regions (SolarFlux 1 393, Titanium 81) → `BlockTransmitter.onNeighborChange` → `refreshConnections` on pinned `mekanism:` transmitters; writing branch `updateCachedAcceptorAndListen` 75, `markDirtyAcceptor` 2 | §1.3 (b3) | connection state; can merge networks (`recheckConnectionPrechecked`) | CONFIRMED (reads + rare writes) |
| L5 | `mekanism_extras` logistical transporters on regions next to `mekanism:` transporters on MAIN (overworld census: 20 extras + 76 `mekanism:` ultimate transporters) — cross-map `entityEntering :161`, `PathfinderCache` static not fixed in production | 18+7 region samples of extras transporter ticks; census | **items** | STRONGLY INDICATED (code + census; no same-network proof) |
| L6 | generators/extras/evolved multiblocks on two region threads; mixed-namespace induction matrices; fission ports fed by MAIN-ticked `mekanism:` tubes | fission parts on `Region-0-mining` (6 965) and `Region-0` (252); census: 16 fission ports, 53 extras induction casings | coolant/fuel/waste, energy | STRONGLY INDICATED |
| L7 | radiation reads on region threads (`onLivingTick`) vs MAIN writes | 91 region samples | radiation | STRONGLY INDICATED (low impact) |

### 5.3 Plain answer and the configuration-only mitigation

- **Is a dupe/loss/crash possible today? Yes.** Energy, fluid and chemical amounts can be created or lost silently
  (L1–L3, L6), a CME / ISE / HashMap corruption crash is possible (L1, L3, L4, L6), and items can be lost or duplicated
  where an extras transporter meets a `mekanism:` transporter (L5).
- **How likely?** Crashes: low — 0 Mekanism stack traces in all live logs 2026-11-24 … 2026-12-01 (8 days, grep of
  `logs/*.log.gz`), versus 3 errors in 2 days before the `mekanism` pin, when ALL Mekanism BEs were on regions.
  Silent drift: UNKNOWN (no counter exists); per occurrence it is one tick's transfer (≤ a buffer's worth of energy or
  mB). Items: UNKNOWN; requires a transporter hand-off and the MAIN tick of the receiver in the same few µs.
- **Configuration-only mitigation options (owner decides; all are reversible runtime commands, backup first, owner's
  explicit "так" for the live change):**

| option | what | closes | MAIN cost (live est., basis) |
|---|---|---|---|
| A | `/nestworld pinmod mekanism_extras`, `mekanismgenerators`, `evolvedmekanism`, `compactmekanismmachines` | L1, L2, L5, L6 (and L7 partly) | +3.2 ms/tick now (10 633 region samples of these BEs' own ticks, §1.3, converted as samples / 136 824 × 41 ms = +7.8 % of MAIN); ≈ +2.0 ms with M1 (COST-001 removes ≈ 3 700 of them), ≈ +1.5 ms with COST-002 as well. Basis: equal per-sample cost on MAIN (HYPOTHESIS) |
| A′ | narrower: pin only add-on TRANSMITTER and acceptor-machine BE types (extras cables/tubes/pipes/conductors/transporters, extras/evolved/compact factories, tanks, machines) | L1, L2, L5 | ≈ +0.16 ms (≈ 520 samples) — but leaves L6 (multiblocks fed by MAIN networks) open; not a full fix |
| B | position pins of foreign ticking BEs adjacent to MAIN-ticked Mekanism BEs (SolarFlux panels first) — addon hook + existing `pinPositionToMain` | L3, most of L4 | only the adjacent panels' own ticks (UNKNOWN count; all SolarFlux = 9 524 region samples ≈ 2.9 ms is the upper bound — do NOT pin the whole `solarflux` namespace) |
| C | addon: `Transmitter.onNeighborTileChange` from a non-owner thread → detect on caller, apply on owner (`enqueueForBlockEntityDomain`) | rest of L4 | ≈ 0 (only real changes are routed) |

  Recommendation: A (after M1 is live, to pay for most of it) + B + C. If the owner prefers zero added MAIN load, the
  alternative is to accept the risk until M3 removes it structurally (M3 claims islands incl. add-on BEs; refused
  islands then need A anyway).

---------------------------------------------------------------------------------------------------------------------

## 6. What we do not know yet — and the cheapest experiment for each

| # | unknown | cheapest experiment |
|---|---|---|
| U1 | fraction F of Mekanism MAIN cost in islands that qualify for M3 (decides whether M3 is worth 3–4 weeks) | M2 offline island census on the 2026-11-30 world (read-only, 1–2 days) |
| U2 | how often L1–L3 actually corrupt amounts today | island clone, mixed fixture (extras + `mekanism:` transmitters, extras tank, SolarFlux panel), today's pin config vs. A; closed-loop totals + foreign-access sensor; 1 day |
| U3 | real MAIN cost of option A (cache effects; region samples may cost more or less on MAIN) | 3 alternating pairs on the WP3B rig: today's pins vs. + A, MAIN cpu ms/tick |
| U4 | how many SolarFlux / foreign ticking BEs sit next to Mekanism BEs (cost of option B) | census extension (neighbour types are already in `census-world-20261130.tsv`) |
| U5 | whether `mekanism_extras` and `mekanism:` transporters are in the same networks on live | census: connected components of transporters by type |
| U6 | do multiblocks straddle region border bands on live (parts on two threads today) | join census positions with `nestworld-regions-*.dat` bands |
| U7 | per-island job length vs. MAIN tick (does one `mekanism` domain thread keep up with the base, before M4) | after M3 v1 on the rig: `stats()` per handle (job ms, await ms) |
| U8 | frequency of player menus on Mekanism machines (CR-2 waits) | count `MekanismContainer` opens on live from logs/JFR (read-only) or on the rig with a bot |
| U9 | whether `PathfinderCache` races already occur (mixed transporters on two threads) | addon diagnostic: thread stamp on `PathfinderCache.getCache` callers on the island clone; 0.5 day |
| U10 | the cost on the live server of the (i) foreign callers (AE2/flux/powah) after M3 — they follow their callers and may start hitting CR-2 waits | rig pairs after M3 |

---------------------------------------------------------------------------------------------------------------------

## 7. M2 results — offline dependency-island census (2026-12-01)

Read-only on the cached copy of the owner's world `/dev/shm/wp3b/snapshot` (nothing written there), standalone
anvil/NBT reader, `nice 19`, CPUs 24-35. Tools `plan-001/tools/islands.py`, `adjuniq.py`, `solarnear.py`; output
`/root/perf1b-rig/mek-unpin/plan-001/m2/` (`islands.json` per island, `types.tsv` type counts per dimension,
`adjacent-unique.tsv` foreign BEs next to `mekanism:` BEs, `summary.txt`, `optionlists.txt`).

### 7.1 Method and its limits
- Nodes: every Mekanism-family BE (`mekanism`, `mekanismgenerators`, `mekanism_extras`, `evolvedmekanism`,
  `compactmekanismmachines`, `mekanismupgradesreborn`) of every dimension — 12 939 BEs.
- Edges (union-find), all CONSERVATIVE (an edge whenever a runtime connection is possible):
  - transmitter ↔ transmitter of the same kind (energy / fluid / chemical / item / heat; tiers and namespaces mixed),
    dropped only when the saved side `connectionN` = NONE (3);
  - transmitter ↔ any adjacent Mekanism BE (acceptor);
  - machine ↔ any adjacent Mekanism BE (ejector reach; side configs are NOT evaluated);
  - multiblock part ↔ adjacent part, and all parts with the same saved `inventoryID`;
  - bounding block → its `main`; all QE / teleporters / QIO of one type joined (frequencies are not resolved —
    there are none in this world).
- Foreign boundary edge: an exposed Mekanism BE (transmitter side not NONE, machine, port / valve / adapter /
  controller, bounding block — not plain casings or glass) adjacent to a non-Mekanism BE, counted per (Mekanism BE,
  side). The foreign BE is not merged into the island.
- Not decidable offline (so every such case counts as an edge): machine side configurations (which sides
  eject or accept, disabled sides), capabilities a foreign BE really exposes on that side, colour filters of
  transporters, redstone-disabled transmitters, frequency links, adjacency of two different multiblocks (merged).
  Islands are therefore upper bounds in size and edge count; a runtime census (claim rule of M3) can only split
  them further.
- Regions: every saved region tree (`data/nestworld-regions*.dat`, overworld / mining / nether) is a single
  `leaf` with bounds ±1 875 000 chunks and `pinned` = 0 — one region per dimension (autoSplit=false on live).
  So **no island crosses a region boundary today** (CONFIRMED by the files); with a future split this changes.
- Cost weight per BE (LIVE MAIN model, §1.2, total 3.31 ms of the 3.73 ms; foreign-caller (i) and global (e) cost is
  not attributable to blocks and is left out): network tick per transmitter kind spread over `mekanism:`
  transmitters of that kind; transmitter BE tick by kind from the JFR sub-buckets; machine work+ejector per
  BE type from the per-class samples (class → type id); comparator/packets/bookkeeping spread over `mekanism:`
  machines; frequency component over all `mekanism:` tile BEs; multiblock cost over `mekanism:` multiblock parts.
  Add-on BEs carry 0 MAIN cost (they tick on regions). Network ticks of add-on-only networks also run on MAIN but are
  charged to `mekanism:` transmitters — the per-island split is an ESTIMATE (STRONGLY INDICATED for the big
  islands, rough for multiblock-only islands).

### 7.2 Size distribution
- 121 islands, 12 939 BEs: jamd:mining 41 islands / 12 047 BEs / 2.41 ms; overworld 78 / 884 / 0.90 ms;
  jamd:end 1 / 6; the_end 1 / 2. Median island size 3; 44 singletons.
- Largest by BE count: 7 731 BEs (59.7 % of all; fission reactor + turbines + their tubes in mining; mostly
  `mekanismgenerators`, which tick on regions) = 6.0 % of the MAIN cost.
- Largest by MAIN cost: **612 BEs (mining main machine room: 411 transmitters, 141 machines, 60 bounding blocks) =
  43.8 % of the modelled MAIN cost (1.45 ms)**. Top 3 = 61.0 %, top 5 = 69.8 %.
- 26 islands span more than one chunk (max 5 chunks).

| island (by cost) | dim | BEs | MAIN ms (share) | foreign edges (by category) |
|---|---|---|---|---|
| #0 machine room | mining | 612 | 1.45 (43.8 %) | 111: AE2 88, MM 20, flux 3 |
| #1 | overworld | 405 (283 generators parts) | 0.30 (9.0 %) | 106: powah 49, AE2 45, flowline 3, … |
| #2 multiblocks only | mining | 2 066 | 0.27 (8.3 %) | 1: flux |
| #3 fission/turbine complex | mining | 7 731 | 0.20 (6.0 %) | 50: AE2 30, flux 18, NuclearCraft 2 |
| #4 | overworld | 106 | 0.09 (2.8 %) | 18: AE2 11, powah 6 |
| #5 tubes | mining | 86 | 0.08 (2.4 %) | 39: AE2 39 |

### 7.3 F — share of the MAIN cost by number of foreign edges

| foreign edges | islands | BEs | MAIN ms | share |
|---|---|---|---|---|
| 0 | 17 | 556 | 0.065 | **2.0 %** |
| 1–2 | 32 | 2 520 | 0.359 | 10.8 % |
| 3–5 | 32 | 370 | 0.140 | 4.2 % |
| 6–10 | 11 | 38 | 0.114 | 3.4 % |
| 11–50 | 26 | 8 292 | 0.885 | 26.8 % |
| > 50 | 3 | 1 163 | 1.746 | 52.8 % |

Cumulative: F(0) = 2.0 %, F(≤ 2) = 12.8 %, F(≤ 5) = 17.0 %, F(≤ 10) = 20.5 %, F(≤ 50) = 47.2 %. Islands with no
AE2 / fluxnetworks / powah / MM edge at all: 3.0 %; with no AE2 edge: 17.0 %. Foreign edges over all islands:
AE2 384, SolarFlux 145, powah 123, IF 92, extrahnn 92, fluxnetworks 82, cyclic 64, MM 62, flowline 34, others ≤ 13.

Consequences for the plan (labels: STRONGLY INDICATED, conservative census):
- **M3 alone (claim only islands with zero foreign edges) is worth ≈ 0.07 ms/tick on the owner's server — not worth
  3–4 weeks.** The value is behind the boundary: M5 with typed transfers for ≤ 10 edges reaches ≈ 0.68 ms (20.5 %);
  the machine room (#0, 44 %) needs its 88 AE2 edges handled.
- For #0 there are two shapes: (a) M5 typed transfers across 88 AE2 edges (≤ 1 tick later transfers, T-class
  difference), or (b) **one joint key for AE2 grid #1 and Mekanism island #0** (one actor executes both, no transfer
  needed, stock semantics between them). (b) is the vision's "island of dependencies" literally, but puts 1.45 ms on
  top of the AE2 grid #1 worker (23–29 ms/tick on the rig) — i.e. it grows the biggest actor. Owner decision; the
  census makes (b) look cheaper to build and (a) better for parallelism.
- **Funnel question for CR-1:** keyed domains would spread the work, but not evenly: the biggest Mekanism island is
  44 % of Mekanism's MAIN cost (1.45 ms), the next ones 9 % and 8 %. On this world Mekanism alone would not create a
  funnel (1.45 ms per tick is small); the funnel risk comes from joining #0 with AE2 grid #1 (option b above).
- Re-ordering of §3: M3 should be built together with M5 (or with the joint-key option), not before it. If the owner
  does not want either, the Mekanism unpin line stops at M0 + M1 and the next MAIN item should be chosen elsewhere.

### 7.4 Concrete type lists for the live-risk options (this world, all dimensions)

**A′ — add-on transmitters (7 types, 430 BEs):** `mekanism_extras:supreme_universal_cable` 152,
`mekanism_extras:supreme_pressurized_tube` 100, `mekanism_extras:cosmic_mechanical_pipe` 56,
`mekanism_extras:supreme_mechanical_pipe` 50, `mekanism_extras:cosmic_universal_cable` 44,
`mekanism_extras:supreme_logistical_transporter` 25, `mekanism_extras:absolute_mechanical_pipe` 3.
Add-on machines / tanks / factories (15 types, 28 BEs): `evolvedmekanism:ultimate_alloying_factory` 5,
`mekanism_extras:supreme_smelting_factory` 4, `absolute_enriching_factory` 3, `absolute_purifying_factory` 2,
`absolute_crushing_factory` 2, `absolute_smelting_factory` 2, `supreme_alloying_factory` 2, `absolute_fluid_tank` 1,
`absolute_chemical_tank` 1, `supreme_crushing_factory` 1, `cosmic_combining_factory` 1, `cosmic_infusing_factory` 1
(all `mekanism_extras:`), `evolvedmekanism:chemixer` 1, `compactmekanismmachines:compact_fission_reactor` 1,
`compactmekanismmachines:compressed_wind_generator_x2048` 1.

**A (full namespaces) additionally covers the add-on multiblock parts (26 types, 9 663 BEs):**
`mekanismgenerators:` fission_fuel_assembly 3 944, reactor_glass 2 792, fission_reactor_casing 1 098, turbine_casing
417, turbine_vent 345, control_rod_assembly 282, saturating_condenser 216, fission_reactor_port 16, turbine_rotor 14,
electromagnetic_coil 9, turbine_valve 3, fission_reactor_logic_adapter 2, rotational_complex 1; `mekanism_extras:`
lead_coated_glass 212, naquadah_reactor_casing 108, reinforced_induction_casing 53, naquadah_reactor_port 6,
naquadah_reactor_logic_adapter 2, reinforced_induction_port 2, lead_coated_laser_focus_matrix 1,
naquadah_reactor_controller 1, absolute_induction_cell 1, absolute_induction_provider 1; `evolvedmekanism:` apt_casing
104, supercharging_element_mk2 25, apt_port 8. These are the BEs behind the +3.2 ms of option A (§5.3).

**B — correction to §5.2 L3/L4 found by the census:** all 144 SolarFlux panels on this world (`solarflux:solar_panel`,
jamd:mining) sit next to **`mekanism_extras:supreme_universal_cable`** (island #116: 146 extras cables, 145 panel
edges, 1 flux point = a solar farm feeding a flux network), not next to `mekanism:` transmitters. The region-thread
`refreshConnections` samples of §1.3 (b3) are therefore extras cables reacting on their own (region) thread — the
transmitter object is same-thread; what stays cross-thread is that cable network's buffer and merge, ticked on MAIN.
Consequence for the options: with A (extras pinned) every one of the 144 panels becomes a region-thread writer into a
MAIN-ticked BE, so B would have to pin all 144 panels = essentially all of SolarFlux's region load (9 524 samples ≈
2.9 ms/tick). Without A the panels already write into a MAIN-ticked network buffer (L3 stands, as an extras network).
The cheapest correct fix for this farm is structural (its cable network ticked by the panels' region thread = an M3
island run on the region, or a joint key), not a pin. Owner decision.
Foreign BEs adjacent to `mekanism:` (MAIN-pinned) transmitters, unique positions (`adjacent-unique.tsv`):
`industrialforegoing:fluid_extractor` 64 (overworld), `cyclic:placer` 64, `ae2:cable_bus` 43 + 37, `extrahnn:ultimate_sim_chamber_v4`
32, `powah:energy_cable` 31, `crazyae2addons:research_unit_frame` 22, `industrialforegoing:laser_drill` 20 (mining),
`powah:energizing_rod` 16, `extrahnn:ultimate_loot_fabricator_v4` 12, `sanguine_networks:vsacrificer_be` 12,
`fluxnetworks:flux_point` 11 + 7, `ae2:sky_tank` 8, `morethermalevaporation:ultimate_thermal_evaporation_block` 8,
`crazyae2addons:recipe_fabricator` 7, `rftoolsutility:crafter3` 6, MM ports 7, others ≤ 4. Of these, the ones not
pinned that tick on a region and may call into the cable (IF fluid extractors and laser drills, cyclic placers,
extrahnn chambers, sanguine sacrificers, rftools crafters) are the candidates for B-style position pins: ≈ 213
positions; their cost on MAIN is UNKNOWN (not attributed per position) — measure before choosing.

**C — neighbour-callback routing:** applies to every transmitter next to a foreign ticking BE above (and to the 146
extras cables of the solar farm if they are pinned under A).

### 7.5 Open items the census cannot close
U5 (mixed `mekanism_extras` + `mekanism:` transporters in one network): island #0 and others contain both namespaces
(island #0: 532 `mekanism:` + 79 `mekanism_extras:` BEs), but whether two transporters of different namespaces are
adjacent with compatible colours needs a per-network pass (cheap extension of `islands.py`). Runtime side
configurations may split #0; a runtime census from the M3 claim code is the only exact answer.

## 8. Owner decisions needed

1. **M0 (live risk):** which mitigation — A (+≈ 3.2 ms now / ≈ 1.5 ms after M1+COST-002), A′, B, C, or accept until M3.
   Recommendation: deploy M1 first, then A + B + C.
2. **M1:** enable `frequencyTickFast` on LIVE (addon 0.2.0 replaces 0.1.1; backup; 0 players or announced).
3. **M3 shape (after M2, §7.3):** M3 alone is worth ≈ 0.07 ms; build it only together with M5 (typed transfers) or with a joint AE2+Mekanism key for the machine room — or stop the Mekanism line at M0 + M1.
4. **Ordering differences of M3** (T1 comparator/active-state ≤ 1 tick until CR-3, T2 neighbour callback ≤ 1 tick, T3
   click latency): accept / reject.
5. **CR-1 keyed domains:** build once for AE2 + Mekanism (recommended), internal-first.
6. **M5 / CR-4:** boundary transfers land ≤ 1 tick later than stock — accept / reject (same class as AE2 T1/T3).
