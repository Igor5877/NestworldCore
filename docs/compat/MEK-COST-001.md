# MEK-COST-001 — exact fast path for the Mekanism frequency tick (addon nestworld-compat-mekanism 0.2.0)

Status: implemented behind a flag (default OFF), verified on the island clone. Not deployed anywhere.
Evidence: `/root/perf1b-rig/mek-unpin/cost-001/` (attribution/, decomp/, gate/, layout/, runs/, tools/).

## 1. Fresh attribution (task 1)

Tool `tools/mekattr.py` on `jfr print --events jdk.ExecutionSample --stack-depth 120`. "step" = the frame called directly by
`TileEntityMekanism.tickServer` (what one tile tick spends on each sub-step).

| profile | thread | samples | any Mekanism-family frame | `TileComponentFrequency.tickServer` (all self time) |
|---|---|---|---|---|
| rig pJ1-B (pinned, stock AE2) `WP3B…/comparison-20261201-111340` | MAIN | 22 714 | 10.72 % (+0.31 extras, 0.22 generators) | 378 = **1.66 %** |
| rig pJ5-B `…/comparison-20261201-122621` | MAIN | 24 815 | 9.95 % | 211 = **0.85 %** |
| rig pJ1-A (model A) `…-112145` | MAIN | 16 054 | 14.38 % | 197 = 1.23 % |
| LIVE 2026-11-30 `player-long.jfr` | MAIN | 136 824 | 8.98 % | 1 314 = **0.96 %** |
| LIVE 2026-11-30 `player-long.jfr` | NestWorld-Region* | 51 992 | 24.58 % | 6 718 = **12.92 %** |

`TileComponentFrequency.tickServer` is the top self-contained item in every MAIN profile and by far the largest on the
region threads (unpinned mekanismgenerators fission/turbine parts). Every sample has the method itself as the leaf at
source line 47 (`supportedFrequencies.entrySet().iterator()`), i.e. the first touch of the separate component object
(memory latency), not the loop body (`updateFrequency` almost never sampled).

Next items of the same kind (per-tick recomputation of something that changes only on events), MAIN / region:
- `TileEntityMekanism.persists(HEAT)` → `SubstanceType.canHandle` (constant per tile after construction):
  0.13 / 0.19 / 0.15 % MAIN (pJ1-B / pJ5-B / live), **2.14 %** of region threads.
- `LastEnergyTracker.received(gameTime, ZERO)` (rolls the tracker and allocates `FloatingLong.copy()` every tick even
  when nothing was received): 0.31 / 0.10 / 0.11 % MAIN, **1.97 %** of region threads.
- (also `updateRadiationScale`: 0.18 / 0.76 / 0.16 % MAIN, 0.68 % region; `notifyComparatorChange` 0.29 % live MAIN is
  real work when the level changes, not a candidate of this kind).

## 2. What the tick reads and writes; exact no-op condition (task 2)

Mekanism 10.4.16.80, jar sha256 `3b0d191fa4a45e662f9725991d76a30192f30186abb2ba694b873b5f7b9358d2` on BOTH the owner's
server and the island clone (same jar ⇒ identical target bytecode). Decompiled with ForgeFlower 2.0.629 into
`decomp/src` (line numbers below are of that output); class SHA-256: TileComponentFrequency `c319acd0…`,
TileComponentFrequency$FrequencyData `09c01451…`, TileEntityMekanism `7d8e5230…`.

`TileComponentFrequency.tickServer()` (TileComponentFrequency.java:40-56):
- reads `supportedFrequencies` (private final LinkedHashMap, :21); for each entry `updateFrequency` (:123-148) reads
  `data.selectedFrequency`, `Frequency.isValid()/isRemoved()`; may call `FrequencyManager.deactivate/validateAndUpdate`,
  writes `data.selectedFrequency`, and via `setNeedsNotify` (:150-156) `needsNotify`/`needsSave`;
- then if `needsNotify`: `tile.invalidateCachedCapabilities()` + `WorldUtils.notifyLoadedNeighborsOfTileChange` and clears it;
  if `needsSave`: `tile.setChanged()` and clears it.

