# AE2-UNPIN-001 — model A plan, state and release checklist

Branch `ae2-unpin-001` (worktree `/root/nestworldcore-unpin`), addon `compat/nestworld-compat-ae2` 0.9.8 (rig builds).
Rig: `/root/airis-2026-10-25/WP3B-MINING-20261111` (copy of the live world 2026-11-30), drivers and logs in
`/root/perf1b-rig/stage1-waits` (`AGENT-LOG.md` is the running log; every number below has its evidence dir there).
Core used on the rig: 47.4.553 (local commits, not pushed). Evidence labels: CONFIRMED / STRONGLY INDICATED / CORRELATED /
HYPOTHESIS / UNKNOWN.

## 1. What model A is

AE2 grid code (stock AE2, unchanged) runs as an actor on the Core execution-domain worker ("ae2" domain), one worker per
grid at a time, instead of on MAIN. A grid is *claimed* (its participant block entities are owned by the ae2 domain) only
when every way its code can touch the world is covered:

- node hosts (cable buses, drives, …) and their neighbours are classified per side (`GridOwnership.compute`);
- class 1 / 1′: owned by the domain (hosts; adapter-validated MasterfulMachinery groups);
- class 2 via bus transit: import/export buses move items in two steps (owner thread touches the neighbour, the grid
  thread touches the network) (`BusTransit`);
- guarded inventories: storage-bus targets and AE2/ExtendedAE interface inventories are serialised by P(G) or a local
  per-inventory lock for every accessor (`ChestGuard`, guard mixins);
- MAIN-serviced devices: parts/hosts whose tick cannot run on the worker run their device tick on MAIN for the worker
  (`MainServiced`, `MainService` synchronous, `AsyncMainDevices` asynchronous);
- everything else ⇒ the grid is refused and stays model B (ticked on MAIN with the AE2 mod pin).

The AE2 mod pin stays in place as the FALLBACK for refused grids. Removing the pin without model A puts refused grids into
the "DEGRADED" mode (grid on MAIN, hosts on region threads) where the island formation-plane bug lives (see §5).

## 1a. What "AE2 does not need a pin" means here (precise restatement)

Every model A run so far used the world's pin file (`ae2` and 18 other AE2-ecosystem namespaces pinned, world snapshot
`/root/perf1b-rig/world-20261130`). Core hands claimed tickers to the ae2 domain BEFORE the pin/region decision
(`Level` patch: `ExecutionDomains.keepOnMain` → `flushDiverted`), so the tested configuration is
**"AE2 pinned + claimed grids on the worker"**, not "AE2 unpinned". Two possible goals:

- **(a) pins stay as the fallback; goal = every grid claimed.** Refused grids keep stock single-thread semantics on MAIN
  through the pin. This is what this work delivers and measures. "Done" = no grid on the live pack is refused for a reason
  other than a deliberately MAIN-only device, and the pin carries no load (it only holds refused grids).
- **(b) truly pin-free.** Refused / unclaimed grids would then run on MAIN while their hosts tick on region threads
  ("DEGRADED" mode). That additionally requires, for UNCLAIMED grids: (1) block callbacks delivered in the producer's
  exclusion (the island formation-plane bug: `HostDomainCallbackDelivery` BLOCK deferral one tick late — evidence
  `/root/island-clone/out/dupe/v1-unpinned-formation.txt`), (2) NetworkStorage insert/extract serialised for every
  accessor (today only claimed grids have P(G)/local-lock ingress), (3) planes / spatial IO (denied from the worker) on a
  defined owner, (4) every unclaimed-grid device that touches a neighbour routed to that neighbour's owner.
  None of (1)–(4) is implemented for unclaimed grids in this branch. The new addon line (0.9.13, branch ae2-netdiag-001)
  keeps a session self-pin of the ecosystem even with the worker on (GRID_WORKER_FALLBACK) — consistent with (a).

## 2. Flags (all `-Dnestworld.compatAe2.*` unless noted; default OFF unless noted)

