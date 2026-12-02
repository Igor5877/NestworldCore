# CORE-CROSS-DOMAIN-CENSUS-001: cross-domain block-entity census

Status: implemented behind `-Dnestworld.crossDomainCensus=true` (default OFF), branch `core/cross-domain-census`.
Diagnostic only: it never changes pins, routing, ticking or any game state.

## 1. The problem class

Three findings this week have the same shape: **code running in one execution context reaches a block entity
(BE) whose ticking context is a different one and changes it, while the owner may run at the same instant.**

| case | caller (context) | target (context) | ground truth |
|---|---|---|---|
| Mekanism | `mekanism_extras` / generators / evolved / compact machines and SolarFlux panels (region threads) | MAIN-ticked Mekanism networks and pinned `mekanism:` tiles | MEKANISM-UNPIN-PLAN.md §5 L1–L7, MEK-FOREIGN-THREAD-001.md (~100 true overlaps / 3 min, 1.1 M foreign capability calls / 180 s) |
| AE2 | unpinned `packagedexcrafting` / `packagedavaritia` / `packageddraconic` / `packagedex*` crafters (region) | AE2 network, MAIN-pinned (`ae2` pinned) | AE2-UNPIN-PLAN.md §12 (5 669 entries during the MAIN grid phase, 2 221 true overlaps / 30 min) |
| example mod | `nwexample:anti_bin` on region A reaching a far bin through a static registry | `nwexample:anti_bin` on region B | MODAPI-AUTHOR-KIT-001 (660 concurrent writes on Core, 0 on stock Forge; the right way 0/0) |

## 2. Execution contexts (what "the same context" means)

Caller context = the current thread:

| caller | how recognised |
|---|---|
| `MAIN` | thread "Server thread"; `MAIN(service)` while MAIN runs a domain's `callMain` |
| `REGION` / `REGION(free)` | `RegionThread` (region id recorded; `free` = the region is free-running at that instant) |
| `DOMAIN(<name>)` / `KEYED` | `NestWorld-Domain-<name>` / `NestWorld-Keyed-<n>` threads |
| `OTHER(<thread>)` | anything else (worldgen workers, IO, Netty, ...) |

Caller identity = the BE whose ticker runs on this thread right now (set around the ticker call in
`LevelChunk.BoundTickingBlockEntity.tick`, which every BE tick on every thread passes through, including domain-handed
tickers), else `-` (entity tick, scheduled/random tick, event handler, packet handler). For every pair the first 16
events and then every 1 024th are stack-sampled; the first frame outside Minecraft / Forge / NestWorld / JDK and outside
the target BE's own class hierarchy is recorded as an "origin" (≤ 6 per pair). That is how a `-` caller (e.g. AE2's
grid tick, an event handler) is attributed to mod code without a stack walk per event.

Target context = the one Core decision that says who ticks a BE (`runBlockEntityPhase` + `keepOnMain`), evaluated for
the target's position and type:

| target | rule (same code Core uses) |
|---|---|
| `DOMAIN(<name>)` / `KEYED` | claimed by an execution domain (published claim snapshot) |
| `MAIN(pinned)` | `blockEntityTypePolicy` = PINNED (type pin or pinned namespace) |
| `MAIN(position-pin)` | position pin (CORE-PINZONE-001) |
| `MAIN(border-band)` | not pinned, inside a grid region but within `BORDER_BAND_CHUNKS` of its edge |
| `MAIN(no-region)` | not covered by any region |
| `MAIN(unsharded-dimension)` | the dimension is not region-managed |
| `REGION` / `REGION(free)` | interior of a region (or cascade-safe: its grid region); `REGION(other…)` when the caller is a different region |

Same context (not counted): MAIN → any `MAIN(*)`; region R → region R; domain D → domain D; keyed → keyed; a BE
touching itself. Everything else is a **cross-domain event**.

## 3. What is counted