Inputs and every event that can change them:
- `supportedFrequencies` contents: only `track(..)` (:58-60) puts; there is no remove; bytecode has exactly one
  `Map.put` on this field (the other `put`s are on `publicCache`/`privateCache`). Callers (all mod jars of both servers
  scanned, `gate/tcf-referencing-classes.txt`): constructors only — `TileComponentSecurity.<init>` (TileComponentSecurity.java:26,
  every tile whose block has `AttributeSecurity`), `TileEntityQuantumEntangloporter` :98, `TileEntityTeleporter` :103,
  `TileEntityQIOComponent` :31. No reflective access to `supportedFrequencies` in any mod jar.
- `needsNotify`/`needsSave`: written true only in `setNeedsNotify(data)`, whose argument always comes from the map
  (`unsetFrequency` :71-78 guards null; `setFrequencyFromData` :102-113, `updateFrequency`, `readConfiguredFrequencies`
  :199-225 iterate/look up the map; `removeFrequencyFromData` :115-121 passes `map.get(type)` which is null for an empty map
  and dereferences `data.notifyNeighbors` before either write ⇒ NPE, no write). Written false only in `tickServer`.
- `selectedFrequency`/frequency validity: `read()` :168-182 (chunk load, `/data merge`, restart: iterates the map),
  `setFrequencyFromData`/`unsetFrequency` (GUI, security owner change `TileComponentSecurity.setOwnerUUID` :38-46),
  `FrequencyManager` reloads/removals (change `valid`/`removed` of shared Frequency objects) — all of them reach the tile
  only through map entries.
- Not inputs at all: redstone, upgrades, security mode, energy, comparator, radiation.

**No-op condition used:** the tile's component has never seen `track(..)` (map empty). Then the loop body never runs and
both flags are provably false forever, so the call reads and writes nothing observable. Since `track` is only called in
constructors, the condition is fixed per tile instance: break/replace/type change, chunk load, restart, tier upgrade all
build a new tile whose constructor calls `track` if (and only if) it supports frequencies. Tiles WITH tracked types
(machines with security, QE, teleporter, QIO, energy cubes, tanks — they have security) always run the original;
no event-driven skip is made for them (their inputs live in shared Frequency objects).

Which tiles qualify (empirical on the island: `fastExits` vs `passes`): multiblock parts (structural glass, dynamic tank,
induction/boiler/SPS casings, evaporation blocks, …), bins, and all mekanismgenerators fission/turbine parts (the region
thread item above). Machines, energy cubes and fluid tanks have security ⇒ pass.

## 3. Implementation (task 3)

Addon `compat/nestworld-compat-mekanism` 0.2.0:
- `TileEntityMekanismFreqMixin`: `@Unique boolean nestworld$freqTracked` on TileEntityMekanism (no initializer — it is set
  during the constructor); `@Redirect` of the `TileComponentFrequency.tickServer()` call inside the static
  `TileEntityMekanism.tickServer(Level,BlockPos,BlockState,TileEntityMekanism)` → `FreqTick.tick`: flag set (or fast path
  auto-disabled) ⇒ original call; flag clear ⇒ skip. The check reads only the tile, not the component.
- `TileComponentFrequencyMixin`: `@Inject` HEAD of `track(FrequencyType,boolean,boolean,boolean)` sets the tile flag
  before the put; verify-only state view. `FrequencyDataAccessor`: reads `selectedFrequency` for the view.
- Gate (MekGateV2, separate result `freqProblems`, M-A unaffected): exact jar SHA + version (as before), class SHA of the
  three classes above, no foreign Mixin on TileComponentFrequency(/FrequencyData), and no foreign Mixin on
  TileEntityMekanism whose class file mentions `tickServer`. Audited packs: owner's server has TEM mixins from
  BlockBooster (invoker `onUpdateServer`), Evolved Mekanism (load/save redirects) and mekanism_extras (none on TEM itself);
  island has mekmm accessors — all pass (`gate/foreign-mixin-scan.txt`). A late foreign config on TCF refuses startup.
- Flags: `-Dnestworld.compatMek.frequencyTickFast=true` (default off ⇒ the three mixins are not applied: stock bytecode);
  `-Dnestworld.compatMek.frequencyTickVerify=N`; TEST-ONLY `-Dnestworld.compatMek.testIgnoreTrack=true`,
  `-Dnestworld.compatMek.frequencyTickVerifyInvariant=false`.
