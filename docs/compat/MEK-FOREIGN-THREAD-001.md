# MEK-FOREIGN-THREAD-001 — Mekanism guard for cross-thread access (addon nestworld-compat-mekanism 0.3.0)

Status: implemented behind flags (default OFF), proven on a TEST copy of the owner's world. Nothing was deployed or
changed on the owner's server. Evidence: `/root/perf1b-rig/mek-unpin/foreign-001/` (runs/, series*.log, forceload.cmds);
rig: `/root/perf1b-rig/mek-rig/` (setup.sh, bin/). Plan context: `MEKANISM-UNPIN-PLAN.md` §5 (live risk), option C
extended by the lead to every CONFIRMED path. Labels: CONFIRMED / STRONGLY INDICATED / HYPOTHESIS / UNKNOWN.

## 1. Problem (from the plan, re-measured here)

On the owner's server only the `mekanism` namespace is pinned. Mekanism ticks EVERY transmitter network on MAIN
(`TransmitterNetworkRegistry.onTick`, ServerTickEvent END), while Mekanism add-ons (`mekanism_extras` transmitters,
`mekanismgenerators` / extras / evolved multiblocks and machines) and foreign mods (SolarFlux, Industrial Foregoing, …)
tick on region threads and read-modify-write the same containers. Container code is unsynchronised
(`BasicChemicalTank.insert`, `BasicEnergyContainer.insert` mutating a shared `FloatingLong` in place, …).

## 2. Paths and the chosen mechanism

All paths use ONE mechanism: a single global reentrant lock G (`foreign/ForeignGuard.java`), taken on every thread at
the entry points below. Nothing is skipped, deferred, re-ordered or throttled; a thread that finds G held waits.
No Core primitive is used and no Core code was changed.

| # | path (CONFIRMED by the detector, §5) | entry points taken under G | choice and why |
|---|---|---|---|
| 1 | region-thread neighbour change → `Transmitter.refreshConnections` on transmitters whose network MAIN ticks (connection bytes, acceptor caches, `markDirtyAcceptor`, network merge in `BufferedTransmitter.recheckConnectionPrechecked`) | `TileEntityTransmitter.onNeighborTileChange/onNeighborBlockChange`, `Transmitter.refreshConnections()/(Direction)` | (b) guard. (c) "defer to MAIN's next tick" would be a ≤ 1-tick connection delay AND would move the refresh off the thread that ticks the extras transmitter, creating a new MAIN-writes/region-reads race on the same fields. The guard keeps stock order inside the caller's `setChanged`, zero timing difference. |
| 2 | region-thread capability inserts/extracts into MAIN-owned state: SolarFlux → `mekanism_extras` cable network buffer (energy), add-on machines' ejectors → network buffers / pinned tiles (chemical), IF / PneumaticCraft → Mekanism tiles; and the reverse: MAIN network emit / MAIN callers into region-ticked add-on containers | all mutators of `ProxyStrictEnergyHandler`, `ProxyChemicalHandler`, `ProxyFluidHandler`, `ProxyItemHandler`, `ProxyHeatHandler` (every capability access into a Mekanism tile or transmitter goes through these) | (b) guard. (a) "synchronous hop to the owner" rejected: the caller needs the accepted amount in the same call (never faked); a region thread blocking on MAIN can deadlock against MAIN's region barriers and would cost ≥ 1 MAIN tick per call — 1.1 M calls per 180 s on this world. |
| 3 | `mekanism_extras` transmitters ticking on a region (`pullFromAcceptors` into a MAIN-ticked network buffer, extract from pinned machines) | `TileEntityTransmitter.tickServer` (all transmitters, any thread) + lifecycle (`setRemoved`, `clearRemoved`, `onChunkUnloaded`, `onAdded`, `chunkAccessibilityChange`) | (b) guard: the network tick (MAIN) holds G for the whole `onTick`; each transmitter tick holds G. |
| 2/3 owner side | MAIN / region ticks of Mekanism-family tiles whose containers the paths above reach | `TileEntityMekanism.tickServer` when the tile owns a capability container (energy / fluid / chemical / item / heat) or is a formed multiblock's master; `TransmitterNetworkRegistry.onTick` | (b): a guard only works if BOTH sides take it. Tiles without containers (casings, glass, fuel assemblies: 9 600 on this world) tick without G. |
| 4 | logistical transporter hand-off `mekanism_extras` ↔ `mekanism:` | `LogisticalTransporterBase.insert/insertRR` + transporter ticks (path 3) | U5 census (`plan-001/m2/networks.tsv`): **0 mixed-namespace networks** on this world (all 21 item networks are single-namespace) → the cross-thread hand-off does not occur here (CONFIRMED offline). The shared statics `PathfinderCache` / `TransporterManager` used by MAIN `mekanism:` and region extras transporters are covered because both transporter ticks hold G. |

