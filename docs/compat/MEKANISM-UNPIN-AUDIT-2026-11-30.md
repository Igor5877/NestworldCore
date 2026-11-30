# MEKANISM-UNPIN-001 — audit + first-step plan (2026-11-30)

Scope: can the `mekanism` mod pin on LIVE (`world/data/nestworld-pinned-mods.txt`) be removed or narrowed so Mekanism
block entities tick on region threads, under GAMEPLAY_EQUIVALENCE (dup 0 / loss 0, no skipped/deferred work)?
Mekanism 10.4.16.80, jar sha256 `3b0d191f…` (= the jar the addon `nestworld-compat-mekanism` 0.1.1 gates on).
Nothing here was deployed or changed on LIVE. Working files: `/root/perf1b-rig/mek-unpin/` (tools, census, profile cuts).

**Verdict (short).** A naive first step ("single-block machines tick on their region") is unsafe for ~92 % of the
machines in the production world, because almost every machine is an acceptor of a Mekanism transmitter network
(79 %) or touches an AE2 block on MAIN (13 %). The Mekanism transmitter network ticks on MAIN, and it writes into the
machines' tanks. That cross-thread write is the race that auto-pinned `mekanism` on 2026-11-23. The subset that is
safe now (machines with no coupling) is 1–23 of 275 machines. That is worth about 0.1–0.3 % of MAIN (an estimate),
which is not worth a release. Following the task rule ("stop after task 2 if unsafe"), **no unpin code was written**.
Two alternatives that do take MAIN load off are in §6. One of them needs a generic Core primitive (owner decision).

## 1. Why `mekanism` is pinned (CONFIRMED)

- LIVE log `logs/2026-11-23-4.log.gz` at 23Nov2026 23:38:50.313:
  `AUTO-PINNED mod mekanism to the main thread after 3 errors attributed to its code via caught-elsewhere stack traces`.
  `nestworld-pin-reasons.txt`: `mod:mekanism|caught-elsewhere (cross-thread callback, not own tick)|3|20|java.lang.IllegalStateException|Can't modify the empty stack.|…ChemicalStack.setAmount(ChemicalStack.java:150)`.
- All three errors have the same stack. They are on `Server thread` (MAIN), in `TransmitterNetworkRegistry.onTick`
  (ServerTickEvent END) → `BoxedChemicalNetwork.onUpdate:276` → `tickEmit:261` → `EmitUtils.sendToAcceptors` →
  `ChemicalHandlerTarget.acceptAmount` → `ProxyChemicalHandler.insertChemical` → `BasicChemicalTank.insert:109` →
  `ChemicalStack.grow` → ISE. Logs: `2026-11-23-1.log.gz` (line ~42441), `2026-11-23-4.log.gz` 03:01:35 and 05:01:10.
  Each one skipped a tick (tick-loop catch-and-continue). 03:01:35 also wrote crash report a6deb44f.
- Mechanism (STRONGLY INDICATED by code and the stack): `BasicChemicalTank.insert` checks `stored.isEmpty()`, then
  calls `stored.grow(n)`. Between the two, another thread set `stored` to `EMPTY`. That other thread is the acceptor
  machine's own tick on a region thread (machines were unpinned until 23.11). The ISE is only the visible case. The
  same read-modify-write interleaving without an empty stack silently loses or duplicates chemical (no exception).
- Supporting data from the world copy (`world-20261130/world/data/nestworld-autopin-error-counts.txt`): own-tick
  errors on region threads before the pin. `mekanism:isotopic_centrifuge=15`, `mekanism:solar_neutron_activator=4`,
  `mekanism:chemical_infuser=3`, `mekanism:ultimate_pressurized_tube=1`, `mekanism_extras:supreme_pressurized_tube=1`.
  These are the chemical-network machines in the base.
- Earlier history (memory/docs): the test rig had `mekanism` pinned for PathfinderCache and FrequencyManager races
  (docs/RACE_CLASSIFICATION.md). MEKANISM-REGISTRY-RACE-001 (NetworkAcceptorCache / TransmitterNetworkRegistry
  publication) is fixed by addon 0.1.1 (M-A). M-A was scoped explicitly as "not global Mekanism thread-safety".

## 2. What Mekanism costs on MAIN (measured, LIVE, 2026-11-30 19:29–19:49, one player at the base)

Source: `/root/perf1-evidence/live-20261130-player/long.txt` (`jfr print` ExecutionSample). Cuts:
`/root/perf1b-rig/mek-unpin/live-mek-profile.txt`, `live-mek-categories.txt` (tools `tools/mekprof.py`, `tools/mekcat.py`).
MAIN = `Server thread`, 136 824 samples. Any Mekanism frame on the stack: **8.98 % of MAIN**.