- Verify: every N-th skipped call (per thread) runs the original on the side and compares
  `notify/save/n/[type, selected frequency identity, valid, removed]…` before/after, plus the invariant "map empty";
  any difference ⇒ ERROR with tile class/pos/before/after, `mismatches++`, fast path disabled for the run.
- Counters: `/nwcompatmek freq` (also in `stats`/`status`): calls, fastExits, passes, verified, mismatches.
  calls/fastExits/passes are per-thread striped plain counters (diagnostic; may undercount if two ticking threads share
  a stripe), verified/mismatches are LongAdders.

## 4. Proof on the island clone (task 4)

Same Mekanism jar as the owner (sha above) ⇒ the measured target is the owner's exact build. Island: Core 569, 4G heap,
CPUs 20-23 (`run/start-mek.sh`), `mekanism` pinned with `/nestworld pinmod mekanism` (as on LIVE; MAIN shows ~49 % Mekanism
frames, region threads ~3 %), addon 0.1.0 replaced by 0.2.0 for the runs only (both arms run 0.2.0; B = flag off ⇒ the
frequency mixins are not applied).

Test load (`layout/perf-layout.cmds`, `layout/func-layout.cmds`, forceloaded chunks 62..66 × 62..64 at y 100-116):
9 checkerboard layers of 256 tiles — structural glass, dynamic tank, induction casing, boiler casing, SPS casing,
thermal evaporation block (untracked), basic energy cube, basic fluid tank (have security ⇒ tracked), 4 machine types
(tracked) — plus 44 functional tiles: 8 quantum entangloporters, 4 teleporters, 4 each QIO drive array/dashboard/
exporter/importer, 8 enrichment chambers, 4 energy cubes, 4 dynamic tanks. Counters in steady state: fastExits ≈ 65.5 %,
passes ≈ 34.5 % of calls (≈ 48 k calls/s).

### Performance (alternating B/A, 120 s JFR `settings=profile` after 60 s warm-up, MSPT = `/nestworld mspt` every 5 s)
| pair | arm | MAIN samples | Mekanism-family MAIN samples | target samples (TCF.tickServer + redirect) | target % MAIN | MSPT median (avg) | host mem check |
|---|---|---|---|---|---|---|---|
| P1 | B | 6073 | 3001 | 367 | 6.04 | 15.59 (19.52) | clean |
| P1 | A | 4542 | 2274 | 147 (97 TCF of tracked tiles + 50 check) | 3.24 | 14.60 (21.20) | clean |
| P2 | A | 4536 | 2278 | 151 | 3.33 | 14.66 (33.39) | clean |
| P2 | B | 5700 | 2763 | 342 | 6.00 | 15.01 (18.51) | clean |
| P3 | B | 3734 | 1772 | 257 | 6.88 | 12.50 (23.72) | clean |
| P3 | A | 5549 | 2744 | 163 | 2.94 | 15.66 (19.28) | **SUSPECT** (pgscan_direct +213 952) |
| P4 | A | 4907 | 2431 | 163 | 3.32 | 13.27 (15.67) | clean (repeat of P3) |
| P4 | B | 5557 | 2837 | 340 | 6.12 | 14.75 (18.07) | clean |

- Target cost: B 367/342/340 vs A 147/151/163 samples in the clean pairs (−56…−60 %; share of MAIN 6.0–6.1 % → 3.2–3.3 %).
  CONFIRMED (every clean pair, same direction, far outside the per-arm spread). The remaining A cost is the original tick
  of tracked tiles (84–98 samples) plus ~50 samples at the flag check (`FreqTick.tick` line 31 = first touch of the tile's
  flag) — the memory miss moved partly from the component to the tile field, it did not vanish.
- MSPT median: A lower than B in all three clean pairs (−0.99, −0.35, −1.48 ms) — CORRELATED, within run-to-run noise
  (B spread 12.5–15.6 ms); the gain expected from the samples is ≈ 0.2 ms/tick on this load. Mean MSPT is dominated by
  spikes and not usable. Mekanism-family MAIN samples: B 3001/2763/2837 vs A 2274/2278/2431 (also total MAIN samples
  vary 3734–6073 between runs, so this is not a clean metric).