## 3. Flags, counters, commands

- `-Dnestworld.compatMek.foreignGuard=true` — the feature (kill switch = leave it off; startup flag, mixins are not
  applied without it). Recommended default for a release: ON, only after the owner accepts §6.
- `-Dnestworld.compatMek.foreignDetect=true` — detector (independent of the guard, at the container layer).
- `-Dnestworld.compatMek.foreignLedger=true` — conservation ledger (energy / fluid / chemical).
- TEST-ONLY `-Dnestworld.compatMek.testLoseOne=true` — drops one unit once per kind after an insert, bypassing the ledger.
- `/nwcompatmek foreign` (counters, waits, holds, detector table, ledger), `/nwcompatmek foreign stacks` (first stack per
  key into the log); the same report is logged at server stop (`[NW-MEK] MEK-FOREIGN at stop`).
- Activation is gated like M-A (exact Mekanism jar sha256); the registry wrap lives in the M-A config so the M-A
  late foreign-target check stays strict.

Detector: every container mutation (`BasicEnergyContainer.insert/extract/setEnergy`, `BasicChemicalTank.insert/
extract/setStack/setStackUnchecked/setStackSize/growStack`, the fluid and item equivalents, the two variable-capacity
`setStackSize` overrides) resolves the container's OWNER thread from its listener (network → MAIN; tile / transmitter /
multiblock → the thread that last ticked it, stamped at tick entry; lambdas via their captured tile) and counts a
FOREIGN mutation when the current thread differs — split by entry path, direction and guarded/UNGUARDED. A per-container
in-flight marker counts OVERLAPS: two threads inside a mutation of the same container at the same time (direct race
evidence). Connection refresh on a transmitter with a network from a non-MAIN thread is counted separately.

Ledger: per container `expected = baseline + Σ reported deltas` (insert: requested − remainder; extract: −returned;
set: new − before; growStack: returned), recorded under a stripe lock so the ledger itself is exact; at stop
`actual − expected` per container. A lost or duplicated update between two threads shows as a mismatch.

## 4. Deadlock analysis

- G is the only lock the feature adds; reentrant, so nested entries (tile tick → ejector → neighbour proxy → …) never
  self-deadlock.
- M-A locks (registry / acceptor cache, 0.1.1) contain no callbacks: they are taken inside G, never the reverse.
- No code holding G makes a blocking hop to MAIN: the addon has no MAIN call; Core's cross-region read protection is a
  bounded `tryReadLock` + timeout. MAIN holds G only inside a Mekanism tick or the network tick, never across a Core
  barrier, so a region thread waiting for G never waits on a MAIN that waits for that region.
- Watchdog: a waiter that does not get G within 2 s logs the holder's stack (`foreignWatchMs`); none in any run.
- **Constraint (not exercised here):** AE2 model A (`compatAe2.gridWorker`) is NOT safe together with this guard
  without a further proof: an ae2 domain worker holding a grid lock P could call a Mekanism proxy (G) while MAIN, holding
  G inside a Mekanism tick, inserts into an AE2 interface and waits for P. Live does not run model A.

## 5. Results