| bucket (MAIN) | % of MAIN | moves off MAIN if BEs are unpinned? |
|---|---|---|
| `TransmitterNetworkRegistry.onTick` (network tick, ServerTickEvent) | 2.06 | **no** — not a BE tick |
| TileEntityMekanism tick: machine `onUpdateServer` + other | 1.49 | only for uncoupled machines |
| TileEntityMekanism tick: `TileComponentEjector` (auto-eject into neighbours) | 1.43 | only if neighbour on same thread |
| TileEntityMekanism tick: `TileComponentFrequency.tickServer` loop only (`updateFrequency` 1 sample) | 0.96 | yes per BE, but see §6 P1 (cheaper) |
| TileEntityMekanism tick: comparator / radiation scale / `persists` / LastEnergyTracker | 0.75 | per BE |
| TileEntityMekanism tick: multiblock (structure, master tick) | 0.29 | no (shared structure) |
| `TileEntityTransmitter.tickServer` (pull from acceptors, transporters) | 0.82 | no (network buffer) |
| other Mekanism code called by other mods/events (caps from AE2 etc., radiation LivingTick) | 1.19 | follows the caller |

Rough scale: live MAIN is ~50–58 ms/tick with the player, so 1 % of MAIN ≈ 0.5 ms/tick (estimate).

**Mekanism-family code already runs on region threads on LIVE (CONFIRMED by the same JFR,
`live-mek-on-region-threads.txt`).** Only the `mekanism` namespace is pinned. `mekanismgenerators`,
`mekanism_extras`, `evolvedmekanism` and `compactmekanismmachines` are not. On `NestWorld-Region-0-mining`
(35 216 samples), Mekanism frames make up ~33 % of the thread. `TileComponentFrequency.tickServer` alone is 6 492
samples (18 % of the thread), mostly fission-reactor parts. There are also `TileEntityTransmitter.tickServer` and
`BlockTransmitter.onNeighborChange` (mekanism_extras supreme/cosmic transmitters) and `TileEntityMultiblock`.

## 3. World census (STRONGLY INDICATED — world file, not a runtime ticking set)

Tool `tools/becensus.py` reads the anvil region files of `/root/perf1b-rig/world-20261130/world` (overworld,
jamd:mining, nether, end). Output: `census-world-20261130.tsv` (12 933 Mekanism-family BEs, with their 6 neighbour BEs).

- Multiblock parts make up most of the count. mining has fission_fuel_assembly 3 892, reactor_glass 2 673,
  structural_glass 1 292, fission casing 1 005, turbine casing/vent 762, pressure_disperser 224, and more.
- Transmitters: pressurized tubes 440, universal cables 191, mechanical pipes 166, conductors 9,
  ultimate_logistical_transporter 76, plus mekanism_extras supreme/cosmic ≈ 400 (these are UNPINNED on live).
- Machines/factories/tanks: 275. Their neighbour coupling:

| neighbour of the machine | machines | consequence |
|---|---|---|
| a Mekanism-family transmitter | 216 (79 %) | acceptor of a network ticked on MAIN → must share MAIN |
| an AE2-family BE (pinned → MAIN) | 36 (13 %) | AE2 host on MAIN reaches it → must share MAIN |
| other mods only (powah 43 sides, fluxnetworks 36, flowline (type-pinned) 21, mm 8, …) | 22 (8 %) | fluxnetworks pushes from MAIN (ServerTickEvent); powah cables tick on region threads |
| no BE neighbour | 1 | safe now |

## 4. Bytecode audit (Mekanism 10.4.16.80, `javap -p -c`, dumps in `/root/perf1b-rig/mek-unpin/jars/*.txt`)

What one `TileEntityMekanism.tickServer(Level,BlockPos,BlockState,TileEntityMekanism)` runs, in order:
`TileComponentFrequency.tickServer` → `TileComponentUpgrade.tickServer` (if upgrades) →
`TileComponentChunkLoader.tickServer` (if IChunkLoader) → `Level.setBlockAndUpdate` (active-state change,
`Attribute.setActive`) → `onUpdateServer` (the machine) → `updateRadiationScale` → heat capacitors →
`LastEnergyTracker.received` → comparator (`getRedstoneLevel`, `notifyComparatorChange`).