| flag | what it does / guards |
|---|---|
| `gridWorker` | grid phases on the domain worker (G1); planes / spatial IO deny the grid (`GridWorkerEligibility`) |
| `gridOwnership` | model A claims (participants owned by the ae2 domain) |
| `overlapStart` | START phases submitted to the domain, one END barrier per tick (worker overlaps MAIN's level ticking) |
| `asyncMainService` | MAIN-serviced device ticks queued for MAIN, worker does not wait (owner option B; device tick ≤1 tick later — accepted by owner) |
| `craftCalcOffMain` | crafting calculation start requested by a MAIN-serviced device runs on the grid's worker |
| `craftCalcDedupe` (+`craftCalcCensus`) | identical same-tick missing-items calculations share one plan (verify 1/64) — LIVE since 2026-11-30 |
| `pYieldUs` | P(G) yield points inside long phases |
| `nestworld.domains.exclusiveFirst` (Core 553) | exclusive domain jobs before owned ones |
| `guardLocalLocks` | storage-bus targets: own lock per inventory instead of P(G) |
| `interfaceLocalLocks` | interface inventories: own lock; wake/sleep/alert from foreign threads via `DeferredTickOps` |
| `inlineUnownedGrids` | grids that are not owned and share no claimed host run inline on MAIN without awaitAll |
| `transitCrafting` | export buses with crafting card / craft-only / pending jobs use transit; crafting attempt counts as work (CRAFT-MOD fix e3903edc2) |
| `lateStorageBus` | storage bus whose target chunk is below FULL: MAIN-serviced while below FULL, rest of grid on worker (d91d7334a) |
| `ifaceBatchLock` | Forge `insertItemStacked` into an AE2 interface holds the interface local lock once |
| `guardLockField` | interface inventory caches its local lock in a field (no map probes per guarded call) |
| `blockCallbackSync` | cable-bus neighbour callback for a host of a worker-owned grid runs inline under P(G) when that is safe (covers only MAIN emitters, ~39 %; superseded by the queue) |
| `blockCallbackQueue` | BLOCK callbacks for hosts of worker-owned grids: per-grid FIFO drained at the outer start of the grid's next phase under P(G), before any device tick; MAIN drains a grid no longer owned; revalidation by host lifecycle only |
| `soulAdapter` | storage bus on an IF Souls laser base: facade ops are synchronous MAIN calls; accepted only when the laser base's domain is MAIN (replaces TEST-ONLY `unpinTestCoveredTypes`) |
| `guardNegCache` | (perf, in test) "not guarded" cached on unregistered interface inventories; volatile anyGuarded |
| `unpinTestCoveredTypes` | **TEST-ONLY** (rig): treats named class-2 target types as covered. The rig uses `industrialforegoingsouls:soul_laser_base` — without it grid #1 is refused. NEVER on live; a real adapter is required |
| census (read-only): `ifaceFlowCensus`, `craftCalcCensus`, ownedBlockCallbacks census (always on in model A) | |

## 3. Exact refusal conditions (grid stays B)

`GridOwnership.compute` returns a refusal when any of:
1. a block host not on the NO-TOUCH allowlist and not MAIN-serviced;
2. an interface inventory that cannot be registered for guarding;
3. a touching part facing a chunk that is not FULL — except a `StorageBusPart` with `lateStorageBus` (MAIN-serviced while
   below FULL); NO-TOUCH parts, empty sides and MAIN-serviced parts are skipped;
4. an adjacent class-2 BE that is not: another grid's host, a claim-safe group, MAIN-serviced, a guarded Sophisticated /
   backpack handler (storage bus / AdvancedIOBus), a guarded tank (waste barrel / evaporation valve / fluid laser base),
   a chemical P2P input, a transit-safe bus target, or a TEST-ONLY covered type ("uncovered class-2 ingress");
5. a claim-safe group member missing;
6. more than `ownershipMax` (50 000) participants;
7. at run time: a bus config change that the transit refuses (op skipped + demotion — see open items), a late storage
   bus target chunk becoming FULL again (that phase B, recompute).

Also not on the worker at all: grids with planes / spatial IO (`GridWorkerEligibility.DENY`).

## 4. What is proven (rig WP3B, Core 553, Dimensional Pockets compat jar; dirs under /root/airis-2026-10-25/WP3B-MINING-20261111)

| claim | label | evidence |
|---|---|---|
| CME in model A came from AE2's static `Grid.ITERATION_BUFFER` / `GridEventBus.EVENTS`; per-thread buffer fixes it | CONFIRMED | comparison-20261130-190023 (CME 0, was 6) |
| Grid #1 non-engagement = nether storage bus facing a chunk below FULL (host and target in the same not-FULL chunk) | CONFIRMED | comparison-20261130-221357 / -222109 (V1/V2), -234914 (pZ3-A, mounted target) |
| LATE-STORAGE-BUS keeps grid #1 claimed through FULL → below FULL → FULL, only that bus MAIN-serviced | CONFIRMED (forced) | T1-A comparison-20261201-010602 vs negative control T0-A -011441 (refused in the same state) |
| ... and in a natural occurrence | CONFIRMED | pZC4-A comparison-20261201-021335 (acceptedMounted=1, returnedFull=2) |
| Model A engages 5/5 | CONFIRMED | pairs-ZC (comparison-20261201-012302 … -023842), pairs-H (see AGENT-LOG) |
| CRAFT-MOD: transit crafting buses now request crafting at pinned cadence | CONFIRMED | MCT calcs V3-A 2912 (no fix) → X1-A 10866; B 10336 (comparison-20261130-222825 / -225837 / -223531) |
| Interface lock fast paths cut MAIN samples in the MM-port→interface path ~half | CORRELATED (single runs) | V3-A vs X1-A JFR: PortAutoIO 4767 → 2480, ChestGuard.enter 2525 → 627 |
| Soul laser storage bus served by a real adapter (no TEST-ONLY flag) | CONFIRMED | S1-A comparison-20261201-100047 (grid #1 CLAIMABLE, refusedOps 0) |
| BLOCK callbacks of owned hosts were applied after the next grid phase had started (ordering difference) | CONFIRMED | G1-A comparison-20261201-094252 (late 750,167 / 751,585) |
| BLOCK-CB-QUEUE delivers them before the next phase's device ticks | CONFIRMED | Q1-A comparison-20261201-101130 (onTime 721,290 / late 11), negative control G1-A |
| LATE-STORAGE-BUS together with BLOCK-CB-QUEUE + soul adapter (final flag set), forced scenario | CONFIRMED | T2-A comparison-20261201-110519 (acceptedMounted=2, returnedFull=2, grid #1 4081 CLAIMABLE, drainedMain 12, stale 0) |
| BLOCK-CB-QUEUE first version could hang (world read on the domain thread) — fixed 137e899e5 | CONFIRMED | pH2-A comparison-20261201-103948 INVALID-stop-hang (stack: OwnedBlockCallbacks.drain → getBlockEntity → getChunk join) |
| Interface item flow per tick A vs B | UNKNOWN | chain-C: pair 1 A −9.6 %, pair 2 A −0.3 % (whole-run counters) |

Final pair series and soak: see §8.

## 5. What is NOT proven / open

1. **Unguarded access in all runs before S1-A**: `unpinTestCoveredTypes` WAS read (GridOwnership.TEST_ONLY_COVERED) and let the
   worker touch the soul laser base without a guard. Results before 2026-12-01 10:00 include that race window (validity 0).
2. **Core worldOps deferral** (`ExecutionDomains.domainNeighbor` / `domainSetBlock`): every neighbour / comparator notification
   from a domain thread is applied later on MAIN. A worker insert into a chest updates comparators and the neighbouring
   cable buses after the phase instead of synchronously (stock). BLOCK-CB-QUEUE restores the order relative to the NEXT phase
   only. This is a Core-level ordering difference (see §6).
3. **overlapStart**: the worker's END phase of tick T runs concurrently with MAIN's BE phase of tick T+1. Mapping "END phase T ≙
   stock grid tick T" keeps AE2-vs-world order for callbacks, but device code that READS world state during the phase sees a
   world that is partially in T+1. Owner decision (same class as the accepted async MAIN device ≤1 tick).
4. **DeferredTickOps / asyncMainService**: wake/alert and MAIN-serviced device ticks may run up to one tick later (owner accepted
   asyncMainService; DeferredTickOps documented as ≤1 tick).
5. **Runtime coverage violation**: a bus config change that the transit refuses skips that op and demotes the grid (counted
   `ownedInlineRefused`); a skip is a deferral — must be 0 on live or replaced by a MAIN hop.
6. **MainService refusals** (kernel section) answer "nothing moved" for that op — counted, must be 0.
7. Planes / spatial IO: grids with them never run on the worker (stay B under the pin). Pin-free mode (§1a b) unsolved.
8. Interface flow parity (UNKNOWN, see §4).
9. Other grids on the live pack: only the rig pack was measured; the live world may contain uncovered class-2 targets.

## 5a. Residual timing differences of model A — for the owner to accept or reject (each item: what a player could observe)

| # | difference | size | what a player could observe | status |
|---|---|---|---|---|
| T1 | overlapStart: the worker's END phase of tick T (AE2 device ticks) runs concurrently with MAIN's block-entity phase of tick T+1 | AE2 device code reads world state that may already be partly T+1 | an AE2 bus/interface reacting to a machine's output one tick earlier or later than on pinned AE2; no item can be lost or duplicated (all transfers go through owner-executed transit / guards) | **ACCEPTED by the owner 2026-12-02 ~08:10 ("Так" to the lead's question)** |
| T2 | DeferredTickOps: wake/sleep/alert of a worker-owned device requested by another thread are applied at the grid's next phase | ≤ 1 tick | an interface/bus fed by a pipe may start working one tick later | **ACCEPTED by the owner 2026-12-02 ~08:10 ("Так" to the lead's question)** |
| T3 | asyncMainService: MAIN-serviced device ticks (pattern providers, crafting-card interfaces, …) run on MAIN up to ~1 tick after their due tick | ≤ 1 tick | crafting pushes / pattern provider output one tick later | **ACCEPTED by the owner 2026-12-02 ~08:10 ("Так" to the lead's question)** |
| T4 | Core worldOps: neighbour/comparator notifications caused by worker-side inventory changes are applied on MAIN after the phase (Core ExecutionDomains.domainNeighbor) | ≤ 1 tick | a comparator next to a chest that AE2 fills updates its redstone one tick later; a cable bus next to it sees the change at the next phase (BLOCK-CB-QUEUE) | **ACCEPTED by the owner 2026-12-02 ~08:10 ("Так" to the lead's question)** |
| T5 | BLOCK-CB-QUEUE: cable-bus neighbour callbacks of owned hosts are delivered at the start of the next phase (98.5 % same tick, max 1 tick, PL2-A) | ≤ 1 tick | a storage bus re-scans a newly placed chest one tick later; an IO bus in redstone-pulse mode fires one tick later | **ACCEPTED by the owner 2026-12-02 ~08:10 ("Так" to the lead's question)** |
| T6 | LATE-STORAGE-BUS: while its target chunk is below FULL, that storage bus ticks on MAIN for the worker | none (same code, same thread kind as pinned) | nothing | — |
| T7 | CHEM-P2P-LANE (flag, untested): chemical P2P tunnel tax debited at the grid's next phase | ≤ 1 phase, energy only | grid energy display differs by the tax of one tick; transfers unchanged (AE2 ignores the tax result) | pending test |
| T8 | inline-refused bus ops (`ownedInlineRefused`) and MainService refusals (`refusedOps`) skip one op | one op | one missed bus operation | gate: must stay 0 (0 in every run) |

## 6. Core proposals (not implemented — no Core edits in this work)

Restated as an amendment to the DRAFT contract `docs/contracts/ExecutionDomainPrimitive.md` (`net.nestworld.modapi.domain`)
in **docs/contracts/ExecutionDomainKeyed-PROPOSAL.md**. Summary:
- **Keyed handle** (`openKeyed(name, parallelism)`, `submit(key, levels, job)`): guarantee 1 (exclusion) is aggregated
  over keys per level; guarantee 2 (acting-main lease) is per job and never covers another key's claims; guarantee 3 adds
  "no job waits for another key"; guarantee 4 unchanged (`parallelism=1` must equal today's handle). FIFO becomes per key;
  claims, the ownership barrier and diverted ticks become per key.
- Addon preconditions (before any Core work): MainService per requesting key; `isWorkerThread` by handle not by thread
  name (17 sites); barrier logic per level; cross-grid tryLock policy (lock order or measured miss ≈ 0); census of addon
  statics.
- **CORE-WORLDOPS-SAME-DOMAIN**: apply neighbour notifications inline when every reached BE is owned by the current key.
- **Phase-start hook** (`onJobStart(key, hook)`) so the addon's per-grid queues do not need GridPhaseGate patches.
- The residual timing list T1–T8 classified as execution-path timing vs. ordering guarantees (§5 of the proposal).
- Contract evidence gap found on the way: guarantee 2 says an unloaded chunk read on a domain thread is "empty, never a
  blocking hop"; pH2-A (2026-12-01) blocked in `ServerChunkCache.getChunk` from the AE2 domain thread for a position
  outside the job's lease — the rule must hold for every level a domain thread touches.

## 7. Release checklist before the live server may run model A (owner "так" required for every live step)

1. Live-pack coverage census (read-only on a COPY of the current live world): every grid CLAIMABLE or deliberately B;
   list of refusals with reasons; no TEST-ONLY flag in the JVM args (`unpinTestCoveredTypes` empty — check
   `soulAdapter{… testOnlyCovered=[]}` in `nwcompatae2 gridcensus worker`).
2. Rig proof series on the final jar: 5 alternating pairs, every run valid (worker/tick > 0 in A; job failed 0, watchdog 0,
   CME 0, recursive 0, commit failures 0, dedupe/bePolicy mismatches 0, `refusedOps` 0, `kernelRefused` 0,
   `ownedInlineRefused` 0, BLOCK-CB-QUEUE `late` ≈ 0, stale 0), MCT calls A ≈ B.
3. Soak ≥ 60 min of server time in model A: no errors, worker/tick stable, heap stable, pending queues 0 at the end.
4. Conservation fixtures pass on the final jar (`--modes chestguard`, `emptycfg`, `transitfx`: invariant 0).
5. Owner decisions recorded: overlapStart ordering (§5.3), DeferredTickOps / asyncMainService ≤1 tick (§5.4), the pin stays as
   fallback (§1a a) or pin-free work is commissioned (§1a b), CORE-WORLDOPS-SAME-DOMAIN (§6).
   **Recorded 2026-12-02 ~08:10: the owner accepted the residual timing differences T1–T5 (§5a) — "Так" to the lead's
   question.** Milestone 1 may go to the owner's server once the release gate (§15) is complete.
6. Backup + rollback text as for every live deploy (AGENTS.md); 0 players or announced; restart via systemctl.

## 8. Final series (filled when done)


### pairs-J (cand-0.9.8zj, commit 137e899e5 source; drv2 = soulAdapter, no TEST-ONLY flag; A also blockCallbackQueue) — 2026-12-01 11:13–12:44

All 10 runs valid (job failed 0, watchdog 0, CME 0, recursive 0, commit failures 0, dedupe/bePolicy mismatches 0, INVALID files 0,
kernelRefused 0, refusedOps 0). A: worker 24.5–28.9 ms/tick, grid #1 CLAIMABLE 5/5; pJ2-A hit the late storage bus naturally
(acceptedMounted 1, acceptedNull 2, returnedFull 2). BLOCK-CB-QUEUE invariant `queued = drainedPhaseStart + drainedMain + stale +
pending` exact in all five A runs, stale 0.

| median | A | B | Δ |
|---|---|---|---|
| TPS | 20.06 | 19.54 | +2.7 % |
| MAIN cpu ms/tick | 35.7 | 47.7 | −25.2 % |
| MSPT avg | 36.6 | 41.6 | −12.0 % |
| MSPT p95 | 53.7 | 71.9 | −25.3 % |
| MultiCraftingTracker calcs | 13818 (12174–14884) | 11699 (10304–16677) | ranges overlap |

Evidence dirs: comparison-20261201-111340 (1B), -112145 (1A), -113000 (2A), -113952 (2B), -114858 (3B), -115925 (3A), -120851 (4A),
-121715 (4B), -122621 (5B), -123533 (5A). TPS is capped at 20 on this rig: MAIN cpu and MSPT are the discriminating metrics.
Label: STRONGLY INDICATED (5/5 pairs same direction for MAIN cpu and p95; noisy shared host).

### Block callbacks / formation-plane loop (goal 2)

Mechanism census (owned hosts = hosts claimed by a worker-owned grid): ~720–900 k cable-bus neighbour callbacks per 180 s,
emitters MAIN ~39 % / region threads ~61 % (G2-A). Without the queue 99.8 % were applied after the grid's next phase had
started (G1-A comparison-20261201-094252). With `blockCallbackQueue` they are applied at the start of the next phase, before any
device tick (Q1-A -101130: onTime 721,290 / late 11). Accounting invariant per run
`queued = drainedPhaseStart + drainedMain + stale{hostRemoved, aeLifecycleRemoved} + pending` = exact in every A run of pairs-J,
the soak and PL2-A (stale 0 everywhere). Delivery latency emit→drain (PL2-A -141624): 0 ticks 98.5 %, 1 tick 1.5 %, max 1 tick.

Stale reasons: a callback whose host was removed before the drain is dropped. Stock AE2 would have run it while the host was
alive; for most parts the effect dies with the host, but an IO bus in redstone-pulse mode does work inside onNeighborChanged.
NOT provably a no-op → gate: stale must be 0 (it was 0 in every run); a removal-time drain is the fix if it ever is not.

Formation / annihilation plane loop (island v1 repro rebuilt at overworld -10,250,60: annihilation plane down, formation plane
west, filter cobblestone priority 10, storage bus → barrel, creative energy cell):

| run | config | T = cobblestone samples | barrel | verdict |
|---|---|---|---|---|
| PL3-U -142530 | pinned B + `/nestworld unpinmod ae2` (DEGRADED) | 0/24 | 1 | REJECTED (island bug reproduced) |
| PL4-AU -143413 | model A + `unpinmod ae2` | 0/24 | 1 | REJECTED |
| PL2-A -141624 | model A (pin kept as fallback) | 24/24 | 0 | placed (plane grid is never on the worker: `lastDenied=AnnihilationPlanePart`, runs on MAIN) |
| PL5-B -144257 | pinned B (stock reference) | 24/24 | 0 | placed |
| PL6-A -145136 | model A | 23/24 (one between-tick sample AIR, then placed) | 0 | placed |
| PL7-B -150032 | pinned B, STONE seed | 20/24, then AIR | 0 → 1 at ~60 s | first cycle placed; stock itself rejects once after ~60 s |
| PL8-A -150912 | model A, STONE seed | 24/24 | 0 | first cycle placed (stone harvested → cobblestone placed) |
| PL9-U | pinned B + `unpinmod ae2`, STONE seed | 0/24 | 1 | first cycle REJECTED |

Conclusion: the formation-plane bug is a property of UNCLAIMED grids whose hosts are off MAIN (pin-free / DEGRADED). Planes
never run on the worker in model A, so the queue is not what keeps them correct — the pin is. For worker-owned grids the
queue restores "callback before the next device tick"; same-phase delivery for owned hosts would be needed only if planes
(or another part whose flag is cleared by a neighbour callback and read in the same tick) were admitted to the worker.

## 9. Roadmap toward pin-free, not-single-thread AE2 (owner direction 2026-12-01)

Owner: the direction is "maximum independence from one thread" (no pin, and not one serial worker either), reached
gradually: every stage below is a separately shippable milestone with its own measurable gain. Nothing here beyond
milestone 1 is implemented. Ordering = gain per effort as far as it is known today; sizes are rough (S ≤ 2 days, M ≤ 1
week, L > 1 week of agent work incl. rig proof). "Unknown" means unknown.

Where MAIN time goes today (rig, copy of the live world, MAIN samples attributed to the outermost frame of a pinned
namespace, tools/NsAgg.java; pinned B pJ1-B -111340 / model A pJ1-A -112145): ae2 47.9 % → 21.8 %, mekanism 10.4 % →
14.1 %, every other pinned AE2-ecosystem namespace < 0.5 % outer (extendedae 1.1–4.9 % inclusive, advanced_ae 0.9–2.4 %,
crazyae2addons 0.6–0.8 %). The rig is one base; the owner's server may differ — re-measure there read-only first.

### M1 — model A with the pin kept as fallback (THIS WORK, release candidate)
- Independent of MAIN: the tick of every claimed grid (rig: 30 of 31 grids, grid #1 = 4,018 nodes) on the ae2 domain thread.
- Gain: MAIN cpu −25 % (pairs-J), p95 −25 %.
- Proof: §4, §8, conservation ledger (0.10.0e), heap/outlier/Core-569 checks (see report).
- Remaining for release: §7 checklist.

### M2 — claim the remaining refused grids (small, per adapter) — S each
- What: adapters for the refusal reasons seen on the live pack (rig: storage bus → fission reactor port, condenser,
  barrel on small grids; MM item/fluid port inputs via export buses on small grids). Each adapter = same patterns as now
  (MAIN-serviced facade / guarded inventory / transit).
- Gain: small on the rig (refused grids are tiny); unknown on the live pack — run the coverage census read-only there.
- Proof: coverage census (`gridcensus coverage`) shows the reason gone; pairs.

### M3 — unclaimed grids off MAIN safely (the island-bug class) — L
Needed before the AE2 pin can go, because every grid model A refuses would otherwise run in "DEGRADED" mode (grid on MAIN,
hosts on region threads) where PL3-U / PL4-AU reproduce the formation-plane rejection.
1. NetworkStorage ingress serialised for every grid (today only claimed hosts' accessors take P(G) / local locks):
   extend the ingress mixins from "worker-owned grid" to "any grid whose hosts are not all in the caller's domain".
   Proof: island repro + chestguard fixture on an unclaimed grid. Size M.
2. BLOCK callbacks for unowned hosts: deliver in the producer's exclusion. Recommended: when the producer thread holds
   (or can tryLock) P(G) of the host's grid, run the callback inline (BLOCK-CB-SYNC generalised, which already handles MAIN
   emitters safely); otherwise queue it to the grid's next phase start (BLOCK-CB-QUEUE generalised). Size M.
3. World-touching parts (formation / annihilation planes, spatial IO, buses on world blocks): today they keep the grid
   off the worker (GridWorkerEligibility.DENY). Options:
   a. Owner packets with same-tick completion: the plane's world op (place / break) is sent to the target position's
      owner thread and the plane waits for the answer inside its own device tick. Simple to reason about; costs a
      cross-thread round trip per op and needs a no-deadlock proof (owner never waits for the grid).
   b. Run the plane's placement on the target's owner thread with the grid lock held (the owner takes P(G) for the
      duration of the op): one thread does both world and network side, like stock AE2. Stock-equivalent ordering
      (the neighbour callback that clears the plane's `blocked` flag runs inside the same op); needs the owner to be
      allowed to take P(G) (MAIN can today; region threads need the same no-wait rule as MainService).
   c. MAIN-serviced planes (like pattern providers): the plane device tick runs on MAIN for the worker; network side
      under P(G). Smallest change, keeps planes on MAIN (no MAIN gain for them).
   Recommended order: (c) first (S, unblocks claiming grids that merely CONTAIN a plane), then (b) for planes that are
   hot on the owner's server (M). (a) only if (b) cannot meet the no-deadlock rule.
   Proof per option: the rebuilt island loop (PL-set: pinned / model A / unpinned), first-cycle placement with stone seed,
   over ≥ 20 cycles, plus ledger 0.

### M4 — per-grid parallelism instead of one serial ae2 worker — L (Core + addon)
Today all claimed grids of all bases run on ONE domain thread (NestWorld-Domain-ae2); the bottleneck moved, it did not
disappear (worker 23–29 ms/tick on one base). Core proposal for a Core agent (no Core edits were made here):
- API: `ExecutionDomains.registerKeyedDomain(String name, int threads)` returning a handle with
  `submitKeyed(Object key, Set<ResourceKey<Level>> levels, Runnable job)`: jobs with the same key run in FIFO order on one
  thread at a time; different keys may run concurrently on a bounded pool. Key = grid identity (the addon passes the Grid).
  Ownership claims stay per domain; `isDomainThread()` becomes "any thread of the keyed pool"; add
  `currentKey()` so the addon can tell which grid the current thread serves.
- Invariants: (1) one key never runs on two threads at once; (2) a job of key K only touches positions claimed for K
  (claims become per key, not per domain — `claim(handle, key, dim, pos, type)`); (3) MAIN waits (beforeBlockEntities /
  awaitLevel) wait for all keys of that level; (4) flushDiverted delivers diverted ticks per key, not one job per level.
- Files: src/main/java/net/nestworld/region/ExecutionDomains.java (Domain.loop → per-key queues + pool; flushDiverted;
  await), the claim map (per key), DomainTickMetrics (per key).
- Addon changes FIRST (they block M4, independent of Core):
  1. MainService.call assumes one serial worker (await skip, "current grid" ThreadLocal is fine, but the MAIN-side
     service loop and delegation assume one parked requester) → make it per requester.
  2. 17 `isWorkerThread` sites test the thread NAME "NestWorld-Domain-ae2" → use the Core handle (`isDomainThread`).
  3. Cross-grid access: today two grids never run concurrently on the worker; with a pool, cross-grid tryLock misses
     (PLocks.crossGridTryLockMiss → neutral answer) grow. Needs measurement and possibly a lock-order rule by grid id.
  4. Unaudited addon statics: every static mutable in the addon (counters are LongAdders; caches like
     GridOwnership.CACHE (MAIN only), CraftCalcDedupe EPOCH, DeferredTickOps QUEUE, OwnedBlockCallbacks PENDING,
     GridIterationBuffer per thread) must be audited for multi-worker use. Size M.
- Proof: two bases on the rig (or the live-world copy with ≥ 2 large grids), keyed pool on, worker time split across
  threads, ledger 0, validity 0, pairs vs single worker.

### M5 — remove the pins (per namespace) — after M3 (+M4 for gain)
What still needs MAIN after M3/M4 for the 19 pinned namespaces of the owner's server (rig attribution above):
| namespace | MAIN share on the rig (outer / incl) | why pinned / what is needed before unpinning | priority |
|---|---|---|---|
| ae2 | 47.9 % (B) → 21.8 % (A) | M3 (unclaimed grids), planes, crafting CPUs MAIN-serviced | 1 |
| mekanism | 10.4–14.1 % | NOT AE2: pinned for its own races (registry race, flowingStacks, network writes into machine tanks — memory: mekanism-unpin-audit). Separate milestone with its own audit; biggest non-AE2 item | 2 (separate track) |
| extendedae + expatternprovider | 1.1–4.9 % incl | interfaces/pattern providers already covered in model A (guarded / MAIN-serviced); wireless connector/hub deferred | 3 |
| advanced_ae | 0.9–2.4 % incl | AdvancedIOBus / AdvPatternProvider adapters exist for claimed grids; quantum computer (crafting CPU) audit | 4 |
| crazyae2addons | 0.6–0.8 % incl | research units / entropy cradle adapters exist; audit for unclaimed grids | 5 |
| botania, botanicalmachinery, botanicalextramachinery, mythicbotany, libx | ≤ 0.4 % each | pinned for LibX BlockEntityUpdateQueue CME (2026-11-13), not for AE2 — separate audit | 6 |
| megacells, mae2, ae2omnicells, aeallpattern, appflux, neoecoae, packagedauto | ≤ 0.1 % | cell / pattern types inside AE2 code paths; appflux FE distribution already MAIN-serviced | 7 |
| molecularmanipulator | not on the rig | unknown | ? |
Proof per namespace: unpin on a rig/clone copy, island-style repro for its world-touching devices, ledger 0, validity 0.

### Residual timing differences
See §5a (T1–T8, each with what a player could observe).

## 10. Release note — milestone 1 (model A, pin kept as fallback)

**Requires:** Core ≥ 47.4.569 (contains fdfc73717 lease-holder CCE fix, e973eeee9 BEPOLICY-002, 76168a0e5 exclusiveFirst),
addon nestworld-compat-ae2 0.10.0 built from ae2-next ≥ eec9e5521 = cand-0.10.0k or later (contains 9f9f1cd63, the
import-cursor LOSS fix, and eec9e5521 IFACE-PART-GUARD, the unguarded interface-part race; earlier model-A builds lose or
may duplicate items), the existing AE2-ecosystem pins unchanged (they hold every grid model A refuses). The rig
instrumentation added later (ef57b8c16: WRITE-DETECTOR, CRAFT-LEDGER, crafting load) is flag-gated and off by default.

**JVM flags to add** (on top of the current live set, which already has busTransit, busImportCursor, sophExtractIndex,
machinesMemo, craftCalcDedupe …):
```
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
Never on live: `unpinTestCoveredTypes`, `testTransitLoseOne`, `testIfaceLoseOne`, `testNoIfacePartGuard`, `testCraftLoad*`,
any `*Fixtures`, `guardNegCache` (no effect), `blockCallbackSync`, `chemP2PLane` (untested). Rig instruments, not for live
(cost on every inventory write): `writeDetector`, `ifaceLedger` (also enables CRAFT-LEDGER / craft-push census).

**First hour — what to watch** (RCON, read-only):
| command | expected |
|---|---|
| `nwcompatae2 gridcensus worker` | `worker/tick … mean` > 0 (rig 23–29 ms); `ownedGrids` ≈ number of claimable grids; `transitLedger{… invariant(in-out-held)=…}` small and not growing (mid-run value is a live snapshot; the exact check is the `CONSERVATION at stop` line in latest.log at the next stop: must be 0); `terminalHeldRescued(must be 0)=0`; `queue{… stale=0 …}`; `mainService{… kernelRefused(must be 0)=0 … refusedOps=0}`; `inlineRefused(must be 0)=0` in `nwcompatae2 bustransit` |
| `nwcompatae2 gridcensus coverage` | which grids are refused and why (expected on the rig: fission reactor port / condenser / barrel on small grids) |
| `nwcompatae2 netdiag <x y z>` (a host of the big grid) | `modelA{ownedByWorker=1 …}`, `gridThread NestWorld-Domain-ae2`, no `GRID_NOT_ON_WORKER` |
| `forge tps`, latest.log | no `ConcurrentModificationException`, no `job failed`, no ServerHangWatchdog, no `bus transit commit step failed` |
| crash-reports/ | nothing new |
| `grep -c "extraction mismatch" logs/latest.log` | 0 — AE2's own `GenericStackInv simulation/modulation extraction mismatch` warning was the only visible symptom of the IFACE-PART-GUARD race (12 / 21 model-A runs before the fix, 0 pinned, 0 after) |

**Kill switch / rollback:** stop the server (systemctl), remove `-Dnestworld.compatAe2.gridWorker=true` and
`-Dnestworld.compatAe2.gridOwnership=true` (the other model-A flags then have no effect), start again — same jar, plain pinned
behaviour (this is exactly the "B" configuration of every rig pair: pinned + craftCalcDedupe, ledger exact). There is no
runtime switch; the flags are read at startup (mixin plugins).

**When a grid is refused** (stays on MAIN under the pin): see §3 — a block host or part that touches a neighbour type without
an adapter, an unguardable interface inventory, a touching part facing an unloaded chunk (except storage buses: late-bus
rule), > 50 000 participants, planes / spatial IO in the grid (never on the worker). Refusals are visible in
`gridcensus coverage` and `netdiag` (`ownershipVerdict`).

**Proven on the rig (0.10.0k+; §11, §11a–c):** bus transit ledger exact (0 since 0.10.0e, control detected); interface
ledger over all ~980 GenericStackInv exact in A and B (incl. pattern-provider return injections; control detected);
crafting CPU ledger exact under a sustained crafting load (≈ 320 jobs / 180 s, 8 CPUs, MM / Mekanism / ExtendedAE /
packaged / HNN routes; no short delivery, no cancelled job, A ≈ B per tick); WRITE-DETECTOR: 0 MAIN⇄worker conflicts and
0 overlaps in A, 1254 with the IFACE-PART-GUARD hole re-opened.
**Not proven / uncovered:** (1) G1 model-B phases on the worker are serialised against MAIN's BE phase by Core's
acting-main lease only; MAIN work outside the BE phase (ServerTickEvent handlers, packets) is covered empirically
(detector) not by construction; (2) inventory classes outside the instrumented set (custom IItemHandler / tank
implementations that do not extend Forge ItemStackHandler / FluidTank) are invisible to the detector; (3) read-only
races (worker reads while MAIN writes config/upgrade/cell inventories from GUIs) are not detected (write detector);
(4) no ledger on soul adapter ops and chemical P2P forwarding; (5) region-thread vs AE2-phase writes exist in pinned mode
too (§11b finding) — not changed by model A; (6) crafting on the rig uses fixture-placed CPUs (the owner's CPUs are not
in the rig's loaded area). Residual timing differences: §5a (owner decision on T1–T5 pending).

## 11. Item conservation — what is covered (2026-12-01)

**Finding.** Every model A run before addon 0.10.0e lost items while all validity counters read 0: the transit ledger
(in − out − held) was 607 (CV1-A), 894 (CV2-AL minus the 1 test unit), 337 (chestguard fixture run), 759 (emptycfg run),
2185 (LK1-A) units per run, out of 4.0–5.2 M units moved by transit per 180 s window (≈ 0.01–0.05 %). Named items from
the records that terminated while still holding: 36 Prismalium Ingot (import into an Evolved Mekanism alloying factory
neighbour), 45 + 30 Terrasteel Essence and 6 Fertilized Essence (entangled:tile). The rest vanished after the record had
terminated (no per-item breakdown). Pinned mode was exact in every run (282,072 / 238,688 / 240,480 / 230,864 units).
Cause: BusImportContinuation.onReady set `ready=true` before running the owner-side import suffix (model A only); the
worker's commit pass could finalize the record while MAIN still extracted into it. Fixed in 9f9f1cd63 (+ safety net
`terminalHeldRescued`). After the fix: invariant 0 in every run (A and B), and the TEST-ONLY one-unit loss is detected
(invariant 1 + per-record census names the record).
Shipped versions: live 0.9.7 / 0.9.13 contain the same ordering, but `gs.workerOwned` is only set by grid-worker
promotion (flags gridWorker + gridOwnership), which live does not run — the suffix then runs on MAIN inside the commit
pass (same thread). Not affected.

**Covered by a counter:** bus transit (import/export records; ledger exact at stop, gate 0); BLOCK-CB-QUEUE callbacks
(queued = drained + stale + pending, not items); harness fixtures chestguard / emptycfg (station-local inventories).

**Not covered (stock AE2 code under P(G) / local locks, no ledger):**
| path | volume on the rig | existing counter |
|---|---|---|
| pipes / MM ports → AE2 interface inventories; interface tick on the worker pushes to the network | ≈ 30 k items / tick (ifaceFlow census, insert side only) | ifaceFlowCensus (one side only) |
| MAIN-serviced device ticks (pattern providers, crafting-card interfaces, …), AsyncMainDevices | unknown | none |
| crafting CPU pushes / crafted-item inserts | unknown | none |
| soul adapter ops (MAIN calls) | small | none |
| chemical P2P forwarding | ~10 k ops / 180 s | none |
| NetworkStorage insert/extract by any accessor | all AE2 traffic | none (stock AE2) |
Cheapest extension for the largest (interfaces): an interface ledger in the existing guard wrappers of GenericStackInv —
count per interface inventory external insert / extract (by caller thread kind) and the interface's own network moves
(InterfaceLogic push / pull), and compare with the stored-amount delta at stop: Δstored = in − out. Uses the wrappers that
already exist (no new hot-path hook), exact at quiescence like the transit ledger. Size S–M.

## 11a. Interface ledger (IFACE-LEDGER, flag `ifaceLedger`, rig only) and the second model-A finding (2026-12-02)

**Finding (model A only, fixed in eec9e5521, cand-0.10.0k).** An ExtendedAE Oversize Interface *part* was written
concurrently by the ae2 worker (interface tick, `InterfaceLogic.tryUsePlan:427` returning surplus: network insert 5, then
`storage.extract(slot, 5)`) and MAIN (curvy_pipes `ItemInv$Cap.insert` from `CommonHandler.onTick`), with no lock held by
either (IJ1-A writer ring: `ae2 d=-5 | MAIN d=+5 | ae2 d=-5 | MAIN d=+5`, `held=nolock`). Symptoms: AE2's own
`GenericStackInv simulation/modulation extraction mismatch: canExtract=5, reallyExtracted=0` in 12 / 21 model A runs and
0 / 19 pinned runs (rig history), and in 2 / 3 runs of IJ (cand-0.10.0j); the per-inventory invariant
`claimed − stored` was +5 in IJ1-A and IJ2-A (5 units = one stack of kubejs:fake_philosophers_stone; the network had
already received the 5 when the extract returned 0 → duplication of up to 5 per occurrence, CORRELATED). Cause:
`GridOwnership` registered interface parts with ChestGuard only inside the neighbour scan, after the
`typeOf(neighbour) == null → continue` filter; a part facing an untyped neighbour (a curvy pipe) or air stayed
unguarded while its tick moved to the worker. Fix: every interface part of a claimed part host is registered before the
neighbour scan. Pinned (B) is not affected (all writers on MAIN). Live 0.9.x is not affected (no worker promotion).

**Ledger definition.** Per GenericStackInv: claimed = Σ results of outermost API writes (insert/extract MODULATE,
setStack, clear, readFromTag); stored = array sum; observed = measured write deltas (instrument self-check). Invariant
claimed − stored = 0 at stop; validity field `ifaceLedger=<claimed−stored>/<observed−stored>`, non-zero ⇒ INVALID.
Listener re-entrance (onChange → updatePlan → network → same inventory) is its own logical operation (fresh context).
Per-call census (`callMismatches`, stack + last 6 writers with thread/lock state) names any inventory changed by
someone else during an outermost call.

**Proof (cand-0.10.0k, tmpfs world, QUIET host).**
| run | mode | transit ledger | ifaceLedger | callMismatches | AE2 mismatch warnings | evidence |
|---|---|---|---|---|---|---|
| IK1-B | pinned | 0 | 0/0 (977 inv.) | 0 | 0 | comparison-20261202-025427 |
| IK2-A … IK2e-A | model A ×5 | 0 | 0/0 | 0 | 0 | -030255 -031120 -031936 -032801 -033628 |
| IK3-AL | A + TEST lose-one | 0 | 1/1 (detected) | 0 | 0 | -034540 |
| IK4-T | A, forced nether | 0 | 0/0 | 0 | 0 | -035359 |
| IK5-A | A, 30 min soak | 0 at 0/10/20 min and at stop | 0/0 at 0/10/20 min and at stop (980 inv.) | 0 | 0 | -040235 (interface MAIN in 924 M, worker out 891 M) |
Negative control (cand-0.10.0j, same flags, without the fix): IJ1-A 5/5, IJ2-A 5/10, IJ3-A 0/0; warnings 1 / 3 / 0.

**Volume (units per run, counters from server start).** Interface inventories: MAIN in ≈ 197–251 M, worker out
≈ 163–219 M (model A); transit ≈ 4–5 M / 180 s. Crafting CPU pushes: 0 on this world (craftPush census).
**Not ledgered, argued:** MAIN-serviced device ticks (pattern providers, crafting-card interfaces, AsyncMainDevices) —
the same stock code on the same thread kind (MAIN) as pinned; the worker cannot interleave with them because the grid
phase holds P(G) and MAIN services take P(G) (TickManagerServiceMixin.java:196-205; CraftingCpuMainServiceMixin via
MainService.call; AsyncMainDevices.drainOnMain tryLock P(G)). NetworkStorage insert/extract: serialised by
GridWorker.ingress (NetworkStorageGridMixin.java:27-34, GridWorker.java:325).

## 11b. Registration class closed? — WRITE-DETECTOR (runtime) + claim-path table (static) (2026-12-02)

**Runtime detector** (flag `writeDetector`, rig only; glue/WriteDetector.java, cost/mixin/WriteDetector*Mixin.java).
Instrumented mutators (outermost call per thread): AE2 `GenericStackInv` (interface storage/config of AE2 / ExtendedAE /
AdvancedAE / crazyae2 variants, pattern-provider return invs, bus config invs), AE2 `AppEngInternalInventory` (upgrades,
patterns, cells), Forge `ItemStackHandler` + `FluidTank` (most modded machine inventories, Titanium InventoryComponent),
Titanium `FluidTankComponent`, Mekanism `BasicInventorySlot` / `BasicFluidTank` / `BasicChemicalTank`, Sophisticated
`InventoryHandler` (keyed by its storage wrapper, like ChestGuard), vanilla `RandomizableContainerBlockEntity`. Per write:
thread, whether the thread holds the lock ChestGuard serialises that object with (local lock or P(G)), MAIN servicing a
parked worker call, P(G) of the phase grid. Grid-phase windows are taken from `GridPhaseGate.phase` on any thread.
- `CONFLICTS(must be 0)`: an unserialised write by MAIN while the worker's grid phase that wrote the same object runs, or
  the reverse — a pair that cannot exist while AE2 is pinned (one thread).
- `conflictsWithRegionThreads`: the same with a region thread on one side — exists in pinned mode too (MAIN's AE2 phase vs
  the region thread), reported and compared with B.
- `OVERLAPS(must be 0)`: two threads inside a mutator of the same worker-written object at the same instant.
- Negative control: TEST-ONLY `testNoIfacePartGuard` (same jar) re-opens the IFACE-PART-GUARD hole.

| run (cand-0.10.0u, crafting load on) | CONFLICTS | region pairs | OVERLAPS (worker objs) | evidence |
|---|---|---|---|---|
| X1-NC (A, hole re-opened) | **1254, all `OversizeConfigInv`** (detected) | 0 | 0 | comparison-20261202-061900 |
| X2-B (pinned) | 0 (no worker) | 95 (Sophisticated `StorageBlockEntity$1` 93 …) | 0 | -062734 |
| X3-A | 0 | 0 | 0 | -063641 |
| X4-T (A, forced nether) | 0 | 0 | 0 | -064535 (host not quiet: q=False) |
| X5-A (A, 30 min, 51.8 M writes, 2.27 M by the worker) | 0 (also 0 at 0/10/20 min) | 0 | 0 | -065415 |

Earlier detector builds (m–q) used weaker definitions (writers mixed over the whole run, worker-job windows); their
"flags" were attributed with the worker-side context: every worker write into a non-AE2 machine inventory (Mekanism,
HNN, Woot, MM ports, IF, JustDireThings …) happened in **G1 model-B phases on the worker** (`gsWorkerOwned=false`, AE2's
own inline bus path with `why=inlineMainNeighbour / inlineSourceTypeNotLocal`), not in promoted grids.

**Finding for the Core lead (pinned mode, pre-existing, CORRELATED):** in pinned B the AE2 phase on MAIN and the
NestWorld-Region-0 thread write the same Sophisticated chest unserialised (X2-B: 95 window conflicts per 180 s, botany-pot
exporters on the region thread vs AE2 storage-bus inserts on MAIN; WS2-B: 25). In model A the same chests are
ChestGuard-registered (P(G)) and show 0. This is the live configuration today (AE2 pinned, region threads free-running);
no loss was measured (no ledger on Sophisticated), but it is the same race class. Not part of this work.

**Static pass — every claim path and where the inventories it exposes are serialised** (glue/GridOwnership.java):
| claim path (what becomes worker-ticked) | file:line | inventory-bearing objects | serialisation / registration |
|---|---|---|---|
| node host claimed (`put(out,h)`) — every BE hosting a grid node, except MainServiced.HOSTS | GridOwnership.java:108-109 | — (per host below) | — |
| whole-block NO_TOUCH hosts: Drive, ExDrive (cells), Controller, energy cells, CraftingBlockEntity (CPU), AdvCrafting (AdvancedAE), SuperAssembler wall/frame, HybridCore, Quantum bridge, Spatial pylon, Wireless connector/hub, EntropyCradle(+capacitor), ResearchPedestalTop/UnitFrame, EnergyAcceptor, GrowthAccelerator (tick hops to MAIN) | :59-74, :121 | cell invs (AppEngInternalInventory): written by players only (MAIN); CPU inventory (ListCraftingInventory): CPU tick (phase thread) + `insertIntoCpus` via NetworkStorage | cells: not written by the worker (detector: 0 worker writes of AppEngInternalInventory); CPU inv: NetworkStorage ingress takes P(G) (NetworkStorageGridMixin.java:27-34 → GridWorker.java:325), CPU ledger exact |
| whole-block interface (InterfaceBlockEntity, ExtendedAE TileOversizeInterface …) | :117-119 | storage + config GenericStackInv | `registerInterface` → local interface lock (interfaceLocalLocks) |
| interface PART on a claimed cable bus (AE2 InterfacePart, ExtendedAE PartOversizeInterface …) | :130-136 (IFACE-PART-GUARD) and :177-178 | storage + config GenericStackInv | `registerInterface` for every interface part before the neighbour scan (the 0.10.0k fix) |
| crafting-card interface, pattern-provider parts/blocks, molecular assembler, packaged crafters … | MainServiced.java HOSTS/PARTS, GridOwnership :108, :176 | provider return inv, pattern inv, assembler inv | not claimed / device tick served on MAIN (same thread kind as pinned); CPU pushPattern MAIN-serviced (CraftingCpuMainServiceMixin) |
| storage bus → Sophisticated chest / placed backpack | :197-209 | Sophisticated InventoryHandler | ChestGuard.register(wrapper) — P(G) or local lock for every accessor |
| storage bus → Mekanism evaporation valve / IF fluid laser base | :188-191 | Mekanism/Forge/Titanium tanks | registerTanks → identity-registered tank guard mixins |
| storage bus → radioactive barrel / soul laser base | :184-189 | chemical tank / soul storage | facade ops are synchronous MAIN calls (MekanismChemicalFacadeMainServiceMixin, SoulStorageMainServiceMixin) |
| storage bus with late target (chunk below FULL) | :152 (LateNeighbours) | none until the chunk ticks | NullInventory; transition guarded at runtime |
| import / export bus → any machine | :214-217 (BusTransit.transitSafe) | target machine inventory | NOT touched by the worker: transit record, owner (MAIN / region) executes |
| import / export bus → claimed group member (MM) | BusTransit.java:668-672 | MM port handlers | same domain (claimed whole group, CoreGroupMembers.wholeGroupClaimSafe :165-170) |
| chemical P2P input on a hot grid | :193-197 | Mekanism chemical handler of the tunnel | ingress under P(G) (ChemicalP2PInputGuardMixin) |
| anything else facing a typed neighbour | :220-229 | — | refused: grid stays B |
| G1 model-B phase on the worker (grid not promoted) | GridWorker.java:197-218 | every AE2 inline path (all neighbour types) | Core acting-main lease: MAIN kept out of the levels' BE phase / chunk tasks / save / stop until the job ends (docs/contracts/ExecutionDomainPrimitive.md); detector CONFLICTS 0 in X3/X4/X5 — but MAIN work outside the BE phase (ServerTickEvent handlers such as curvy_pipes, packets) is NOT excluded by the lease: covered only empirically |

**Worker-written classes without a ChestGuard registration, and why they are safe** (detector census, X3-A):
the first worker write of each such class (WO1-A, cand-0.10.0o, one sample per class) was inside a G1 model-B phase
(inline bus path, `gsWorkerOwned=false`) — STRONGLY INDICATED, not proven per write — Mekanism slots/tanks,
HNN/ExtraHNN handlers, Woot tanks, MM item ports, IF/Titanium components, JustDireThings, NuclearCraft tanks, Forge
ItemStackHandler/FluidTank of other machines. Safe by the G1 acting-main lease against MAIN's BE phase; against
region threads they are exactly as exposed as in pinned mode (MAIN's phase). The must-be-0 criteria (MAIN⇄worker conflicts,
overlaps) are 0 in every A run with the fix and 1254 with the hole re-opened.

## 11c. Active crafting on the rig (TEST-ONLY crafting load) (2026-12-02)

**Fixture** (`-Dnestworld.compatAe2.testCraftLoad=8x64`, glue/CraftLoad.java, rig only): from server tick 400, on the largest
grid, probe 120 craftables with `CraftingService.beginCraftingCalculation(level, requester, key, 64, REPORT_MISSING_ITEMS)`,
keep plans with no missing items, choose 8 with the most diverse pattern targets, then keep each running:
`submitJob(plan, requester, null, false, IActionSource.ofMachine(requester))` on MAIN (the call a player's crafting
terminal makes), re-submit 20 ticks after it finishes. The requester accepts nothing, so AE2 stores outputs in the network
(as for a requester-less job) and the requester counts what is offered. **Rig world caveat:** the owner's grid #1 has no
crafting CPU in the rig's loaded area (the 6 CPU clusters that load are isolated crazyae2addons research-unit structures in
jamd:mining, 2–27 nodes, inactive); the fixture places 8 two-block CPUs (256k storage + accelerator) on free cable sides
of grid #1 once (world restored from the snapshot each run). Chosen jobs (X-series): nuclearcraft boron plate (ExtendedAE
providers → fluxnetworks / mekanism_extras / nuclearcraft), Mekanism thermonuclear infuse (Mekanism machines), potion
(thermal / powah), botania elf glass (botanicalextramachinery), enderio fused quartz, extendedcrafting singularity
(extrahnn + MM), packaged AE crafter (kubejs), HNN loot (extrahnn). The owner's own automation also crafted during the
runs (CPU submits beyond the fixture's: e.g. X5-A 1531 CPU submits, 955 by the fixture).

**Checks:** CRAFT-LEDGER per CPU inventory (in = initial extraction + intermediate returns, out = pushes + leftovers
stored back; invariant in − out − now = 0; per call: executeCrafting changes the CPU inventory by exactly −pushed);
SHORT-DELIVERY (final output offered to the requester < requested, must be 0); started / finished / cancelled.
`DELIVERY-MISMATCH` (offered ≠ Σ final-key pattern outputs) is informational: when the requested amount is reached AE2
finishes the job and outputs of crafts still in machines arrive later into the network directly (seen in A and B).
`notEmptyAtJobEnd` counts CPU inventories with leftovers right after finishJob (network did not take them that tick; AE2
retries every tick) — A and B alike, 0 left at the soak's stop.

| run | TPS | MAIN ms/tick | worker ms/tick | jobs started / finished / cancelled | per tick | craftPush calls / units | CPU invariant | execMismatch | short | transit / iface ledger | evidence |
|---|---|---|---|---|---|---|---|---|---|---|---|
| X2-B pinned | 14.29 | 59.2 | — | 269 / 264 / 0 | 0.103 | 7000 / 457 988 | 0 | 0 | 0 | 0 / 0/0 | comparison-20261202-062734 |
| X3-A | 16.78 | 43.6 | 41.5 | 321 / 316 / 0 | 0.105 | 9175 / 620 078 | 0 | 0 | 0 | 0 / 0/0 | -063641 |
| X1-NC (A, hole re-opened) | 16.77 | 44.1 | 39.7 | 345 / 339 / 0 | 0.112 | 7609 / 138 424 | 0 | 0 | 0 | 0 / 0/0 | -061900 |
| X4-T (A, forced nether) | 15.41 | 43.3 | — | 319 / 315 / 0 | 0.114 | — | 0 | 0 | 0 | 0 / 0/0 | -064535 |
| X5-A soak 30 min | 19.42 | 38.1 | 30.3 | 955 / 951 / 0 | — | 35 562 / 1 888 879 | 0 (cpuInvNow 0) | 0 | 0 | 0 / 0/0 | -065415 |
"per tick" = finished / (TPS × 180 s). Soak caveat: the fixture's inputs ran out after ≈ 15 min (`missingItems=985`
re-submit refusals; counters identical at the 10- and 20-min snapshots), so the second half of the soak had only the
owner's automation crafting. MAIN and worker ms are from the same contended host (QUIET flag per row in the run lines).

## 14. K2 — keyed-domain preconditions in the addon: DESIGN (2026-12-02; implementation not started)

Against Core K1 (`core/keyed-domains` 86f039d0b, contract ExecutionDomainPrimitive.md v2). Goal of K2: the same model A
on a keyed handle at pool size 1, results identical to 0.10.0u on the serial handle (all ledgers 0, detector 0, cost
within noise). Flag `-Dnestworld.compatAe2.keyedDomains=true` (default off; off = today's serial `DomainHandle`).

**Grid → DomainKey.** `handle.key(grid)` (identity = the `Grid` object, compared by `==`, weak). Created when a grid is
first claimed (GridWorker.ownedNow → claim), cached in `BusTransit.GridState` / `GridWorker.Owned`. AE2 topology
changes create new `Grid` objects (merge/split): the old key's claims are released by the addon at the grid's
destruction (GridMixin topology hook; K1-OP2: claims keep a key alive and an orphan is only counted — release gate
`orphanKeys` = 0). Hosts shared by two grids (one cable-bus host with nodes of two grids, P2P / quantum-bridge pairs,
storage bus onto another grid's interface): `couple(keyA, pos)` and `couple(keyB, pos)` so both grids form one group
(I1). Pool 1 needs no coupling for correctness; K2 adds it anyway so K3 changes only the pool size.

**Thread identity.** Today `GridWorker.isWorkerThread(Thread)` compares the name `NestWorld-Domain-ae2` (22 call sites)
and `isWorkerThread()` asks the serial handle. Keyed: (1) current thread → `keyedHandle.isDomainThread()`; (2) another
thread (lock holders, detector, LockWaits) → a weak set of threads registered by `onJobStart` (no name coupling);
(3) "which grid is this thread running" → `keyedHandle.currentKey().identity()` instead of `MainService.CURRENT`
(kept as a cross-check under a rig flag).

**MainService per requester.** `MainService.delegatedFor(g)` = `currentDelegation() == g` today. Keyed: MAIN serves
calls of several parked keyed jobs FIFO (K1-OP7); `ExecutionDomains.currentRequester()` gives the requester key ⇒
`delegatedFor(g)` = `requester != null && requester.identity() == g`. The parked-requester rules stay per grid: a
serviced call for grid G may pass through G's local locks (its requester is parked), never another grid's.

**Cross-grid policy.** Today: a thread holding P(A) that needs P(B) uses tryLock and on a miss returns a neutral
answer (PLocks.miss, counted; rig gate 0) — a neutral answer is a gameplay difference, tolerated only because it
measured 0. At pool 1 only MAIN and the one keyed thread hold P's, as today ⇒ unchanged. For K3 (pool > 1) the
position: grids that can reach each other in a phase (P2P, quantum bridge, storage bus onto another grid, shared
hosts) are coupled into one group ⇒ one thread ⇒ no cross-grid P waits between keyed workers; residual cross-grid
accesses (from uncoupled paths) stay tryLock + counted, with a K3 gate on the miss counter. A global lock order by
grid identity is not usable because the second grid is discovered in the middle of a phase (it would need releasing
P(A), i.e. a yield point inside an AE2 operation).

**Statics census (K3 precondition, not needed at pool 1).** Addon: CraftCalcDedupe `EPOCH` (IdentityHashMap — must
become per-key or concurrent), BusTransit `READY` / commit pass flags, `Staging`, `DeferredTickOps`, `OwnedBlockCallbacks`,
`IfaceFlowCensus`, `GridCensus` (single-writer assumptions), `GridPhaseGate.LAST_ACQUIRE` (ThreadLocal: fine), PLocks
(ThreadLocal: fine). AE2: `TickHandler` grid list and current tick (read-only in phases), P2P frequency map (global,
written by tunnel tune events = topology), `CraftingService.CRAFTING_POOL` (shared executor: fine), StorageHelper /
power helpers (stateless). Mekanism / other mods reached through capabilities: covered by their own guards only.

**Position on K1-OP4 (awaits inside a serviced MAIN call).** AE2's serviced calls are capability operations
(pushPattern, crafted-item insert, chemical facade, soul ops) and never enter a level phase; the rig counter
`nestedLockRefused(must be 0)` has been 0 in every model-A run (Core's `nestedServiceAwaits` was not recorded for AE2
runs — to be read in K2). Recommend
option (c) for AE2 requesters: a serviced call that would await keyed work fails closed (throws, counted) instead of
silently weakening G1 — it would expose a design error, not a load condition.

**Position on K1-OP5 (G1 for keyed owned jobs).** Model A today runs its grid jobs with `submitOwned`, which is exempt
from level exclusion; model A's MAIN saving is exactly the overlap of the worker job with MAIN's level work (rig:
MAIN 59.2 → 43.6 ms/tick B → A, worker 30–41 ms/tick, X2-B/X3-A). Applying G1 to keyed owned jobs makes MAIN wait at
the next chunk-task poll for the AE2 job ⇒ most of that saving disappears (STRONGLY INDICATED by the numbers; to be
measured in K2 on the keyed handle with both settings). Recommend (b): exempt keyed owned jobs from G1 like
`submitOwned`, relying on I3 + typed world ops — the same guarantees model A relies on now.

**K2 gate (when implemented):** pool 1; the X-series protocol (A/B pair, forced nether, 30-min soak, craft load) on
the keyed handle: transit / iface / CPU ledgers 0, detector CONFLICTS/OVERLAPS 0, `orphanKeys` 0, `keyedForeignBeAccess`
0, MAIN/worker ms within the noise of 0.10.0u.

## 12. PINNED-REGION-WRITE — the owner's CURRENT configuration (AE2 pinned) (2026-12-02, in progress)

**Finding (CONFIRMED, pinned B = live AE2 mode):** block entities of the Packaged add-ons that are NOT in the owner's
pin list (`packagedexcrafting`, `packagedavaritia`, `packageddraconic`, `packagedexexcrafting`, `packagedexexexcrafting`;
`packagedauto` IS pinned) host AE2 grid nodes and tick on region threads (here NestWorld-Region-0). Their tick ejects
crafted items into the AE2 network (`AEEliteCrafterBlockEntity.ejectItems:120 → StorageHelper.poweredInsert →
NetworkStorage.insert`) while MAIN runs AE2's grid phase on the same network. Live pin file = rig copy (identical,
checked read-only): the same 5 namespaces are unpinned on the owner's server.
- Census (`pinnedEntryCensus`, cost/mixin/PinnedEntryCensusMixin.java), pinned 30 min P1-B (comparison-20261202-075339):
  region entries into NetworkStorage 6 987, of which during a MAIN grid phase 5 669, **true overlaps (both threads inside
  insert/extract of the same NetworkStorage at the same instant) 2 221** — all with the Packaged crafters as the region
  caller; MAIN side: interface ticks, crafting-CPU inserts, ServerTickEvent handlers. Overlap samples show MAIN
  iterating a crafting CPU's inventory map (`Object2LongOpenHashMap` iterator in `CraftingCpuLogic`) while the region
  thread inserts into the same network — unsynchronised access to AE2's internal maps.
- The WRITE-DETECTOR's region pairs on Sophisticated chests (X2-B 95, P1-B 1 311 / 30 min) are mostly this path (the
  crafter's network insert reaches a chest through a storage bus); one more true overlap class: a region-ticked
  `mekanism_extras` logistical transporter inserting into a Sophisticated chest that an AE2 storage bus (MAIN) writes at
  the same instant (P3-BP sample) — the general Core case (MAIN-pinned AE2 writing a region-owned BE's inventory).
- Ledgers in the 30-min pinned soak: Sophisticated ledger exact on all 28 touched handlers (6 written by both MAIN and a
  region thread; 1.35 M ops), interface ledger exact (977 inv.), CPU ledger exact, no CME/exception attributable.
  **No loss measured** in what is ledgered; AE2's cell storage / KeyCounter internals are not ledgered (UNKNOWN).
  Lose-one control of the Sophisticated ledger: first attempt ran with a dead mixin (inherited @Shadow); second (P5-BL,
  comparison-20261202-122432) never triggered (region inserts carry single items; the trigger required ≥ 2 on a region
  thread) — third with an any-thread trigger: see the P7-BL line below.
- Negative control / fix candidate P3-BP (packaged* pinned at start via `/nestworld pinmod`): region entries 0, overlaps
  0, during-phase 0 (comparison-20261202-074405). The detector also saw 900 overlaps on MasterfulMachinery
  `ItemPortHandler` in that one run (writers not captured: sample cap). Repeat P6-BP (same config, per-class samples,
  comparison-20261202-123254): region entries 0, overlaps 0, **0 on ItemPortHandler** (only 7 on a Mekanism gas tank,
  Mekanism-internal). Without the extra pins (the owner's current setup: P1-B 30 min, P2-BL, P5-BL) ItemPortHandler
  overlaps = 0. Label: the 900 are NOT REPRODUCED (one run of two with the pins; none without) — UNKNOWN cause, no
  evidence that they exist on the owner's current setup. `ItemPortHandler` is instrumented in model A runs too
  (Forge ItemStackHandler mixin; it appears in the A byClass census with worker writes) and shows 0 there.

**Is it a general Core hole?** Yes, two forms: (1) a non-pinned BE that is part of a MAIN-pinned subsystem (an AE2
grid node host from an add-on namespace) ticks on a region thread and calls into that subsystem; (2) a MAIN-pinned
subsystem writes, through a capability, into a region-owned BE while its region ticks (free-running regions). Neither
is specific to Sophisticated's wrapper.

**Fix location (proposal, nothing changed):** (a) cheapest, config: pin the 5 Packaged namespaces (owner's "так"),
after the MM-port side effect is attributed; (b) addon, systemic for form (1): the AE2 addon session-pins any BE type
that hosts an AE2 grid node and whose namespace is not pinned (Core ≥ 569 `NestworldApi.pinModForSession`), cost one
check per node creation; (c) Core, form (2): a cross-domain capability census + attribution feeding the existing
auto-pin, or a capability-access guard — Core decision, not done here. ChestGuard in pinned mode would not help
form (1): the shared state is the AE2 network itself.

## 15. RELEASE GATE milestone 1 (2026-12-02) — nestworld-compat-ae2 0.10.1 on the owner's current stack

**Release jar:** `nestworld-compat-ae2-0.10.1-all.jar`, sha256 `36b42564ece14d34c08bd0a803d56e634378466ed9b3db2493ffb0a62d844e76`,
built (`gradlew clean build`, unit tests pass) from commit f81fff580 on `ae2-next` (working tree clean for the addon).
Contains: model A (0.10.0k fixes: import-cursor LOSS fix 9f9f1cd63, IFACE-PART-GUARD eec9e5521), self-pin logic
(MainThreadSelfPin / DEGRADED self-pin, unchanged since 0.9.11), AE2-TEARDOWN-OVERRIDE-001 (cherry-picked from
ae2-netdiag-001 675ee5622 + 12c975439 → 0e5a8acc1 + 430264993), `rigTools` master switch (every TEST-ONLY / rig-only
flag inert without `-Dnestworld.compatAe2.rigTools=true`; one startup WARN lists any such flag that is set).
Compatibility manifest: identical to 0.9.14's; startup gate on the rig pack (AE2 15.4.11, owner's mod set) prints
`compatibility manifest ELIGIBLE` and `nwcompatae2 status` → `0.10.1 | active=true mode=NORMAL manifest=ELIGIBLE
unauditedPaths=0`.

**Stack under test (as the owner's server runs today):** Core 47.4.608 (main line; installer sha256 79e1bcaa…, universal
jar contains KeyedDomainEngine, DiagReporter, StopSave) — supporting runs on 47.4.595; addons mm 0.2.0 (sha 44563a2a…,
the owner's copy), dimpockets 0.1.0, Mekanism addon 0.2.0 (sha 309e2d17…) with `frequencyTickFast=true,
frequencyTickVerify=64`, NO Mekanism foreign guard; pins = the owner's (world copy); AE2 flags = the owner's set
(busTransit, busImportCursor, fixtures=false, appliedEnhFixtures=false, appliedEnhInline=false, sophExtractIndex=on,
machinesMemo + Verify=64, mmRecipeSetCache, listMemo + Verify=64) — B = exactly that, A = that + the 16 model-A lines
below. Rig tools for the instruments: `rigTools=true ifaceLedger=true writeDetector=true` (+ `testCraftLoad=8x64` in the
craft pairs). World: tmpfs copy of the owner's world, level.dat of **2026-11-30** (freshest copy on the host).

| run | Core | TPS | MAIN ms/tick | MSPT avg / p95 | worker ms/tick | transit ledger | iface ledger | detector CONFLICTS / OVERLAPS | AE2 `extraction mismatch` | jobs started/finished/cancelled | evidence (comparison-20261202-…) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| G1-B / G1-A | 595 | 15.03 / 17.88 | 62.4 / 41.5 | 55.7·140.7 / 48.1·93.4 | — / 36.3 | 0 / 0 | 0/0 / 0/0 | 0/0 / 0/0 | 0 / 0 | — | 083037 / 083929 |
| G2-A / G2-B | 595 | 17.51 / 15.54 | 40.9 / 60.4 | 48.0·93.9 / 54.0·133.2 | 35.5 / — | 0 / 0 | 0/0 | 0/0 | 0 | — | 084927 / 085818 |
| G3-B / G3-A | 595 | 15.91 / 16.88 | 59.3 / 41.2 | 52.5·139.2 / 50.4·116.0 | — / 36.8 | 0 / 0 | 0/0 | 0/0 | 0 | — | 090708 / 091557 |
| G4-T (A, forced nether) | 595 | 17.79 | 41.5 | 46.2·76.8 | — | 0 | 0/0 | 0/0 | 0 | — | 092452 |
| G5-BC / G5-AC (craft load) | 595 | 15.81 / 16.92 | 59.8 / 41.2 | 50.9·124.1 / 48.6·77.1 | — | 0 / 0 | 0/0 | 0/0 | 0 | 410/405/0 / 360/356/0 | 093353 / 094246 |
| H1-B / H1-A | **608** | 17.78 / 19.34 | 54.2 / 39.0 | 47.0·123.9 / 41.5·78.5 | — / 33.1 | 0 / 0 | 0/0 | 0/0 | 0 | — | 095629 / 100503 |
| H2-BC / H2-AC (craft load) | **608** | 14.72 / 15.25 | 65.0 / 43.7 | 54.8·99.8 / 51.3·109.5 | — / 39.8 | 0 / 0 | 0/0 | 0/0 | 0 | 314/309/0 / 410/406/0 | 101339 / 102222 |
| H3-L (A, exact live flags, NO rig tools) | **608** | 18.19 | 41.2 | 44.3·84.5 | 37.1 | 0 (stop line) | n/a | n/a | 0 | — | 103118 |
| H4-A 60 min (snapshots 0/10/20/30/40 min all 0) | **608** | 19.65 | 31.9 | 37.1·82.2 | 24.7 | 0 | 0/0 | 0/0 | 0 | — | 104009 (pre-stop save 381 ms) |
Craft pairs: CPU ledger invariant 0, execMismatch 0, SHORT-DELIVERY 0, cancelled 0 in all four; finished jobs per tick
A/B = 0.117/0.142 (595) and 0.148/0.117 (608) with the same 8 chosen jobs — the difference changes sign between pairs
(stock and machine state of the world copy), i.e. comparable, no systematic loss of crafting throughput. Validity counters
(job failed, watchdog, CME, recursion, commit failures, dedupe / bePolicy mismatches) 0 in every run.

**H3-L (exact live flag set + model A, no rig tools) on 608:** startup: `RIG ... INERT ... [appliedEnhFixtures=false,
fixtures=false]` (the owner's own `=false` lines; harmless, expected on his server), `compatibility manifest ELIGIBLE`,
`[NW-MEK] Gate ACTIVE`, Core `47.4.608`. `gridcensus worker`: ownedGrids 31, promotions 64, failures 0, refusedClaims 0,
kernelRefused 0, refusedOps 0, testOnlyCovered=[]; worker/tick mean 37.1 ms. `gridcensus coverage`: 31 grids — grid #1
(4 081 nodes) CLAIMABLE, 3 small grids B (storage bus → `ae2:condenser` ×4, → `mekanismgenerators:fission_reactor_port`
×2 on the 35-node grid, → `minecraft:barrel` ×1), all other grids CLAIMABLE. Clean stop: `pre-stop save done in 1461 ms
(players 0, chunks 724)`, `All dimensions are saved`, harness "world stopped gracefully". **The stop-time
`CONSERVATION at stop` line needs no rig tool** (always on with `busTransit=true`):
`transitLedger{in=5142038 out=5142038 heldNow=0 invariant(in-out-held)=0 voidedHeld(must be 0)=0 … terminalHeldRescued(must be 0)=0}`.
The interface / CPU ledgers and the write detector are rig tools (cost on every inventory write); on the live server
the cheap always-on signals are the transit ledger stop line and AE2's own `extraction mismatch` warning count.
Grid #1 verdict is dynamic in the first minutes after start: netdiag 2 min into H4-A showed `GRID_NOT_ON_WORKER:
uncovered class-2 ingress: 6 (PartExExportBus->mm:gigantic_fluid_port_input)` (MM linked ports not yet in one region
domain after startup), 10 min later `claimable positions=3091` / CLAIMABLE — the grid runs pinned-equivalent (B) until
then, which is the designed fallback.

## 16. Release note — milestone 1 for the owner's server (supersedes §10 for deployment; updated for 0.10.2 + Mekanism `fine`)

**What changes for players:** nothing visible by design. AE2's big networks are run on a separate CPU thread instead of
the main server thread; the main thread gets ≈ 15–20 ms per tick back on the test copy (MAIN 54–65 → 39–44 ms/tick).
Accepted by the owner (2026-12-02): up to 1 tick later for a few AE2 reactions (§5a T1–T5).

**Deploy (lead, owner's "так", 0 players or announced, backup first, restart via systemctl):**
1. Core 47.4.608 (if not already there) — separate step of the lead.
2. Replace the AE2 addon jar with `nestworld-compat-ae2-0.10.2-all.jar` (sha256 fcd5ff66b6a05fca…, commit 4f4d54206;
   0.10.1 must NOT be used together with the Mekanism guard — §13). Other addons unchanged (mm 0.2.0, dimpockets 0.1.0,
   Mekanism addon 0.3.3 with `-Dnestworld.compatMek.foreignGuard=fine` as the owner runs it since 2026-12-02 11:24).
3. ADD these lines to `user_jvm_args.txt` (keep every existing line):
```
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
   Never add: `rigTools`, anything starting with `test`, `writeDetector`, `ifaceLedger`, `sophLedger`,
   `pinnedEntryCensus`, `mekInterplayCensus`, `ae2LockWaitLog`, `stallDump`, `unpinTestCoveredTypes`, `*Fixtures=true`,
   `chemP2PLane`, `guardNegCache`, `blockCallbackSync`. (Without `rigTools=true` they do nothing anyway; the startup log
   names them.)

**Kill switch (same jar):** stop the server, remove the two lines `-Dnestworld.compatAe2.gridWorker=true` and
`-Dnestworld.compatAe2.gridOwnership=true` (the other 14 then have no effect; removing all 16 is also fine), start.
That is exactly today's behaviour (the "B" arm of every rig pair). No runtime switch.

**First hour — checks (RCON, read-only) and expected values:**
| command / place | expected |
|---|---|
| latest.log at startup | `[nestworld-compat-ae2] startup gate PASS … compatibility manifest ELIGIBLE`; `rig-only flags set but INERT (…): [appliedEnhFixtures=false, fixtures=false]` (his own `=false` lines — harmless); no `RIG TOOLS ACTIVE` line |
| `nwcompatae2 status` | `0.10.1 | active=true mode=NORMAL manifest=ELIGIBLE unauditedPaths=0` |
| `nwcompatae2 gridcensus worker` | `gridWorker enabled=true ownership=true`, `ownedGrids` ≈ 30, `failures=0 refused=0` on `domain 'ae2'`, `refusedClaims=0`, `worker/tick … mean` 30–40 ms, `kernelRefused(must be 0)=0`, `refusedOps=0`, `testOnlyCovered=[]`, `transitLedger{… invariant(in-out-held)=…}` small (live snapshot; exact only at stop) |
| `nwcompatae2 gridcensus coverage` (after ~10 min) | the big grid `CLAIMABLE (A)`; small grids B only for condenser / fission reactor port / barrel storage buses. In the first minutes the big grid may show `GRID_NOT_ON_WORKER … mm:gigantic_fluid_port_input` — it becomes claimable once the MM area is in one region (rig: ≤ 10 min); meanwhile it runs as today |
| `nwcompatae2 netdiag <x y z of an ME cable of the big grid>` | `gridThread: NestWorld-Domain-ae2`, `ownershipVerdict: claimable positions=…` |
| `grep -c "extraction mismatch" logs/latest.log` | **0** |
| latest.log | no `ConcurrentModificationException`, no `job failed`, no `bus transit commit step failed`, no ServerHangWatchdog |
| `forge tps` | MSPT not worse than before the deploy |
| `nwcompatae2 gridcensus worker` → `leafLocks{…}` | `on=true`, `pending(b-d)=0` (or a handful mid-tick), `flushSkipped(…, must be 0)=0`, `inlineUnderLock(must be 0)=0`, `flushExceptions` 0, `foreignWaitWhileWorkerParked` 0 (if it grows: report — §13a residual class) |
| `nwcompatmek foreign` | as the Mekanism release note: `upgradeAttempts(must be 0)=0`, `l1NestedBlocking(must be 0)=0`, `longWaits(>100ms)` few, each in `logs/mek-foreign-waits.log` |
| at the next stop | `pre-stop save done …`, `All dimensions are saved`, `[nestworld-compat-ae2] LEAF-LOCKS at stop: leafLocks{on=true … pending(b-d)=0 … inlineUnderLock(must be 0)=0 …}` and `[nestworld-compat-ae2] CONSERVATION at stop (no region step running=true): transitLedger{… invariant(in-out-held)=0 voidedHeld(must be 0)=0 … terminalHeldRescued(must be 0)=0 …}` |

**What a problem looks like in the log:** `GenericStackInv simulation/modulation extraction mismatch` (an AE2
inventory written by two threads — the IFACE-PART-GUARD class); `CONSERVATION at stop … invariant(in-out-held)=<not 0>`
or `voidedHeld`/`terminalHeldRescued` ≠ 0 (items lost/created in bus transfers); `job failed` / `grid worker submit
failed` / `bus transit commit step failed`; `refusedOps`, `kernelRefused`, `nestedLockRefused` ≠ 0 in `gridcensus
worker`. Any of these ⇒ kill switch, keep the log.

**Proved (on a copy of his world, his Core, his addons, his flags):** no item created or lost in bus transfers
(transit ledger exact, every run incl. 60 min), in AE2 interface inventories (~980 of them, exact) and in crafting CPUs
under a real crafting load (exact); no AE2 inventory written by MAIN and the AE2 thread at the same time (detector 0,
and 1254 when the fixed hole is deliberately re-opened); same crafting results (no job lost, no short delivery);
clean stop and save. **Not proved:** inventory types outside the checked set (exotic mod handlers), read-only races
(GUI writes to configs while the AE2 thread reads), soul adapter and chemical P2P amounts (no ledger), the residual
lock class of §13a (a non-MAIN thread holding a Mekanism lock waiting on a parked AE2 worker — not seen, counted); the separate
pre-existing problem of the current setup (Packaged crafters on region threads writing into AE2, §12) is NOT fixed by
this release.

## 13. MEK-GUARD interplay — AE2 model A together with nestworld-compat-mekanism 0.3.2 `foreignGuard=fine` (2026-12-02)

**Locks in play.** AE2 addon: P(G) per grid (fair ReentrantLock; held by the phase thread for a whole grid phase, taken
by any other thread for NetworkStorage ingress — GridWorker.java:325 — and by ChestGuard grid-guarded objects);
ChestGuard local locks (interface inventories, storage-bus targets; ChestGuard.java:128-171); the worker's synchronous
MAIN calls (MainService.call: the worker holding P(G) parks until MAIN services the call; MAIN services while it waits
for any AE2 lock — MainService.lockOnMain:96-115, ChestGuard.enterLocalLock MAIN loop). Mekanism addon (fine,
MEK-FOREIGN-THREAD-001 §9.1): S (RW, read for every transmitter entry, write for registry housekeeping on MAIN),
L1 per network (blocking only while no other L1 is held; a second L1 by tryLock, or **blocking for non-deferrable
entries: transporter insert / transmitter tick** — `l1NestedBlocking`), L2 leaf per container owner (innermost: nothing
is acquired while a leaf is held; container callbacks deferred to the leaf release).

**AE2 → Mekanism (an AE2 lock held, then a Mekanism lock wanted).**
| # | path | AE2 lock held | Mekanism lock wanted |
|---|---|---|---|
| A1 | worker / MAIN grid phase → storage bus or inline bus → Mekanism tile capability (machine slots, tanks) | P(G) (+ interface local lock in an interface tick) | L2 leaf only (Proxy* in `fine` takes no S/L1) |
| A2 | storage bus on a thermal-evaporation valve (registerTanks) / chemical P2P ingress (ChemicalP2PInputGuardMixin) | P(G) or local lock | L2 leaf only |
| A3 | any AE2 thread → a Mekanism **logistical transporter** capability (export bus / storage bus / pattern provider / interface push into a transporter) → `LogisticalTransporterBase.insert` | P(G) / local / MAIN servicing a parked worker | **S.read + L1(net), blocking** |
| A4 | AE2 thread → neighbour update on a transmitter (setBlock / BE removal by AE2 → `onNeighborTileChange` → refreshConnections) | P(G) | S.read + L1, deferrable (tryLock + replay) |
| A5 | MAIN services a parked worker call (pushPattern into a Mekanism machine, crafted-item insert, radioactive-barrel facade) while MAIN itself sits inside Mekanism code | whatever MAIN holds (possibly S.read + L1 from the network tick) | L2 leaf, or S/L1 via A3 |
Transit owner steps (BusTransit regionProbe/regionImport/regionPush) run as Core domain tasks on the neighbour's owner
thread (BusTransit.java:831-849 → BeDomainReady.enqueueTo) holding no AE2 lock; the network side of a transit record
(process, BusTransit.java:1215-1236) holds P(G) but only touches the AE2 network.

**Mekanism → AE2 (a Mekanism lock held, then an AE2 lock wanted).**
| # | path | Mekanism lock held | AE2 lock wanted |
|---|---|---|---|
| M1 | MAIN registry tick: network `onUpdate` emits into acceptors → an AE2 interface / storage-bus-mounted handler / energy acceptor | S.read + L1(net) | ChestGuard local lock (interface) or P(G) (NetworkStorage ingress) — MAIN waits with servicing |
| M2 | region-ticked `mekanism_extras` transmitter (transporter / pipe tick, pullFromAcceptors) → AE2 interface or storage-bus target | S.read + L1(net) | local lock / P(G) (plain blocking wait) |
| M3 | Mekanism tile tick ejector → AE2 interface | none (leaf released before the neighbour call) | local lock / P(G) — terminal |

**Combined wait-for graph.** Leaves are terminal on both sides (an L2 holder acquires nothing; an AE2 lock holder that
only reaches leaves waits on a terminal). A cycle needs an AE2-lock holder blocked on S/L1 (A3, A4 non-deferred, A5)
AND an S/L1 holder blocked on an AE2 lock (M1, M2):
- **C1** worker [P(G)] —A3→ L1(N) held by MAIN in N's network tick —M1→ P(G)/interface lock of G. MAIN's lockOnMain
  services worker calls, but the worker is not parked on a call (it waits for L1) ⇒ **deadlock**.
- **C2** worker [P(G), I] —parked MainService call→ MAIN; MAIN [S.read, L1(N)] servicing it (entered from M1) —A5/A3→
  L1(N′) held by region R —M2→ I or P(G) ⇒ **deadlock**.
- **C3** worker [P(G)] —A3→ S.read queued behind MAIN's S.write request (non-reentrant reader with a queued writer)
  —S.write waits for the existing reader R— R [S.read, L1] —M2→ P(G) ⇒ **deadlock**.
- Pinned AE2 (gridWorker off) + `fine`: AE2 adds no lock that a foreign thread waits on (ChestGuard registers nothing,
  NetworkStorage ingress is a pass-through without gridWorker, the chemical-P2P guard is not applied) ⇒ only
  Mekanism's own graph ⇒ acyclic by MEK-FOREIGN-THREAD-001 §9.2. **The owner's next deploy (Mekanism 0.3.2 `fine`
  with AE2 pinned) is not affected by this analysis.**
So with model A a cycle is possible iff an AE2 lock holder enters Mekanism transmitter code (A3/A4/A5). The rig census
(`mekInterplayCensus`, cost/mixin/MekInterplay*Mixin.java) counts exactly these entries.

**Rig result (I1-A, comparison-20261202-114538: 0.10.1 model A + Mekanism 0.3.3 `fine` + detect/ledger, Core 608,
craft load, 10 min):** both halves of the cycle occur on the owner's world, concurrently in one run.
- AE2-lock holder → Mekanism S.read + L1 (blocking, no other L1 held): **29 196 entries** —
  MAIN holding P(G) 16 430 (`AsyncMainDevices.drainOnMain` → MAIN-serviced device tick, e.g. crazyae2addons
  `RecipeFabricatorBE.cancelDiskWork` → `BlockEntity.setChanged` → `Level.updateNeighbourForOutputSignal` →
  Forge `onNeighborChange` → `TileEntityTransmitter.onNeighborTileChange` → `ForeignGuard.runTx` → refreshConnections);
  MAIN holding an interface local lock 12 608; MAIN servicing a parked worker call 152; a region thread holding an
  interface local lock 6. (Path A4 in the table above — not A3: the transporter capability `CursedTransporterItemHandler`
  takes no S/L1.)
- Mekanism S/L1 holder → AE2 lock: **4 855 AE2-lock contentions whose waiter stack is inside Mekanism transmitter code**
  (`ae2LockWaits.contendedInMekTransmitterCode`; total contentions 12 283).
- No deadlock in the 10 minutes (AE2 max lock wait 25 ms; one 100 ms+ wait unrelated: FluixPool ingress on MAIN);
  Mekanism side: overlaps 0, `upgradeAttempts` 0, `l1NestedBlocking` 0, no wait > 100 ms; ledgers / detector of AE2 0.
- **Verdict: a deadlock between MAIN (holding P(G) or an interface lock, blocked on L1(N)) and a thread holding L1(N)
  that waits for the same AE2 lock is possible by construction and both edges are exercised ~50 and ~8 times per
  second on this world — STRONGLY INDICATED risk, not observed. Model A must NOT be combined with `foreignGuard=fine`
  until the fix below is in.** (Pinned AE2 + `fine`, the owner's current setup, is not affected: without gridWorker no
  foreign thread waits on an AE2 lock.)

**Minimal fix (ordering, no neutral results) — AE2 addon:** make every AE2 lock a leaf with respect to Mekanism's S/L1
by not running block-update notifications while an AE2 lock is held: on the thread that holds P(G) or a ChestGuard
local lock, buffer `Level.updateNeighbourForOutputSignal` / `neighborChanged` / `updateNeighborsAt(…)` / Forge
`onNeighborChange` calls (the addon already wraps `updateNeighbourForOutputSignal`: `nw$outputSignal`) and run them in
the same order at the release of the outermost AE2 lock on the same thread — same tick, before the device tick /
phase / facade operation returns to its caller, exactly the deferral the Mekanism addon uses for container callbacks
(§9.3 there). Observable difference: none beyond intra-tick ordering against other threads (already a free
interleaving). Worker-side notifications are already moved to MAIN by Core worldOps (T4), so only MAIN / region
holders need the buffer. Proof obligations: the census `ENTRIES_UNDER_AE2_LOCK` must become 0, the existing ledgers /
detector 0, and a soak with `fine`. **Alternative on the Mekanism side** (not preferred: timing change): deferrable
transmitter entries (`onNeighborTileChange`, `onNeighborBlockChange`, `refreshConnections`) take L1 by tryLock when
the caller is not inside a Mekanism entry and defer to the next registry WRITE section (≤ 1 tick refresh delay) on
contention — needs a way to know the caller holds a foreign lock (only through Core: addons must not depend on each
other), so the AE2-side fix is smaller.

## 17. LEAF-LOCKS (0.10.2) — AE2 locks are leaves with respect to foreign mods' locks (2026-12-02)

**Rule.** No foreign block / block-entity neighbour callback runs while the current thread holds an AE2 lock (P(G) or a
ChestGuard local lock). Not Mekanism-specific: any mod that takes its own lock inside a neighbour callback (and any future
guard of the Mekanism kind) is covered. Code: glue/LeafLocks.java, gridworker/mixin/LeafLevelMixin.java,
LeafServerLevelMixin.java; P(G) (GridMixin `nw$p`) and ChestGuard `LocalLock` are `LeafLocks.Lock` (a ReentrantLock that
counts the thread's outermost holds).

**Buffered entry points** (issued while an AE2 lock is held): `Level.updateNeighbourForOutputSignal` (→ Forge
`onNeighborChange` of every horizontal neighbour; reached from every `BlockEntity.setChanged`), `Level.neighborShapeChanged`,
`ServerLevel.updateNeighborsAt`, `updateNeighborsAtExceptFromFacing`, both `neighborChanged` overloads. The census entry
classes of the 29 196 (I1-A) are all reached through these: `TileEntityTransmitter.onNeighborTileChange` (via
`BlockTransmitter.onNeighborChange` ← `updateNeighbourForOutputSignal` ← `setChanged`, e.g. crazyae2addons
`RecipeFabricatorBE.cancelDiskWork`), `Transmitter.refreshConnections(side)` (inside the former),
`TileEntityTransmitter.onNeighborBlockChange` (← `neighborChanged`).

**Delivery.** In the original order when the OUTERMOST AE2 lock of the thread is released (same thread, same tick,
before the locked device tick / phase / facade operation returns). Delivery runs with no AE2 lock held.
- Re-entrancy: a delivered notification may enter AE2 and take AE2 locks again (a storage bus re-scanning its
  neighbour); what it buffers forms a nested level delivered at ITS outermost release (the buffer is swapped before
  delivery), i.e. in the same nesting order as stock. Recursion depth equals the stock call depth of the same cascade;
  a guard of 64 nested flushes leaves anything deeper buffered for the next release (`flushSkipped`, must be 0).
- Exceptions: every buffered notification is delivered even if one throws; the first throwable is rethrown after the
  last one; the buffer is emptied before delivery, so it is never left armed (`flushExceptions` counted).
- Worker threads: their notifications are already moved to MAIN by Core worldOps (T4); the buffer only adds "after the
  phase's lock release" before Core's routing.

**Still allowed under an AE2 lock into foreign code:** capability calls into machines (insert / extract / simulate).
With Mekanism `fine` these take only L2 leaves: Proxy*Handler mixins take no lock in `fine` (ProxyItemForeignMixin et al.:
`ForeignGuard.enter(P_PROXY)` locks only in `global`); container mutations take the owner's leaf (multiblock containers:
the master's leaf; transmitter buffers: the network's leaf), callbacks of a leaf are deferred to its release
(MEK-FOREIGN-THREAD-001 §9.1/§9.3) and then reach `setChanged` → our buffer; ejectors run in the tile's own tick, never
synchronously from an insert; the transporter capability (`CursedTransporterItemHandler`) takes no S/L1.

**Observable difference (equivalence):** a neighbour sees the update after the AE2 operation completes instead of in
the middle of it — same tick, same thread, same order. AE2 paths under an AE2 lock do not read a neighbour's reaction to
their own notification within the locked section: storage buses react to neighbour changes by alerting their own tick
(`StorageBusPart.onNeighborChanged` → re-scan on the next device tick); interfaces / pattern providers push and never read
comparator levels; level emitters read the network, not neighbours; planes place / break one block per operation and
read only their target position. The same deferral already exists for AE2 energy sections (LevelMixin M1) and in the
Mekanism guard for container callbacks.

**Counters (always on with gridWorker, cheap, in `gridcensus worker` and the stop line `LEAF-LOCKS at stop`):**
`buffered`, `delivered`, `pending(b-d)` (0 at quiescence), `flushes`, `flushExceptions`, `flushSkipped(must be 0)`,
`inlineUnderLock` (must be 0 with leafLocks on; with `-Dnestworld.compatAe2.leafLocks=false` = negative control it counts
the foreign callbacks that ran under an AE2 lock).

### 13a. After LEAF-LOCKS (0.10.2) — remaining edges (2026-12-02)

Census with Mekanism 0.3.3 `fine`, Core 608, model A (10 min each):
| run | leafLocks | ENTRIES_UNDER_AE2_LOCK | inlineUnderLock | buffered / delivered | evidence |
|---|---|---|---|---|---|
| I1-A (0.10.1) | — | 29 196 | — | — | comparison-20261202-114538 |
| L1-ON (pre-build, serviced calls not yet buffered) | on | 162 (all from MAIN serviced calls) | 0 | 603 747 / 603 747 | (chain-L) |
| L2-OFF | off (negative control) | 26 200 | 425 754 | 0 | (chain-L) |
| Z1-ON (0.10.2 release jar) | on | **0** | 0 | 458 935 / 458 935, flushSkipped 0, flushExceptions 0 | comparison-20261202-170603 |
| Z1-OFF | off (negative control) | 28 322 | 555 070 | 0 | (chain-Z) |

Other half after the fix: AE2-lock contentions whose waiter is inside Mekanism transmitter code are almost all on MAIN;
non-MAIN ones (`contendedInMekNonMain`): 0 in Z1-ON/OFF, Z2-A, Z3-AC, Z5-L/LR; 3 in Z6-A, 9 in Z4-TR, 5 in Z6-AR (60 min). MAIN's AE2 lock waits service parked worker calls (lockOnMain, local-lock MAIN
loop), and a serviced call that reaches a transmitter while MAIN holds another network's L1 takes the second L1 by
tryLock/deferral (Mekanism §9.1) — `l1NestedBlocking` stayed 0. Example (Z1-ON, one wait > 100 ms): MAIN in
`BoxedChemicalNetwork.tickEmit` (Mekanism network tick) → chemical P2P input (`ChemicalP2PInputGuardMixin`) → P(G) held by
the worker scanning a Sophisticated chest — MAIN waited one worker job (bounded, serviced), no cycle.

**Residual class (deadlock not observed; its edges are, separately):** a NON-MAIN thread T that holds a Mekanism lock
(S.read + L1) blocks on an AE2 lock held by the worker while the worker is parked on a synchronous MAIN call, and MAIN at
that moment is blocked on a Mekanism lock (S.write for registry housekeeping, or that L1) held by T. Observed edges:
non-MAIN AE2-lock waits from inside Mekanism transmitter code (`contendedInMekNonMain`, above: 3–9 per 10 min in some
runs); non-MAIN, non-worker AE2-lock waits while the worker is parked (`foreignWaitWhileWorkerParked`, always-on): 24 in
Z3-AC (craft load), 2 in the 60-min soak Z6-AR, 0 elsewhere; MAIN waits for Mekanism S.write / L1 (Mekanism counters:
tens of contended S.write per run, ms in total). All three would have to coincide on the same locks; no stall dump and no
AE2/Mekanism lock wait > 100 ms with such a holder occurred in ~3 h of `fine` runs. Label: HYPOTHESIS-level risk,
counted live. Attribution of the non-MAIN waiters: diagnostics run D1-A (below). Fix options if the lead wants it
closed by construction: (a) Mekanism side through Core — MAIN's waits for S.write / L1 service Core domain calls
(`ExecutionDomains.serviceMainCalls`), exactly as AE2's MAIN lock waits do; (b) AE2 side — a non-MAIN thread that finds
an AE2 lock held by a PARKED worker waits with the same servicing rule MAIN uses (it cannot service; so instead the worker
must not park on MAIN while holding a ChestGuard local lock: release-and-reacquire is not equivalent, therefore (a) is
preferred).

## 18. FINAL GATE (2026-12-02 evening): 0.10.2 + Mekanism 0.3.3 `fine` + Core 47.4.608 — the owner's actual setup

Jar `nestworld-compat-ae2-0.10.2-all.jar` sha256 `fcd5ff66b6a05fcaea09930a8a56ae978548cc8f5a20ce75edd4f8cfaee6d896`
(commit 4f4d54206; Z1…Z5-L ran the previous build 4161b456 = same code except the 4 000-char cap on rig-tool stop lines).
Mekanism addon 0.3.3 (sha 12f31542…) `foreignGuard=fine` + `frequencyTickFast/Verify=64`, Core 608, mm 0.2.0, dimpockets
0.1.0, owner's flags and pins; instruments: rigTools + ifaceLedger + writeDetector + mekInterplayCensus + ae2LockWaitLog +
stallDump (AE2), foreignDetect + foreignLedger (Mekanism). From 19:15 the gate ran under QUIET (lead's order).

| run | TPS | MAIN ms | MSPT avg / p95 | transit / iface ledger | detector | ENTRIES_UNDER_AE2_LOCK | leafLocks inlineUnderLock / flushSkipped / pending | Mek upgradeAttempts / l1NestedBlocking / waits>100ms / overlaps | AE2 `extraction mismatch` | evidence (comparison-20261202-…) |
|---|---|---|---|---|---|---|---|---|---|---|
| Z1-ON (A) | 17.88 | 42.5 | 45.7 / 87.1 | 0 / 0/0 | 0/0 | **0** | 0 / 0 / 0 | 0 / 0 / 0 / 0 | 0 | 170603 |
| Z1-OFF (A, leafLocks=false, negative control) | 17.41 | 44.0 | 48.2 / 107.4 | 0 / 0/0 | 0/0 | **28 322** | 555 070 (control) | 0 / 0 / 0 / 0 | 0 | 171435 |
| Z2-B (pinned) | lost: host stall (other agents' builds, before QUIET) — 6 tick stalls > 5 s, MAIN RUNNABLE in log4j writes / file reads, no lock wait | | | | | | | | | 172313 |
| Z2-BR (pinned, rerun under QUIET) | 16.27 | 58.5 | 50.5 / 129.7 | 0 / 0/0 | 0/0 | n/a (pinned: no foreign thread waits on an AE2 lock) | — | 0 / 0 / 0 / 0 | 0 | 192208 |
| Z2-A | 18.42 | 40.2 | 40.7 / 79.1 | 0 / 0/0 | 0/0 | 0 | 0 / 0 / 0 | 0 / 0 / 0 / 0 | 0 | 173440 |
| Z3-BC / Z3-AC (craft load) | 15.41 / 15.36 | 61.9 / 47.0 | 51.7·89.0 / 51.8·99.8 | 0 / 0/0 | 0/0 | n/a / 0 | — / 0 / 0 / 0 | 0 / 0 / 0 / 0 | 0 | 174316 / 175202 |
| Z4-T (forced nether) | lost: startup INVALID (JVM exit 1 after 5 min, ticks 1–2 > 5 s in class definition, host DNS failure) | | | | | | | | | 180051 |
| Z4-TR (forced nether, under QUIET) | 17.66 | 43.4 | 44.8 / 91.2 | 0 / 0/0 | 0/0 | 0 | 0 / 0 / 0 | 0 / 0 / 0 / 0 | 0 | 193038 |
| Z5-L (exact live flags + A, no rig tools) | 18.59 | 39.3 | 40.1 / 69.3 | 0 (stop) | n/a | n/a | 0 / 0 / 0 | 0 / 0 / 0 / 0 | 0 | 180724 |
| Z5-LR (same, final jar) | 17.03 | 40.5 | 45.8 / 112.3 | 0 (stop) | n/a | n/a | 0 / 0 / 0 | 0 / 0 / 0 / 0 | 0 | 193922 |
| Z6-A 60 min | 16.44 | 39.6 | 48.1 / 87.8 | 0 / 0/0 (6 snapshots 0) | 0/0 | 0 | 0 / 0 / 0 | 0 / 0 / 20 / 0 | 0 | 181552 — 15 tick stalls > 5 s from MY orphaned grep (21 GB, killed 19:2x); rerun Z6-AR below |
| **Z6-AR 60 min, QUIET (final jar)** | 19.75 | 36.7 | 39.6 / 91.9 | 0 / 0/0 (snapshots 0/10/20/30 min all 0) | 0/0 | 0 | 0 / 0 / 0 | 0 / 0 / 0 / 0 | 0 | 194739 — stall dumps 0; 6 AE2 lock waits > 100 ms (MAIN serviced waits for a worker phase, max non-MAIN 116 ms), pre-stop save 393 ms |
Craft pair: jobs started/finished/cancelled B 287/282/0, A 369/363/0; CPU ledger 0, execMismatch 0, short delivery 0.
Mekanism item ledger `mismatched` 86–97 containers in every run, A and B alike — the Mekanism addon's known uncovered
item ledger (MEK-FOREIGN-THREAD-001 §11.4), not an AE2 effect.
Live-flags runs: startup `compatibility manifest ELIGIBLE`, `MEK-FOREIGN-THREAD-001 ACTIVE mode=fine`, Core 608, grid #1
CLAIMABLE; clean stop `pre-stop save done in 693 / 798 ms`, `All dimensions are saved`, `LEAF-LOCKS at stop` and
`CONSERVATION at stop … invariant(in-out-held)=0` (heldNow = items in transit at that instant, sealed into the save
right after — `sealedHeld`).

**Closing notes (2026-12-08):** Sophisticated-ledger lose-one control: the TEST trigger never fired in P5/P7/P8 (inserts
reached the ledgered handler only through paths the trigger did not cover) — the Sophisticated ledger therefore has NO
working negative control; its "0" in §12 is weaker evidence than the transit / iface / CPU ledgers. D1-A attribution run
(comparison-20261202-211037 … -210133): all sampled AE2-lock contentions inside Mekanism code were MAIN (serviced waits);
no non-MAIN sample was captured. 0.10.2 was deployed by the lead on 12-02 21:10 and stopped cleanly on 12-06 01:16
(`CONSERVATION at stop … invariant 0`, leafLocks buffered = delivered = 19.68 M).