### 5.1 Rig (test copy only)
`/root/perf1b-rig/mek-rig/srv`: WP3B server files with the owner's exact mod set (jar names equal to the owner's server
except `nestworld-compat-mekanism` 0.3.0 instead of 0.1.1; 0.3.0 contains 0.1.1's M-A unchanged), Core 47.4.569
(the owner runs 559; closest available build of the same line), the owner's JVM flags (`-Xmx8G` instead of 18G), world =
tmpfs copy of `/dev/shm/wp3b/snapshot` (the cached copy of the owner's world; snapshot itself untouched), pin files
byte-identical to the owner's (`nestworld-pinned-mods.txt`, `nestworld-be-pins.txt`: `diff` empty). No players: the
130 chunks of every Mekanism island from the M2 census are force-loaded (`foreign-001/forceload.cmds`). CPUs 16-23,
nice 10. Each run: boot, 60 s warm-up, 180 s window (JFR `profile`, `/nestworld mspt` every 5 s), counters at the end,
stop (stop-time report + ledger in `latest.log`). Host memory: `memory.events max` 217 before and after every run (no
new limit hits during the measurements).

### 5.2 Detector — feature OFF (negative control) vs ON (counts per run, boot + 240 s of ticking)

| path (thread → owner, resource) | D1-OFF | D2-OFF | D1-ON | D2-ON |
|---|---|---|---|---|
| neighbour change → connection refresh, region → MAIN network | 3 494 310 UNGUARDED | 4 205 453 UNGUARDED | 3 441 694 guarded | 3 347 511 guarded |
| capability proxy, region → MAIN (energy: SolarFlux → extras cable network buffer) | 1 100 862 UNGUARDED | 1 327 598 UNGUARDED | 1 075 722 guarded | 1 041 370 guarded |
| capability proxy, MAIN → region-ticked tile (chemical / energy / item) | 216 / 164 / 228 UNGUARDED | 246 / 318 / 0 UNGUARDED | 225 / 164 / 34 guarded | 222 / 322 / 0 guarded |
| tile tick, region add-on → MAIN-owned (chemical, ejectors) | 40 285 UNGUARDED | 46 890 UNGUARDED | 41 555 guarded | 41 145 guarded |
| transmitter tick, region extras → MAIN-owned (chemical / fluid) | 18 971 / 13 090 UNGUARDED | 22 042 / 6 492 UNGUARDED | 19 698 / 6 800 guarded | 19 452 / 6 165 guarded |
| transmitter tick, MAIN → region-ticked (chemical / fluid) | 5 603 / 5 382 UNGUARDED | 6 274 / 6 242 UNGUARDED | 5 718 / 5 676 guarded | 5 596 / 5 562 guarded |
| network tick, MAIN emit → region-ticked add-on containers (chemical / fluid) | 20 092 / 5 525 UNGUARDED | 18 928 / 3 138 UNGUARDED | 17 218 / 2 860 guarded | 16 888 / 2 799 guarded |
| connection refresh from tile / transmitter ticks, region → MAIN network | 92 + 3 620 UNGUARDED | 80 + 397 UNGUARDED | guarded | guarded |
| refresh entered outside every wrapper (at chunk load), region → MAIN network | 22 | 22 | 22 (body then runs under G) | 22 (same) |
| **OVERLAPS** (two threads inside one container mutation at the same instant) | **99** (proxy energy 55, network energy 42, …) | **120** (proxy energy 67, network energy 45, fluid 6, chemical 2) | **0** | **0** |

CONFIRMED: every path of plan §5.2 occurs on this copy of the owner's world in a 3-minute window, in volume (millions of
unguarded foreign mutations, ~100 true simultaneous container mutations per run, mostly the SolarFlux farm's extras
cable network buffer: region inserts vs MAIN network emit). With the guard ON every foreign mutation the detector sees
is guarded and overlaps are 0. Per the U5 census, path 4 (extras ↔ `mekanism:` transporter hand-off) does not exist
on this world; transporter inserts (310 per run) all ran on MAIN.

### 5.3 Conservation ledgers (exact at stop)