| # | shared state / outside access | evidence | class (RACE_CLASSIFICATION) | mechanism that covers it |
|---|---|---|---|---|
| A | Transmitter network (`DynamicNetwork`, e.g. `BoxedChemicalNetwork.chemicalTank`) is ticked on MAIN by `TransmitterNetworkRegistry.onTick` and pushes into acceptor tanks/energy/fluid through the acceptors' capability proxies | LIVE stack (§1); `EmitUtils.sendToAcceptors` → `ProxyChemicalHandler.insertChemical` | C6 cross-BE / multi-chunk shared object, read-modify-write on the acceptor tank (C4-like) | **none in Core**. Today: MAIN pin. Options: keep acceptors on MAIN (position pin), or run the network on the acceptors' region (§6 P2) |
| B | Transmitter BE tick writes the network buffer: `BoxedPressurizedTube.pullFromAcceptors` → `takeChemical` → `getTransmitterNetwork().chemicalTank…insert` (same for pipes/cables) while MAIN drains it in A | `BoxedPressurizedTube` bytecode (`takeChemical`, field `BoxedChemicalNetwork.chemicalTank`) | C6 | MAIN (transmitters must tick on the thread that ticks their network) |
| C | Machine auto-eject: `TileComponentEjector.eject` / `CableUtils.emit` call neighbour BEs' capabilities (inserts into a neighbour transmitter = network buffer B; into a neighbour machine = its tanks) | JFR 1.43 % MAIN under `TileComponentEjector`; bytecode `TileComponentEjector.eject` → `WorldUtils.getTileEntity`/capabilities | C5 neighbour write | same thread as all neighbours: position pin (CORE-PINZONE-001) or group |
| D | SECURITY frequency: every machine with `hasSecurity()` tracks `FrequencyType.SECURITY`. `TileComponentFrequency.updateFrequency` → `FrequencyManager.validateAndUpdate` does `frequencies.computeIfAbsent` on a global `LinkedHashMap`, iterated by `FrequencyManager.tick` (MAIN, CommonWorldTickHandler) | `TileEntityMekanism.<init>` @463–487, `TileComponentSecurity` → `track(SECURITY…)`, `FrequencyManager.validateAndUpdate` | C2 (read-mostly; insert when absent) + C4 with tickSelf iteration | addon mixin (monitor on the manager map, same pattern as M-A) — not written |
| E | Teleporter / Quantum Entangloporter / QIO frequencies (`FrequencyManager`, QIO item storage, entity teleport) | `grep` of `TileComponentFrequency` users: `TileEntityTeleporter`, `TileEntityQuantumEntangloporter`, `TileEntityQIOComponent` | C4 global | **MUST STAY ON MAIN** |
| F | Multiblocks: every part runs `Structure.tick` (structure recheck across positions/chunks). The master runs `MultiblockData.tick`. `MultiblockManager.handleDirtyMultiblock` writes the manager `caches` HashMap; static `managers` set | `TileEntityMultiblock.onUpdateServer` bytecode; `MultiblockManager` fields | C6 (structure spans chunks) + C4 global caches | **MUST STAY ON MAIN** (Core `BlockEntityGroups` could later keep one structure on one thread, but the manager caches are global) |
| G | Recipe input caches: `AbstractInputRecipeCache.initCacheIfNeeded` sets `initialized=true` **before** `initCache` fills plain `HashMap`s (`BaseInputCache.inputCache`). `clear()` runs on reload | bytecode `AbstractInputRecipeCache.initCacheIfNeeded`, `BaseInputCache` | C2 lazy init (a second thread can see an empty cache → no recipe found for one lookup = visible difference) | addon mixin (synchronized init) — not written. Already exposed on LIVE through unpinned mekanism_extras/evolved factories that use Mekanism recipe types (HYPOTHESIS: not observed) |
| H | Logistical transporters: `TransporterManager.flowingStacks` (production coremod, C1 fixed), `PathfinderCache` (fixed only in `mod_compound_races.js`, which is **not registered in production**) | `META-INF/coremods.json`; docs/MOD_COMPATIBILITY_FIXES.md | C1 / C2 | **MUST STAY ON MAIN** (with the network anyway) |
| I | Chunk-loader (anchor upgrade): `TileComponentChunkLoader.tickServer` registers/releases forced-chunk tickets | `TileEntityMekanism.tickServer` @32–37 | C4 global (ticket manager) | **MUST STAY ON MAIN** (type or instance) |
| J | Radiation: `IRadiationManager.INSTANCE` global. Machines read radiation scale; `blockRemoved` → `dumpRadiation`. `RadiationManager.onLivingTick` already runs on region threads on LIVE (JFR) | `TileEntityMekanism.blockRemoved`, JFR | C4 global | already exposed; out of scope for machines |
| K | World writes from the tick: `setBlockAndUpdate` (active state), `notifyComparatorChange`, `notifyLoadedNeighborsOfTileChange`, `sendUpdatePacket` | `TileEntityMekanism.tickServer`, `TileComponentFrequency.tickServer` @87 | generic neighbour updates | Core generic rules (border band / interior), same as any unpinned mod |
| L | Network registry publication (`NetworkAcceptorCache`, `networksToChange`) | MEKANISM-REGISTRY-RACE-001 | C4 | addon 0.1.1 M-A (shipped) |
| M | Player GUI (`MekanismContainer` sync, slot clicks) mutates the BE from MAIN while the BE ticks on a region | — | generic Core question (applies to every unpinned mod) | not Mekanism-specific; UNKNOWN |