(a) **lookup** — `Level.getBlockEntity` returned a BE of another context (both the region path through
`RegionChunkView` and the MAIN/lease path). Capability calls start from such a lookup in practice, so the lookup is
the portable "about to call into" signal; `-Dnestworld.crossDomainCensus.lookups=false` drops this (hot) half.

(b) **mutation** — `Level.blockEntityChanged(pos)`, which every `BlockEntity.setChanged()` reaches (and AE2-style
direct callers), from a thread that is not the target's context.

(c) **sampled true overlap** — the first 512 BEs that receive a cross-context mutation are "watched":
- *write-during-owner-tick*: a cross-context write (or *lookup-during-owner-tick*: a lookup) while the target's own
  ticker is executing on another thread at that instant — simultaneous by construction (CONFIRMED overlap);
- *near-concurrent writes*: two writes of the same watched BE from two different threads less than 100 µs apart
  (`nearMicros`) — the owner-side write is seen too; STRONGLY INDICATED overlap (proximity, not a proof of a shared
  critical section).

Aggregation per pair `caller [caller ctx] -> target type [target ctx]`: writes, lookups, three overlap counters,
region ids seen, first 12 positions, sampled origins, and an actionable candidate line.

## 4. False positives and blind spots

False positives / benign classes (reported, the reader must judge):
- **Read-only lookups** (comparators, pipes probing neighbours, renderers' sync code): lookups are counted separately
  from writes; a pair with lookups only is a read, which Core already protects across regions (RegionChunkView: same-
  region direct read, ghost snapshot, foreign read under `tryReadLock` with 2 ms timeout and stale fallback).
- **MAIN writes into a region-owned BE from packet handlers / player interaction** (container clicks, block use):
  Core runs these on MAIN by default (#31.4 routing of item-on-block / entity interaction is opt-in per flag;
  PLAYER-TICK-MENU-SPLIT keeps menus on MAIN). For a *lockstep* region these writes happen outside its round
  (serialised); for a *free-running* region they are genuinely concurrent but rare (one per click). The census labels
  the target `REGION` vs `REGION(free)` so the two are separable.
- **Border band**: a BE within 2 chunks of a region edge ticks on MAIN while its neighbour 1 block away ticks on the
  region; pipes / hoppers across that line show as REGION -> MAIN(border-band) or MAIN -> REGION pairs. Whether it is
  concurrent depends on free-running (same as above).
- **Worldgen / chunk-load threads** calling setChanged during structure placement show as `OTHER(Worker-Main)`.
- **Domain lease jobs** writing MAIN-owned BEs while MAIN waits at the level barrier are serialised (reported as
  `DOMAIN(...) -> MAIN(*)`).

Blind spots (not seen at all):
- **Mutation without setChanged** (a capability insert into a handler that does not call setChanged, writes to
  network/shared objects that are not BEs: AE2 `NetworkStorage`, Mekanism network buffers, static registries). Only
  the BE whose `setChanged` eventually fires is seen; when the shared object is not a BE (AE2 grid, Mekanism network)
  the census sees its side effects (drive/cell host, transmitter, chest) or nothing.
- **Lookups that do not go through `Level.getBlockEntity`** (cached BE references — exactly the antipattern; chunk
  maps read directly; `LevelChunk.getBlockEntity`). A cached reference is seen only at its setChanged.
- Overlap is sampled on ≤ 512 BEs, and *write-during-owner-tick* needs the target to have a ticker; a MAIN subsystem
  phase that is not a BE tick (AE2 grid tick in a ServerTickEvent) is only visible through near-concurrent writes.
- The caller of a `-` event is known only through the origin sample.

## 5. Implementation and cost

Files: `src/main/java/net/nestworld/region/CrossDomainCensus.java`; hooks in `Level.java.patch`
(getBlockEntity both paths, blockEntityChanged) and `LevelChunk.java.patch` (BoundTickingBlockEntity.tick);
`ExecutionDomains.censusClaimOf`, `NestworldDimensionRegion.gridRegionFor`; lifecycle in `NestworldRegionSystem`;
command `/nestworld crossdomain [top <n> | overlaps | reset]`; report section `report.nestworld.crossdomain`
(InspectorSections — the modapi report facade is on the unmerged `core/modapi-facades` branch); report file
`logs/nestworld-crossdomain.txt` (top 50 by writes, top 20 by overlap, full TSV) rewritten every 60 s and at stop by the
DiagReporter thread. Nothing is logged on tick threads.

OFF: each hook is `if (CrossDomainCensus.ENABLED|LOOKUPS) ...` on a `static final` false — folded by the JIT to the
original call (K1-HOTPATH-COST lesson); the state holder class `S` is never initialised.

Bounded memory: ≤ 2 048 pairs (`maxPairs`, then an overflow counter), 12 positions + 6 origins per pair, 512 watched
BEs (removed ones dropped every report period), one frame per thread, one type-id string per BE type.

## 6. Validation (2026-12-02)

Evidence: `/root/perf1b-rig/census/` (`runs/c1-on-609`, `runs/c2-on-610`, `runs/c3-on-610-mekislands`,
`kit-runs/kit-census-620*`, `kit-runs/kit-census-621-free*`; each has `crossdomain-final.txt` = the report file incl. the
full TSV, `latest-final.log`, samples). World = tmpfs copy of pi-smoke's copy of the owner's world, pins identical to
the owner's, addon set as on the owner's server (AE2 0.9.14, mm 0.2.0, dimpockets 0.1.0, Mekanism 0.2.0 +
frequencyTickFast/Verify=64), the owner's JVM flags (free-running regions, autoFreeRunning, autoPin), CPUs 8-15,
no players. Builds: 609 = main line 608 + census v1; 610 = + neighbour-notify kind, owner-side writes in the overlap
sample, origin skips the target hierarchy; 611 = + origin keeps mod classes under net.nestworld.* (kit runs use the same
census on top of `core/modapi-author-kit`, local throwaway merge, 620/621, because the example mod needs Mod API 1.1.0).

### 6.1 (i) Example mod — PASS (CONFIRMED)
Split at x=0, both halves free-running (`kit-census-621-free`, 318 s):

| pair | writes | lookups | write-during-owner-tick | detector (WriteDetector) |
|---|---|---|---|---|
| `-` [MAIN] -> `nwexample:anti_bin` [REGION(free)] | 192 428 | 30 | **11** | concurrentWritesAnti = 13 |
| `-` [MAIN] -> `nwexample:bin` [REGION(free)] | 20 | 30 | 0 | concurrentWritesRight = 0 |

Origins: anti = `AntiBinBlockEntity$1#onContentsChanged` (x197, the handler reached from StaticNetworkRegistry's
ServerTickEvent; the nested-handler frame is skipped from 612 on so the registry itself shows) + `ExampleMod#setup`;
right = only the `/nwexample setup` command (`ExampleMod#setup`, the 20 writes = filling the bins from the admin
command on MAIN) and its own handler — the right way's transport (same region or both on MAIN) produces **no** pair.
Negative control: the same scenario with free-running OFF (`kit-census-620`, lockstep): the anti pair is still reported
(192 460 writes — the structural hazard) but overlap 0 and detector 0 (no concurrency in lockstep).

### 6.2 (ii) Owner's world copy — top 20 pairs (`c2-on-610`, 1 323 s, default layout, no forceloads)
Totals: lookups 66.0 M (cross 9.48 M), setChanged 3.22 M (cross 82 707), neighbour notifies 34.0 M (cross 4.52 M),
561 pairs, hook errors 0. Direction (writes + neighbour notifies): **MAIN -> REGION 3.04 M**, REGION -> MAIN(pinned)
1.55 M, REGION -> MAIN(position-pin) 15.8 k, region -> other region 432. Every target REGION was free-running.

| # | caller [ctx] | target [ctx] | writes | neighbour-notifies | lookups |
|---|---|---|---|---|---|
| 1 | `industrialforegoing:fluid_extractor` [REGION(free)] | `mekanism:ultimate_mechanical_pipe` [MAIN(pinned)] | 0 | 1 302 222 | 1 302 222 |
| 2 | `mm:auto_crusher_controller` [MAIN] | `mekanism_extras:absolute_crushing_factory` [REGION(free)] | 0 | 676 417 | 0 |
| 3 | `mm:auto_crusher_controller` [MAIN] | `enderio:conduit` [REGION(free)] | 0 | 479 367 | 479 367 |
| 4 | `-` [MAIN] (origins: sophisticatedcore WorldHelper, `appeng.util.BlockApiCache#find`) | `sophisticatedstorage:chest` [REGION(free)] | 46 | 400 193 | 400 719 |
| 5 | `-` [MAIN] (origins: mm `AbstractPortBlockEntity#markChangedWithoutSync`, enderio ConduitBlock) | `enderio:conduit` [REGION(free)] | 0 | 306 008 | 589 752 |
| 6 | `mm:auto_crusher_controller` [MAIN] | `mekanism_extras:absolute_purifying_factory` [REGION(free)] | 0 | 143 359 | 0 |
| 7 | `-` [MAIN] | `mekanism_extras:absolute_purifying_factory` [REGION(free)] | 0 | 131 963 | 0 |
| 8 | `flowline:pipe` [MAIN] | `exdeorum:lava_crucible` [REGION(free)] | 34 628 | 95 730 | 6 |
| 9 | `-` [MAIN] | `mekanism_extras:absolute_crushing_factory` [REGION(free)] | 0 | 119 436 | 0 |
| 10 | `mm:fire_attuned_controller` [MAIN] | `enderio:conduit` [REGION(free)] | 0 | 117 878 | 117 878 |
| 11 | `ironfurnaces:netherite_furnace` [REGION(free)] | `flowline:pipe` [MAIN(pinned)] | 0 | 106 416 | 212 832 |
| 12 | `exdeorum:lava_crucible` [REGION(free)] | `flowline:pipe` [MAIN(pinned)] | 0 | 69 132 | 69 132 |
| 13 | `-` [MAIN] | `mob_grinding_utils:tank` [REGION(free)] | 0 | 52 885 | 0 |
| 14 | `-` [MAIN] | `fluxnetworks:flux_point` [REGION(free)] | 0 | 47 119 | 315 667 |
| 15 | `botanypotstiers:ultra_botany_pot` [REGION(free)] | `flowline:pipe` [MAIN(pinned)] | 0 | 45 693 | 279 763 |
| 16 | `mekanism:ultimate_mechanical_pipe` [MAIN] | `industrialforegoing:fluid_extractor` [REGION(free)] | 11 341 | 31 188 | 25 516 |
| 17 | `flowline:pipe` [MAIN] | `botanypotstiers:ultra_botany_pot` [REGION(free)] | 6 609 | 22 845 | 350 |
| 18 | `mekanism:ultimate_enriching_factory` [MAIN] | `powah:energy_cable` [REGION(free)] | 0 | 28 088 | 0 |
| 19 | `botanicalextramachinery:advanced_mana_pool` [MAIN] | `sophisticatedstorage:chest` [REGION(free)] | 0 | 27 384 | 27 384 |
| 20 | `justdirethings:clickert2` [MAIN] | `justdirethings:blockbreakert2` [REGION(free)] | 0 | 26 598 | 0 |

By setChanged writes alone: flowline:pipe -> lava_crucible 34 628, flowline:pipe -> sophisticatedstorage:chest 12 772,
mekanism pipe -> IF fluid_extractor 11 341, flowline:pipe -> ultra_botany_pot 6 609, `-` -> functionalstorage:oak_1 5 295,
`-` -> cobblefordays:tier_5 4 435, `-` -> IF stasis_chamber 3 371, `-` -> merequester:requester 1 773.

**Main finding (CONFIRMED by construction, overlap UNKNOWN):** on this world the dominant cross-domain traffic is
*MAIN-pinned* machines and pipes (BE-pinned `flowline:pipe`, pinned `mekanism`, `mm` controllers/ports, AE2 storage
buses) writing into and notifying BEs owned by **free-running** regions — AE2-UNPIN-PLAN §12 "form (2)", not only the
region -> MAIN form the three findings started from.

### 6.3 Precision / recall against the addon agents' documents

| ground truth | seen? | how | label |
|---|---|---|---|
| AE2 §12 form (1): unpinned Packaged crafters (region) -> AE2 / packagedauto (MAIN-pinned) | **pair yes, volume no** | `packagedexcrafting:{advanced,elite,ultimate,flux,ender}_crafter`, `packagedavaritia:{sculk,nether}_crafter`, `packageddraconic:fusion_crafter` [REGION] -> `ae2:cable_bus` / `ae2:controller` / `packagedauto:packaging_provider` [MAIN(pinned)], 1–4 lookups each; packagedexexcrafting / packagedexexexcrafting not seen. The 5 669 inserts go through the AE2 grid node into `NetworkStorage` (not a BE, no setChanged) — blind spot | CONFIRMED (pairs), blind (volume) |
| AE2 §12 form (2): MAIN-pinned AE2 writes a region-owned chest | yes | #4: `-` [MAIN] -> sophisticatedstorage:chest [REGION(free)], origin `appeng.util.BlockApiCache#find` | CONFIRMED |
| Mek L1 extras transmitters (region) vs MAIN networks | partly | MAIN Mekanism tiles -> `mekanism_extras` cables/pipes/tubes [REGION] (C3: resistive_heater -> supreme_mechanical_pipe 8 000 lookups); the network buffer side is not a BE | STRONGLY INDICATED |
| Mek L2 add-on machines (region) -> pinned tiles / buffers | partly | `mekanism_extras:*_factory` ↔ MAIN (#2, #6, #7, #9 and region -> MAIN(pinned) lookups); buffer inserts invisible | STRONGLY INDICATED |
| Mek L3 SolarFlux -> energy containers / buffers | **no** | 0 SolarFlux pairs in C1–C3: panels and extras cables share one region (same context) and the MAIN side is a network object; whether the farm was ticking on this copy is UNKNOWN (the Mekanism agent used the fresher WP3B snapshot, not touched here) | MISS |
| Mek L4 foreign setChanged -> neighbour refresh of pinned mekanism transmitters | yes (Titanium/IF), no (SolarFlux) | #1: IF fluid_extractor [REGION] -> mekanism:ultimate_mechanical_pipe [MAIN(pinned)] 1.30 M neighbour notifies (the L4 "Titanium" class) | CONFIRMED |
| Mek L5 extras <-> mekanism transporter hand-off | no pair | only mekanism transporter (MAIN) <-> region chests / pots; the Mekanism agent's U5 census also found no such hand-off | consistent |
| Mek L6 generators multiblocks next to MAIN mekanism | yes | `mekanismgenerators:fission_reactor_casing` / `turbine_casing` [REGION] -> mekanism tubes / pressure_disperser [MAIN(pinned)] | CONFIRMED (pairs) |
| Example anti / right | yes / no | §6.1 | CONFIRMED |

Recall: 7 of 9 classes surfaced at pair level (2 of them only partly), 1 miss (L3), 1 consistent-absent (L5).
Precision: every reported pair is a real cross-context access (by construction; origins spot-checked for the top
pairs). Whether a pair is a *hazard* is a separate question: about half the volume is neighbour notifications and
lookups (reads / connection refresh), and the overlap sample did not work on the big world in these builds (all 512
watch slots were taken in the first second by neighbour-notified cables: overlap counters 0–3 everywhere) — fixed in
612 (only real writes enter the watch, ≤ 8 BEs per pair), NOT yet run. On the small example world the overlap sample
works (11 vs the detector's 13).

### 6.4 (iii) Cost — PENDING
Not measured yet (host QUIET for the AE2 release gate). Planned: `cost.sh` — 608 vs 611/612-OFF (must be nil), then
2 alternating pairs OFF/ON, 8 min + JFR each. What is known: OFF is two `getstatic` of a `static final false` per
hook site (folded by C2) and the holder class is never initialised (CONFIRMED by construction; bytecode markers
verified in 609). ON volume on this world: ~50 k lookups/s, ~2.4 k setChanged/s, ~26 k neighbour notifies/s through
the hooks; per-minute MSPT in C2 51–65 ms (no OFF reference in the same series — not a cost number). C1 / C2 /
C3 each had multi-second stalls (C3 a 240 s watchdog kill with MAIN blocked in log4j `RandomAccessFile.write`, the
host disk was shared with other gate runs); the earlier 608 runs on the same copy had 17–21 s stalls too: CORRELATED
with host IO, not attributed to the census (it does no logging on tick threads), but not excluded until the A/B runs.

## 7. Recommendations (options only, nothing implemented)

| option | what | cost | covers |
|---|---|---|---|
| A. census-fed auto-pin candidates | DiagReporter turns the top REGION -> MAIN(pinned) pairs into `/nestworld pinmod <ns>` suggestions (never applied automatically: owner decides, GAMEPLAY_EQUIVALENCE unaffected) | ~0 (reporting); each accepted pin moves that namespace's ticks to MAIN (AE2 doc: Packaged pins ≈ small; Mekanism add-ons +1.5–3.2 ms) | form (1) only (Packaged, Mekanism add-ons, generators). Does nothing for the larger MAIN -> free-running-region form (2) |
| B. generic "serialise capability access across contexts" guard in Core | Core wraps cross-context capability calls / setChanged into a per-target lock or hands them to the owner | high: a hop cannot return the accepted amount synchronously (MEK-FOREIGN-THREAD-001 rejected the hop for that reason); a lock means every cross-context access (~13 M / 22 min here) takes a lock, and Core cannot know mod-internal shared objects (AE2 NetworkStorage, Mekanism networks) — it would miss exactly the expensive cases | some of form (2) |
| C. leave it to addons, Core provides the facts | addons use the census pairs to decide (AE2 addon session-pins grid-node hosts; Mekanism guard; position pins for foreign tiles next to pinned subsystems) | per addon | everything an addon owns |
| D. form (2) specifically: demote to lockstep (or position-pin) regions that contain targets of MAIN-pinned writers | the census lists the positions; pinning those positions or keeping such regions lockstep removes the concurrency | loses free-running parallelism of those regions (UNKNOWN ms; measurable with the census + serial KPI) | form (2) |

My recommendation: C + A now (cheap, owner-controlled), measure D next because form (2) carries most of the volume;
B not recommended.

## 8. Open points
- Cost pairs (iii) not run (QUIET). 612 (watch fix + origin nested-class skip) not built / run; its overlap counters on
  the owner's world are the next measurement.
- SolarFlux (L3) not seen; needs the WP3B snapshot with the farm ticking (other agent's area — not touched) or a
  capability-level hook (capability calls are not a single choke point in Forge 1.20.1: mods override getCapability).
- The report section uses Core-internal `InspectorSections` (`report.nestworld.crossdomain`); move to the modapi
  report facade once `core/modapi-facades` is merged.
- Positions are the first 12 per pair (not the hottest); origins are sampled (first 16, then 1/1024).