| run | energy | fluid | chemical |
|---|---|---|---|
| D1-OFF (jar a) | 630 containers, 0 mismatched | 349, 0 | 2 598, **2 mismatched** (multiblock gas tanks) |
| D1-ON (jar a) | 628, 0 | 346, 0 | 2 480, 2 mismatched (same two tanks) |
| D2-OFF (jar c) | 630, 0 | 356, 0 | 2 490, 0 |
| D2-ON (jar c) | 629, 0 | 352, 0 | 2 489, 0 |
| NC1-LOSEONE (jar a, TEST-ONLY) | 1 mismatched, \|diff\| = 10 000 (= 1 FE·unit) | 1, \|diff\| = 1 | 3 (1 + the two tanks) |
| NC2-LOSEONE (jar c, TEST-ONLY) | 1, \|diff\| = 10 000 | 1, \|diff\| = 1 | 1, \|diff\| = 1 |

- The two chemical mismatches of jar a were a LEDGER gap, not a race: `VariableCapacityChemicalTank.setStackSize`
  overrides the base method without `super` (clamp to a capacity that changed on multiblock re-formation, decompiled
  `VariableCapacityChemicalTank.java:30-46`); they appear identically with the guard ON. Jar c records that override
  (and its fluid twin): 0 in both arms.