### Per-category result

| category (types) | world count (mining+overworld) | verdict | why |
|---|---|---|---|
| Single-block machines (infuser, SNA, centrifuge, oxidizer, dissolution, separator, rotary, PRC, crystallizer, washer, metallurgic infuser, nucleosynthesizer, heaters, compressors) | ≈ 230 | **MUST STAY ON MAIN while coupled** (A, C). **SAFE WITH** D+G mixins + a per-instance coupling guard only when uncoupled (≈ 1–23 instances) | 79 % are network acceptors; 13 % touch AE2 |
| Factories (basic…ultimate, extras/evolved) | ≈ 40 | same as machines | ejector + network/AE2 neighbours |
| Tanks & bins & energy cubes | ≈ 6 | same as machines (tank `onUpdateServer` fills/drains slots and ejects; bin ejects down) | A, C |
| Transmitters (cables, pipes, tubes, transporters, conductors) | ≈ 880 (+ ≈ 400 mekanism_extras, unpinned) | **MUST STAY ON MAIN** | B, H |
| Network tick (`TransmitterNetworkRegistry`) | — | MAIN by construction (event handler) | 2.06 % of MAIN cannot move by unpinning |
| Multiblocks (structural glass, dynamic tank, evaporation, boiler, induction, SPS, pressure disperser, bounding blocks) | ≈ 1 700 `mekanism:` parts | **MUST STAY ON MAIN** | F |
| QIO, teleporter, quantum entangloporter | 0 in census | **MUST STAY ON MAIN** | E |
| Chunk-loader upgrade / anchor | — | **MUST STAY ON MAIN** | I |
| Security-only machines (any machine with an owner) | — | SAFE WITH addon mixin for D | D |

## 5. Existing exposure on LIVE today (not caused by this task, found while auditing)

- `mekanism_extras` transmitters (supreme/cosmic cables, tubes, pipes, transporters: ≈ 400 in the world) tick on
  region threads (JFR: `TileEntityTransmitter.tickServer` and `BlockTransmitter.onNeighborChange` on
  `NestWorld-Region-0-mining`). They join the same `DynamicNetwork`s as the pinned `mekanism:` transmitters, which are
  ticked on MAIN. This is race B. STRONGLY INDICATED by code; one recorded own-tick error
  (`mekanism_extras:supreme_pressurized_tube=1`). No Mekanism errors in LIVE logs after 2026-11-23 (grep of
  `logs/*.log.gz`): low frequency, not zero risk.
- `mekanismgenerators` multiblocks (fission/turbine, ~9 000 BEs) tick on region threads and use the global
  `MultiblockManager` statics (F) and the recipe/radiation globals. HYPOTHESIS: no errors observed.
- Owner decision, not done: either accept this, or add type pins for the `mekanism_extras` transmitter types
  (more MAIN load), or fix it properly with P2.

## 6. Plan

### 6.0 The "smallest first step" from the task — evaluated, NOT implemented

Design: data (pinModExceptions for single-block machine types), plus addon position pins (CORE-PINZONE-001) for
every instance that touches a transmitter, an AE2/pinned BE, a flux point, or any BE outside its region. Plus mixins
D and G. Behind `-Dnestworld.compatMekanism.unpinMachines=false`.

- Gain: at most the uncoupled 8 % of machines → about 0.1–0.3 % of MAIN (estimate, assumes equal cost per machine).
  ≈ 0.1 ms/tick.
- Residual risk: the position pin takes effect at the next BE dispatch. When a player places a cable next to an
  uncoupled machine, the network can emit into it on MAIN within the same tick, while it ticks on the region (a
  one-tick window). The AE2 position-pin approach has the same window.