### Functional equivalence (verify on, N = 1: every skipped call also runs the original and is compared)
| run | jar | events exercised | verified | mismatches |
|---|---|---|---|---|
| V0-build (`runs/V0-build/events.txt`) | 0.2.0 pre-fix (`track` by name) | placement of 2 348 tiles; E1 `data merge` of Inventory/Teleporter/QIO/Security frequencies + owners on 48 tiles (and on untracked tiles); E3 break/replace + untracked↔tracked type swaps at the same position + data merge on the new tiles; E4 chunk unload ~40 s (counters flat) and reload; E6 security mode / owner change and frequency switch to another owner | 3 306 622 | 0 |
| V1-restart | same | E5 server restart with the world kept (frequencies reloaded invalid → validated) | 876 660 | 0 |
| V2-finaljar (`runs/V2-finaljar/events.txt`) | **final 0.2.0 sha 309e2d17** | restart, E1, E3, E4 again | 2 239 506 | 0 |

Not exercisable by command: GUI frequency select/delete (`setFrequencyFromData`/`removeFrequencyFromData`) and
FrequencyManager removal — they only touch map entries, i.e. tracked tiles, which always run the original.

### Negative control (TEST-ONLY `testIgnoreTrack=true`: the fast path ignores the `track(..)` invalidation)
- NC1 (`runs/NC1-ignoreTrack`, `frequencyTickVerifyInvariant=false`, only the observable before/after state may detect):
  `verify MISMATCH (STATE …) tile=TileEntityQuantumEntangloporter pos=1040,100,1010 before=[Security … valid=false]
  [Inventory … valid=false] after=[Security <other> valid=true] [Inventory <other> valid=true]` after 289 skipped calls;
  fast path AUTO_DISABLED, every later call ran the original (`passes` only).
- NC2 (`runs/NC2-ignoreTrack-invariant`, final jar, invariant check on): mismatch on the first skipped call (INVARIANT).
⇒ verify detects the one ignored event; the stock flag-off arm in the pairs is the other control.

Clone left as found: JVM stopped, world restored from `island-Igor-clone-20261201.tar.gz` (291 entries, HEAVY marker
taken, ionice -c3), mods back to `nestworld-compat-mekanism-0.1.0.jar` + `nestworld-compat-ae2-0.9.13`.

## 5. Expected effect on the owner's server (ESTIMATE)
- MAIN: `TileComponentFrequency.tickServer` = 0.96 % of LIVE MAIN. The removable part is the untracked tiles' share; on
  the island the fast path removed ~57 % of the target cost at 65 % untracked calls. LIVE MAIN Mekanism tiles are
  ≈ 1 700 multiblock parts (untracked) vs ≈ 275 machines (tracked) per the 11-30 census ⇒ estimate 0.5–0.7 % of MAIN
  ≈ 0.25–0.4 ms/tick at 50–58 ms/tick. HYPOTHESIS until measured on a production-like world.
- Region threads: the mekanismgenerators fission/turbine parts (≈ 9 000, all untracked) spend 12.9 % of region-thread
  samples here; estimate ≈ 7 % of the mining region thread (≈ 55 % of 12.9 %). HYPOTHESIS.
- Not a gameplay change: skipped calls are proven no-ops; no tick, event or work is deferred.

## 6. Next candidates (measured share, same kind)
1. `TileEntityMekanism.persists(HEAT)` → `SubstanceType.canHandle` (per-tile constant after construction): 0.13–0.19 % MAIN,
   2.14 % of region threads.
2. `LastEnergyTracker.received(gameTime, ZERO)` (rolls and allocates a `FloatingLong` copy every tick): 0.10–0.31 % MAIN,
   1.97 % of region threads.
(`updateRadiationScale` 0.16–0.76 % MAIN is third.) Both are first-touch-of-another-object costs like this one.

## 7. Owner decisions
1. Whether to enable `-Dnestworld.compatMek.frequencyTickFast=true` on LIVE (needs addon 0.2.0 deployed in place of
   0.1.1, restart, backup — only on the owner's explicit go). Suggest a first LIVE period with
   `-Dnestworld.compatMek.frequencyTickVerify=64` and checking `/nwcompatmek freq` mismatches=0.
2. Whether to pursue the next two candidates (same pattern, would need the same verify/negative-control proof).