- Negative control: the TEST-ONLY one-unit loss is detected exactly once per resource kind in both NC runs.
- In the OFF arms the ledgers stayed exact although 99/120 overlaps happened: on this world in these windows the races
  did NOT cause a measurable loss/dup of energy, fluid or chemical (STRONGLY INDICATED for the window; the rate on the
  owner's server over days is UNKNOWN — the overlap count is the measured exposure, ~0.5–0.7 per second).

### 5.4 Cost (A = guard ON, B = feature OFF; no detector / ledger; 3 alternating pairs B,A / A,B / B,A; jar c)

`foreign-001/cost-pairs.txt`, `bin/summ.sh` (MSPT = median of the 5 s `/nestworld mspt` polls of the 180 s window;
mainCores = JFR `ThreadCPULoad` of "Server thread"; waits/holds = guard counters over the whole run incl. boot).

| pair | MSPT avg B → A | p50 B → A | p95 B → A | MAIN waits for G (A) | MAIN holds G (A) | region waits for G (A) |
|---|---|---|---|---|---|---|
| 1 | 47.7 → 53.8 (+6.0) | 38.2 → 42.5 (+4.3) | 135 → 142 | 330 k waits, 4.1 s, max **860 ms** | 20.0 s | 499 k, 12.1 s, max 49 ms |
| 2 | 48.5 → 55.4 (+6.9) | 39.2 → 45.0 (+5.8) | 130 → 150 | 373 k, 3.6 s, max 4 ms | 20.7 s | 491 k, 13.0 s, max 19 ms |
| 3 | 53.7 → 54.5 (+0.9) | 43.5 → 40.8 (−2.7) | 135 → 157 | 377 k, 3.3 s, max 4 ms | 20.4 s | 466 k, 12.0 s, max 29 ms |

- **The guard is not free on this world.** MSPT avg is higher with the guard in 3/3 pairs (+0.9 … +6.9 ms, median
  +6.0), p50 in 2/3, p95 in 3/3 (+7 … +23 ms). Label: STRONGLY INDICATED that the guard costs MAIN time on this world,
  size between ~1 and ~7 ms/tick (shared, noisy host; B itself varies 47.7–53.7).
- Direct MAIN guard waits are ≈ 3.3–4.1 s per run (≈ 0.6–0.8 ms per tick); MAIN CPU inside the guard code 0.8 % of MAIN
  samples (JFR C2-A). The remainder of the MSPT increase is not in MAIN CPU (MAIN samples were lower in A) nor in long
  parks (no MAIN park ≥ 20 ms in JFR): it is many short waits plus slower region threads (region threads wait ≈ 12–13 s
  per run for G). HYPOTHESIS for the mechanism: the SolarFlux farm (144 panels on 146 `mekanism_extras` cables) enters
  the guard ~4.4 M times per run from a region thread (neighbour refresh 3.4 M + energy inserts 1.1 M) and contends with
  MAIN's ~20 s of Mekanism work under G.
- One MAIN wait of 860 ms (pair 1): a region thread held G for 865 ms once (hold path `neighborChange|OFF_MAIN`). Not
  reproduced in 3 further guarded runs incl. W1 (`foreignWatchMs=100`, would have logged the holder's stack): cause
  UNKNOWN (a JVM / host stall while holding is the likely kind). No guard wait ≥ 2 s in any run, no watchdog.

### 5.5 Errors
ERROR signatures in every run (`runs/*/error-signatures.txt`) are the boot set (dist cleaner, mixin minVersion, FTB
quest tables, failing example module, HammerLib) identical between OFF and ON arms: no new signature. No exception
from Mekanism or the addon in any run.

## 5.6 Verdict for the owner

- Correctness: the guard removes every race the detector sees (millions of unguarded foreign mutations and ~100 true
  overlaps per 3-minute window → 0), ledgers exact, negative control exact. CONFIRMED on the test copy.
- Exposure today: real (CONFIRMED), but in ~10 minutes of OFF-arm ticking with ledgers on, **no measurable loss or
  duplication** occurred. The long-run rate on the owner's server is UNKNOWN.
- Price: ≈ +1…7 ms MSPT on this world, driven by the SolarFlux farm. **Recommendation: do NOT enable on the owner's
  server yet**; first cut the price (follow-ups below) and re-measure. Kill switch = flag off (default).
- Cheapest follow-ups to cut the price: (1) a no-change fast path for `refreshConnections` (3.4 M guarded calls per run
  that change nothing) — needs its own equivalence proof; (2) treat the farm structurally: a network whose transmitters
  and all acceptors tick on the same region thread can have its network tick on that thread (plan M3 on a region), which
  removes both the race and the guard there; (3) guard only tiles reachable cross-thread (today: every tile with
  containers).

## 6. Player-visible differences

None by construction: every operation runs on the same thread, in the same order, in the same tick as without the
feature; threads only wait for each other. The waits are the cost (§5.4).

## 7. What remains uncovered

1. **Detector blind spots** (owner not resolvable → not classified, but still covered by the independent OVERLAP
   counter): containers whose listener is a recipe-cache lookup monitor (`FactoryRecipeCacheLookupMonitor` 208 k /
   `RecipeCacheLookupMonitor` 150 k mutations per run — machines' own input/output tanks), `FissionReactorCache` /
   `MultiblockCache` (unformed multiblock caches), MM's `NotifyChangeContentsListener` (4 k). A one-level reflective
   lookup of the tile behind those listeners is a cheap follow-up.
2. **Items have no ledger** (detector only). Items move through `ProxyItemHandler` (guarded) and transporters (guarded);
   the U5 census found no mixed-namespace item network.
3. **Main-thread accesses that do not go through a capability proxy** are not taken under G: player menus
   (`MekanismContainer` slot clicks / sync) and Mekanism event handlers on MAIN. They race only with a region thread
   that is inside G on the same tile (the OVERLAP counter stays the sensor; 0 in both ON runs, no player on the rig).
4. **Formation steps in non-master multiblock part ticks** run without G (parts without containers skip the guard).
   Two region threads tick multiblocks of the same type on the owner's server (`MultiblockManager` per-type caches,
   plan §2.5) — not addressed here.
5. **Global managers** (`RadiationManager`, `FrequencyManager`, recipe-cache lazy init, plan §2.6) — not addressed.
6. **AE2 model A interplay** (§4) — must not be combined without a lock-order proof.
7. The guard serialises Mekanism-family work across threads: it removes the race, not the cross-thread coupling. The
   structural fix remains the island actor of the plan (M3).

## 8. Artifacts
- Source: this commit (addon `compat/nestworld-compat-mekanism` 0.3.0). Jar: `/root/perf1b-rig/mek-unpin/nestworld-compat-mekanism-0.3.0.jar`
  (= `-0.3.0-c.jar`, the `-all` jar with MixinExtras 0.4.1 jarJar'd; sha256 in `.sha256`). Earlier rig jars: `-a` (no
  variable-capacity ledger hook: D1-*, NC1), `-b` (not run). Runs D2-*, NC2, C*, W1 used jar c.
- Rig: `/root/perf1b-rig/mek-rig/` (`setup.sh` recreates the server dir and the tmpfs world; `bin/run.sh`, `bin/summ.sh`).
  The tmpfs world was deleted after the runs; the owner's server was not touched.

---------------------------------------------------------------------------------------------------------------------

## 9. v2 (addon 0.3.1): fine-grained locking — `-Dnestworld.compatMek.foreignGuard=off|global|fine`

`global` = the 0.3.0 mechanism unchanged (one lock G); `fine` = below; `off` = no guard (kill switch). Detector,
ledgers and the TEST-ONLY control work in every mode. Evidence: `/root/perf1b-rig/mek-unpin/foreign-002/`.

### 9.1 Lock hierarchy (code: `foreign/FineLocks.java`, `foreign/ForeignGuard.runTx`)

| level | object | taken by | rule |
|---|---|---|---|
| S (read/write) | one `ReentrantReadWriteLock` | READ: every transmitter / network entry (transmitter tick, neighbour change, `refreshConnections`, transmitter lifecycle, transporter insert, the network loop); WRITE: the registry housekeeping of the network tick (MAIN, once per tick: deferred merges, changed chunks, invalid transmitters, orphans, commits) | WRITE is taken only at top level by the registry tick (never while holding READ — counter `upgradeAttempts`, 0). |
| L1 | one lock per `DynamicNetwork` object (`@Unique` field) | after S.read: the network's `onUpdate` (MAIN loop) and every entry on a transmitter of that network | a thread acquires L1 BLOCKING only while it holds no other L1. A second network's L1 is only `tryLock`ed; if busy, the entry (void, idempotent: neighbour change / refresh / lifecycle) is re-run at the release of the outermost L1 on the same thread, same tick (`l1Deferred`). Non-deferrable entries (transmitter tick, transporter insert) never nest in practice (`l1NestedBlocking`, must be 0). |
| L2 (leaf) | per container OWNER: the tile (`TileEntityMekanism`), the network (its buffers), the transmitter; else the container itself | every container mutation (`insert/extract/set*/grow*` of energy, chemical, fluid and item containers), on every thread — so the tile's own tick writes, capability-proxy calls, the network emit into an acceptor, transmitter pulls and player menu clicks (they go through the slot methods) are all atomic per owner | innermost: nothing is acquired while a leaf is held. The container's `onContentsChanged` (the only callback inside a container method: tile `setChanged` → neighbour updates, network `onContentsChanged`) is deferred to the leaf release on the same thread, before the container method returns to its caller (`notificationsDeferred`). |
| R, P | registry sets (`track/untrack/invalidate/registerOrphanTransmitter`, ticket-level event), `PathfinderCache` statics | any thread | collections only, no callback inside. |

Network identity: networks are merged and split only under S.WRITE (registry commit / orphan assignment, and the
incompatible-network merge `BufferedTransmitter.recheckConnectionPrechecked`, which outside S.WRITE is deferred to the
next registry WRITE section — `mergesDeferred`). While a thread holds S.READ no network object can be replaced, so
"lock the L1 of `transmitter.getTransmitterNetwork()`" names a stable lock (no union-find cell is needed: the WRITE
section is the only place where the transmitter→network mapping changes, and it excludes every L1 holder).

The energy network emits from a copy of its buffer read under the buffer's leaf (`EnergyNetworkForeignMixin`):
stock passes the live `FloatingLong`, which a region-thread insert mutates in place; with the copy, sent ≤ copy ≤ stored
(only the network tick extracts), so the following `extract(sent)` always succeeds in full.

### 9.2 Deadlock-freedom proof (wait-for graph is acyclic)

Possible blocking waits and what the waiter may hold at that moment:
1. wait for S.read — holds nothing or S.read (reentrant reads are granted even with a queued writer).
2. wait for S.write — only the registry tick on MAIN, holding nothing (it runs at ServerTickEvent END, outside every
   Mekanism tick).
3. wait for an L1 — holds S.read and no L1, no leaf.
4. wait for a leaf — may hold S.read and L1s, never a leaf.
5. wait for R / P / M-A locks / ledger stripes — may hold anything; their holders wait for nothing.

Holders: a leaf holder waits only on (5) → terminal. An L1 holder waits only on (4)/(5) (second L1s by tryLock, no
wait) → terminal. An S.read holder waits on (3)/(4)/(5); (3)'s holders are L1 holders → terminal. The S.write holder
(MAIN) waits on (4)/(5) only (every L1 holder also holds S.read, so none exists while it holds WRITE). The S.write
waiter waits on S.read holders, which never wait for S.write (no upgrade). No cycle ⇒ no deadlock, by construction.
External: no code under any of these locks makes a blocking hop to MAIN (Core's cross-region read protection is a
bounded tryLock + timeout). AE2 model A remains excluded (§4).

### 9.3 Ordering arguments (what an observer could see)
- Leaf notification deferral: a container method's `onContentsChanged` runs after the leaf is released and before the
  method returns; nested notifications (a notification that mutates another container) run at that container's leaf
  release, i.e. in the same nesting order as stock. Only another thread could observe the content change before the
  notification — which is already a free interleaving between threads.
- `l1Deferred`: a neighbour change / refresh / lifecycle on a second network, triggered while the thread holds another
  network's L1 and that network is busy, runs at the release of the outer L1 — same thread, same tick, after the current
  network step. A refresh recomputes from current world state, so the result is the stock result at that point.
- `mergesDeferred`: an incompatible-network merge (tubes/pipes) requested outside S.WRITE runs in the next registry
  WRITE section (MAIN, ≤ 1 tick) — counted; Mekanism itself performs all other merges there.

### 9.4 Results v2 (jar `nestworld-compat-mekanism-0.3.1.jar`, same rig and protocol as §5; `foreign-002/`)

Correctness (`detect` + `ledger`, boot + 240 s of ticking per run):

| run | mode | foreign container mutations | overlaps | ledgers energy / fluid / chemical | items |
|---|---|---|---|---|---|
| F1-OFF | off (negative control) | all UNGUARDED (neighbour refresh 4.57 M, SolarFlux energy 1.41 M, tile chemical 59.8 k, transmitter 36.7 k, network emit 28.2 k, …) | **34** | 0 / 0 / 0 mismatched | 20 mismatched (see below) |
| F1-FINE | fine | all guarded (incl. the 22 refreshes at chunk load) | **0** | 0 / 0 / 0 | 20 (same) |
| NC3-FINE | fine + TEST-ONLY lose-one | — | 0 | **1 / 1 / 1 mismatched, \|diff\| = 10 000 (1 J) / 1 / 1** — exact | +1 |

Fine-mode lock statistics (F1-FINE; acquisitions / contended / total wait): S.read 14.6 M / 317 / 8 ms; S.write 3 973 /
59 / 1 ms; L1 15.1 M / 550 / 22 ms; L2 7.6 M / 32 / 0 ms. `upgradeAttempts` 0, `l1NestedBlocking` 0, `l1Deferred` 0,
`mergesDeferred` 0, `l1TryNested` 0, notifications deferred 1.09 M, no wait > 100 ms. Contention is < 0.01 % of
acquisitions: region threads working on network X no longer wait for MAIN's unrelated Mekanism work.

Items: the item ledger is NOT usable as proof: factory input slots (`FactoryInputInventorySlot.setStackUnchecked`, public
override used by factory sorting, and `mekanism_extras`' `ExtraFactoryInputInventorySlot`) mutate stacks outside the
recorded methods; the same 20 containers mismatch identically in `off` and `fine` (modelling gap, not a race). The item
detector (overlaps) is unaffected and is 0 in `fine`.

Cost — noise pair off/off, then 3 triplets (orders off,fine,global / fine,global,off / off,fine,global), no detector
(`cost-v2.txt`; MSPT = median of the 5 s polls; region-thread waits = total wait on the feature's locks per run):

| run | MSPT avg | p50 | p95 | MAIN lock waits | region-thread lock waits |
|---|---|---|---|---|---|
| N0 off / off | 44.7 / 41.8 | 32.9 / 32.2 | 128.5 / 119.6 | — | — |
| T1 off / fine / global | 43.0 / 44.2 / 48.3 | 35.1 / 31.8 / 36.5 | 109.3 / 122.4 / 136.9 | — / 1.25 s (one 712 ms S.write wait) / 3.5 s (max 205 ms) | — / 0.16 s / 15.1 s |
| T2 fine / global / off | 43.5 / 42.9 / 44.7 | 31.2 / 34.0 / 36.8 | 116.7 / 112.7 / 116.1 | 0.05 s / 4.0 s (max 579 ms) / — | 0.04 s / 14.8 s / — |
| T3 off / fine / global | 43.2 / 42.5 / 42.1 | 34.6 / 33.8 / 33.7 | 113.4 / 116.3 / 110.0 | — / 0.01 s / 5.1 s (max **2 315 ms**) | — / 0.16 s / 16.1 s |
| median off / fine / global | 43.2 / 43.5 / 42.9 | 35.1 / 31.8 / 34.0 | 113.4 / 116.7 / 112.7 | | |

- Noise (off runs, 5 of them): MSPT avg 41.8–44.7, p50 32.2–36.8, p95 109–129; the off/off pair differs by 2.9 / 0.7 /
  8.9 ms. **fine vs off: Δavg +0.4, Δp50 −3.3, Δp95 +3.3 — within noise. Acceptance target met on this rig.**
  (global is also within MSPT noise in this quieter series, but carries multi-hundred-ms to 2.3 s waits.)
- Uncontended price of fine (JFR T2, samples whose innermost frame is lock/guard/ThreadLocal code, minus the same in off):
  MAIN +1.2 % of samples (≈ 0.5 ms/tick of CPU), region threads +2.2 %. ≈ 43 M lock acquisitions per run (S.read +
  L1 + L2) → ≈ 0.2 µs each including the thread-local bookkeeping. Cheap follow-up: one per-thread state object instead
  of five ThreadLocals.

The long waits (865 ms in 0.3.0, 712 ms S.write in T1-fine, 579 ms and 2.3 s in global): STRONGLY INDICATED to be the
holder thread blocked outside the lock design — in T2-global the holder's stack (watchdog at 100 ms) is inside a
synchronous log4j console write (`TerminalConsoleAppender` → `FileOutputStream.write`; stdout of the rig goes to a file
on the SATA disk, which stalls for seconds under load, HOST-RULES); in T1-fine both region threads went silent for
~0.8 s together (log gap 02:21:53.27 → 54.09 on both) with no long GC pause, i.e. a process/host-wide stall. In `fine`
such a stall only reaches MAIN through S.write (MAIN needs every reader to leave once per tick) or through a shared
network / container. Cheap follow-up (not in 0.3.1): take S.write only when the registry has housekeeping work
(dirty sets / pending merges), so MAIN normally never waits for readers.

MEK-REFRESH-FAST-001 (`-Dnestworld.compatMek.refreshFast=true`): **refuted by its own verify.** F0: 13 155 fast exits,
verify run #205 found a neighbour (overworld, a `mekanism:` cable, side east) that hands out a NEW `LazyOptional` per
`getCapability` call: stock then replaces the cached acceptor and marks it dirty every refresh; the fast exit would skip
that. Fast path disabled itself (first mismatch). An exact fast path would need per-neighbour-type knowledge that the
capability object is stable; not attempted. Flag stays, default off, documented as not equivalent on this pack.

### 9.5 Remaining uncovered (v2)
1. Item ledger (above). 2. Detector blind spots (unresolved owners, §7.1; L2 still covers them — the fallback leaf is the
container itself). 3. Multiblock formation in non-master parts and the global managers (radiation, frequencies,
recipe-cache init), as §7. 4. AE2 model A interplay (§4) — not analysed for `fine`. 5. The S.write dependency described
above. Player menu clicks on MAIN are now covered in `fine` (slot methods take the owner's leaf).

### 9.6 Recommendation
`fine` is correct on this copy (overlaps 34 → 0, ledgers exact, negative control exact), deadlock-free by construction
(§9.2), and its MSPT / p95 are within the measured noise of `off`. Recommended order for the owner's server (each only
on the owner's "так"): (1) 0.3.2 = 0.3.1 + S.write only when needed + one ThreadLocal state object, re-run one off/fine
triplet; (2) deploy with `-Dnestworld.compatMek.foreignGuard=fine` (detector/ledger off) after backup; kill switch =
`off` (restart). `global` stays only as an A/B reference. The structural alternative (the solar farm's network ticking on
its own region) is no longer needed for the race; it remains the way to remove the MAIN network tick for that farm.
