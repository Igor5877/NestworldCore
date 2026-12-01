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

## 6. Core proposals (not implemented — no Core edits in this work)

- **CORE-WORLDOPS-SAME-DOMAIN**: `ExecutionDomains.domainNeighbor` (src/main/java/net/nestworld/region/ExecutionDomains.java):
  when every neighbour block entity of the notification belongs to the CURRENT domain (or has no BE / no capability effect),
  apply the notification inline instead of queueing it for MAIN. Why: restores stock synchronous comparator / cable-bus
  callbacks for worker-originated inventory changes (largest remaining ordering difference, §5.2) and removes ~400k MAIN
  world ops per 180 s.
- Expose a per-domain "phase start" hook so addon queues (DeferredTickOps, BLOCK-CB-QUEUE) do not need GridPhaseGate.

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