- Conclusion: unsafe for 92 % of machines, no gain for the rest. Stopped here as the task instructs.

### 6.1 P1 — MEK-COST-001 (no unpin; cheaper same work on whatever thread; addon mixin) — recommended next

`TileComponentFrequency.tickServer` costs 0.96 % of MAIN and 18 % of the mining region thread, almost all of it in
the loop itself (`updateFrequency` was sampled once). `supportedFrequencies` is a `LinkedHashMap` that is empty for
every BE without security/teleporter/QIO (all multiblock parts). Fast path:
`if (supportedFrequencies.isEmpty() && !needsNotify && !needsSave) return;`. Equivalence: with an empty map the loop
body never runs, and the two flag branches are tested explicitly, so the writes are identical.
- Expected (HYPOTHESIS until A/B): up to ~0.5 ms/tick of MAIN and up to ~3 ms/tick of the mining region thread.
- Proof obligations: equivalence by construction plus a verify counter (fast-path hits; on a sample of 1/64 calls,
  run the original loop and assert it did nothing: mismatch = 0). Performance: ≥ 3 alternating off/on pairs on the
  production-like world, MAIN ms/tick (`nestworld mspt`) + JFR share of `TileComponentFrequency`.
  Negative control: flag off shows the share again.
- Other candidates of the same kind to measure first: `LastEnergyTracker.received` (0.11 % MAIN, 994 samples on
  mining), `notifyComparatorChange` / `getRedstoneLevel` (0.32 %), `CapabilityCache.isCapabilityDisabled` (0.2 %).

### 6.2 P2 — MEK-NETWORK-DOMAIN-001 (the real unpin; needs a generic Core primitive → owner decision)

Idea: a Mekanism network and everything it touches form one execution group: all transmitters + all acceptor
positions + the network object. If the whole group resolves to one region R (all members interior, none
type/position-pinned, no MAIN-domain neighbour such as AE2/flux), then:
1. the transmitters and acceptor machines tick on R (type exceptions + `BlockEntityGroups` membership);
2. the network's `onUpdate` runs on R's thread once per tick, instead of in `TransmitterNetworkRegistry.onTick`
   on MAIN. The addon mixin skips it on MAIN only when R accepted it for this tick (exactly once — never skipped,
   never doubled);
3. any topology change (merge/split, acceptor change, a member leaving the region, split/merge of regions) demotes
   the group to MAIN before the next tick (fail-closed), on the same transition path as the AE2 grid domain.

Core part (generic, not Mekanism-specific; NOT edited here): "run an owner-supplied per-tick task on the thread of
the domain that owns BE group G, exactly once per game tick, at a fixed point after G's BE phase; MAIN when the group
has no single region domain". This is close to the AE2 grid-domain/ExecutionDomainPrimitive work. The owner should
decide whether to generalise that or build it separately.
- Ceiling (estimate): network tick 2.06 + transmitters 0.82 + machines 1.49 + ejector 1.43 + bookkeeping 0.75
  ≈ 6.5 % of MAIN (≈ 3.3 ms/tick) for groups that fit in one region. Any group that touches AE2 (13 % of machines)
  stays on MAIN.
- Proof obligations: (a) `concurrentForeignAccess = 0`: the addon stamps the ticking thread on each
  TileEntityMekanism/transmitter during its tick and counts capability-proxy entries
  (`Proxy{Chemical,Fluid,StrictEnergy,Item}Handler`, whose `sidedHandler` is the tile) from another thread while
  stamped; (b) conservation: extend `nestworld-mek-churn` with a closed loop (creative source → network → machines
  → sink) and per-tick totals: produced = consumed + stored + in-transit, dup 0 / loss 0 over ≥ 30 min with churn
  (cable place/break, region split/merge); (c) `networkUpdates` per network per tick = exactly 1 (no skip, no
  double); (d) 0 exceptions, 0 CME, 0 auto-pin events. Negative control: the same fixture with the group guard
  disabled (machines unpinned, network on MAIN) must show (a) > 0 and reproduce the 23.11 ISE or a conservation
  mismatch (the 23.11 stack is the target signature).

### 6.3 Decisions needed from the owner
1. P1 (MEK-COST-001, addon only, equivalence-by-construction): go / no-go.
2. P2: approve a generic Core primitive "per-tick task on a BE group's domain" (or reuse of the AE2 grid domain
   work)? Without it Mekanism cannot leave MAIN safely beyond ~0.3 % of MAIN.
3. Existing exposure §5 (mekanism_extras transmitters and generators multiblocks on region threads): accept,
   type-pin, or wait for P2.
