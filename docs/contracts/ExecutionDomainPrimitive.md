# ExecutionDomain primitive — `net.nestworld.modapi.domain` (DRAFT, 2026-11-12)

Status: DESIGN (owner 2026-11-12: "може під це розбити mod api визов?"). Internal-first: versioned interface in
`projects/modapi`, consumed by NestWorld addons (first: `nestworld-compat-ae2` grid worker, AE2-GRID-DOMAIN-001 model B).
Frozen as public Mod API only after the AE2 rig gate passes (MOD-API-BE-GROUP-001 merges into this).

## Purpose
Let a mod run a bounded piece of **its own** server-tick work on a dedicated NestWorld thread, in parallel with MAIN,
without the mod touching thread identity, vanilla thread checks or Core synchronisation. All dangerous mechanics live
in Core once.

## Facade
```java
DomainHandle h = NestWorldDomains.open("ae2");      // once per server; Forge peer ⇒ INLINE handle
boolean queued = h.submit(touchedLevels, job);       // MAIN only; false ⇒ caller runs job inline NOW
h.awaitAll();                                        // MAIN only; returns when every submitted job finished
h.isDomainThread();                                  // any thread
h.stats();                                           // telemetry string
```
- `touchedLevels`: every level whose block entities, chunks or block states the job may read or write.
- `job`: runs exactly once, on a domain thread, in submission order (FIFO per handle). Exceptions are caught, logged,
  counted; the next job still runs.

## Core guarantees (NestWorld peer)
1. **Exclusion.** While a job that touches level L is queued or running, MAIN does not start L's block-entity phase,
   L's chunk-task processing, world save, or server stop — Core awaits the job first. MAIN keeps running everything
   else (other levels, entities, players, network).
2. **Acting-main lease.** During the job the domain thread passes Core's main-thread checks for exactly the touched
   levels: `Level.getBlockEntity` (live object, never a ghost copy), `ServerChunkCache.getChunkNow`, loaded
   `getChunk`. An unloaded chunk ⇒ empty chunk, never a blocking hop to MAIN. `MinecraftServer.execute()` from the job
   still queues to MAIN (never runs inline).
3. **No new deadlock.** MAIN never holds a Core lock while awaiting; a job never waits for MAIN.
4. **Fallback.** No NestWorld Core, domains disabled (`-Dnestworld.domains=false`), worker failure, or a submit from a
   non-MAIN thread ⇒ `submit` returns false and the caller runs inline — identical to today's behaviour.

## Not provided (the caller's responsibility)
Mutual exclusion of the mod's OWN shared state against other threads (AE2: P(G) on NetworkStorage ingress), choosing
what is safe to submit, ordering between jobs of different handles.

## Telemetry
Per handle: jobs, inline fallbacks, failures, job ms, MAIN await ms (total/max), queued depth; exposed via
`/nestworld domains` and the inspector.

---

# v2 — Keyed domains (IMPLEMENTED K1, 2026-12-02; CORE-KEYED-DOMAINS-001)

Rationale and the decisions behind it: `docs/contracts/ExecutionDomainKeyed.md` (design, lead 2026-12-02). This section
is the contract a caller may rely on; where it differs from the design it says so ("Open points"). The serial
`DomainHandle` above is unchanged in behaviour: no code path of it changes unless a keyed handle has been opened and
used (every keyed hook returns at once while no keyed claim exists / no keyed job was ever submitted).

## Facade (projects/modapi, `net.nestworld.modapi.domain`, zero Core dependencies)

| type | role |
|---|---|
| `KeyedDomainHandle` | `NestWorldDomains.openKeyed(name)`; never null (stock Forge / disabled ⇒ inline handle) |
| `DomainKey` | `handle.key(identity)`: identity compared by `==`, held weakly; carries Core's per-key state |
| `DomainBackend.openKeyed` | provider SPI, `default` method returning null (old backends keep working) |
| `InlineKeyedDomainHandle` | stock Forge: `submit` false, claims/coupling no-ops, `owns` false, `currentKey` null |

Methods: `key`, `submit(key, levels, job)`, `claim`, `release`, `owns`, `couple`, `uncouple`, `currentKey`,
`isDomainThread`, `awaitAll`, `awaitLevel`, `awaitKey`, `onJobStart`, `stats` (JavaDoc on `KeyedDomainHandle`).

## Component contract — KeyedDomainEngine + ExecutionDomains (keyed adapter)

```
KeyedDomainEngine (src/main/java/net/nestworld/region/KeyedDomainEngine.java), adapted by ExecutionDomains.KeyedHandle

Responsibility:
  Run the jobs of many keys on ONE shared bounded pool, serialising each group, and own the keyed claim snapshot.
Does:
  - per-group FIFO queue; ready groups ordered by the sequence number of their head job (pool size 1 = global FIFO);
  - groups = connected components of couple() edges (union-find, recomputed at the barrier only);
  - claims/releases/couplings/demotions applied at the barrier (MAIN, every keyed job of every handle idle), one
    published epoch for all keys; claims disjoint over all keys of all handles AND the serial domains (I2);
  - per-key diverted BE ticks (Level.tickBlockEntities -> keepOnMain -> one keyed job per key at the phase end);
  - I3: Level.getBlockEntity on a keyed job thread returns null outside the job's group (keyedForeignBeAccess);
  - CORE-WORLDOPS-SAME-DOMAIN: neighbourChanged (kind 1) and comparator-output (kind 2) notifications run inline when
    every reached position is air or owned by the current group; everything else (incl. kind 0, which fires Forge's
    NeighborNotifyEvent, setBlock and scheduled ticks) is queued to MAIN as for the serial domain;
  - G1: Level BE phase / chunk tasks / save / stop wait for keyed jobs touching the level (keyed pending-by-level);
  - multi-requester callMain: every parked keyed job is serviced (FIFO), ExecutionDomains.currentRequester() tells MAIN
    which key a serviced call belongs to;
  - failure => key demotion; onJobStart hook; /nestworld domains telemetry.
Does NOT:
  - protect a mod's own shared state between keys or groups; order groups; retry; drop accepted jobs;
  - give keyed jobs the acting-main lease semantics of the serial EXCLUSIVE job (keyed jobs are owned jobs: own
    group's BEs, published chunk snapshot, typed world ops);
  - start any thread before the first keyed submit.
Threading:
  submit / claim / release / couple / uncouple / await* -> MAIN (submit elsewhere returns false; the others throw or
  return); job bodies -> "NestWorld-Keyed-<n>" pool threads (lease = touched levels); owns / currentKey /
  isDomainThread / stats -> any thread. Engine lock never held while a job, hook or host callback runs.
Invariant:
  I1 a group is never on two threads; I2 claims disjoint; I3 live BE access only inside the own group; I4 FIFO per key
  and per group across its keys; group membership and ownership change only at the barrier.
Failure:
  job throws -> contained, logged, counted, KEY DEMOTED: submit(key) false from then on (caller runs on MAIN), claims
  and couplings dropped at the next barrier; jobs queued before the failure still run once; other groups unaffected.
  BE tick throws inside a diverted-tick job -> per BE, like the serial owned path (not a job failure, no demotion).
  Couple to an unowned position -> dropped at the barrier, coupleUnresolved++. Conflicting claim -> refusedClaims++.
  Pool thread dies -> replaced on the next submit (workerDeaths++).
Lifecycle:
  engine created in ExecutionDomains.install when enabled (-Dnestworld.domains.keyed, default true); pool threads
  start on the first submit; uninstall shuts it down after awaitAllDomains. Pool size -Dnestworld.domains.keyedPoolSize,
  default clamp(floor(logicalCpus x (1 - reserve)) - regionTargetParallelism - 1, 1, 4) (= 1 on a default host).
Evidence/tests:
  KeyedDomainTests (engine, plain Java, standalone and at server start): I1+I4 stress (pool 3; 64 keys x 200 and
  4 keys x 2000 with work), I2 refusal (other key, other handle, serial-domain owner, type), coupling merge/split only
  at the barrier + serialisation + FIFO across keys, demotion, pool 1 == serial order on a recorded 160-job scenario,
  awaits, parallelism, stock-Forge inline handle; negative controls by fault injection (TEST_FAULT 1/2) prove the
  stress and the pool-1 tests fail on a broken engine. KeyedDomainSelfTest (server, -Dnestworld.keyedDomainTest):
  two keys in one level concurrently on the real backend, I3 negative test (foreign BE -> null, counter +1), diverted
  ticks + conservation. Static reasoning: I1 by construction (group in at most one of ready/running, under the lock).
```

## Guarantee table (keyed)

As in `ExecutionDomainKeyed.md` §3 (I1–I4, G1, G3, G4, Barrier, Failure, Temporal), with these precisions:
- Barrier = `KeyedDomainHandle.awaitAll()` on MAIN when every keyed job of every handle is idle. `awaitLevel` and
  `awaitKey` never change ownership.
- I3 refusal = `Level.getBlockEntity` returns null (vanilla "no block entity") + `keyedForeignBeAccess` + an ownership
  report `BlockEntity.keyedForeignBeAccess` (first 20 logged); release gate 0.

## Open points (not decided by the design; K1 implements the conservative option, flagged here)

- **K1-OP1 barrier for a group whose queue never idles.** Options: (a) apply requests only when ALL keyed work is idle
  at `awaitAll` (implemented: MAIN is the only submitter, so the wait is bounded by what was already queued; a busy
  group delays every handle's ownership changes by that wait); (b) per-group barriers (apply a key's requests when its
  group and every group it would merge with are idle) — less waiting, more complex epoch rules. Recommendation: (a) for
  K1–K2, measure the barrier wait on the rig, (b) only if it shows up.
- **K1-OP2 weak key lifetime vs claims.** Implemented: claims keep the `DomainKey` alive; an identity collected while
  its key still holds claims is NOT released implicitly — it is counted as `orphanKeys` in stats (a leak the addon must
  fix). Keys whose identity is gone and that hold nothing are purged at barriers. Alternative: release orphan claims at
  the next barrier (changes the "claims change only on request/demotion/unload" guarantee) — not implemented.
- **K1-OP3 diverted ticks of a demoted key.** Implemented: from the failure until the next barrier its owned BEs are
  still diverted, the keyed submit refuses, and they tick on MAIN in the same tick (exactly once, counted
  `fallbackInline`); after the barrier they are no longer claimed and tick normally.
- **K1-OP4 awaits inside a serviced MAIN call.** A MAIN call serviced for keyed job X must not wait for keyed work (X is
  parked inside it; other groups may be parked on calls queued behind it — MAIN servicing is not nested). Implemented:
  skipped and counted (`nestedServiceAwaits(skipped)`), the same rule the serial domain uses; this weakens G1 inside a
  serviced call. Options: (b) wait only for groups that are neither the requester nor parked on MAIN — needs a parked-
  group registry; (c) forbid level-phase entry points inside serviced calls (fail closed). Recommendation: keep (a) with
  a release gate on the counter for keyed addons, design (b) before pool size > 1 goes live.
- **K1-OP5 G1 for owned jobs costs parallelism.** The design applies G1 to keyed jobs, which are owned jobs. The serial
  domain's owned jobs (`submitOwned`) are exempt from level exclusion today. Consequence: keyed diverted BE ticks
  flushed at the end of a level's BE phase are awaited at that level's next chunk-task poll (MAIN waits). Options:
  (a) as designed (implemented); (b) exempt keyed jobs from G1 like `submitOwned`, relying on I3 + typed world ops.
  Recommendation: decide before K3 with a rig measurement of keyed await time.
- **K1-OP6 interaction with free-running regions and the save rendezvous.** Keyed jobs touch only their claimed BEs,
  diverted on MAIN's BE loop before region dispatch — the same mechanism as the serial owned model. Saves and stops
  call `awaitAllDomains`, which now also waits for keyed work; the free-running-region save rendezvous is independent of
  it. Region threads reading a keyed-owned BE go through RegionChunkView as today (not restricted by I3, which is a
  rule for keyed jobs). Recommendation: no change in K1; K3 rig must include a free-running region adjacent to a
  keyed base.
- **K1-OP7 callMain servicing order with several requesters.** Implemented: one FIFO across all requesters, each call
  tagged with its requester key (`currentRequester()`); no per-requester fairness or priority. Alternative: round-robin
  per requester. Recommendation: FIFO until a rig shows starvation.
- **K1-OP8 CORE-WORLDOPS-SAME-DOMAIN scope.** Inline only for neighbourChanged / comparator-output notifications whose
  reached positions are air or own-group BEs. Non-BE blocks with neighbour behaviour (redstone, pistons) always queue;
  `updateNeighborsAt` always queues (it fires a Forge event to arbitrary listeners). setBlock is never inline (lighting,
  sections, neighbours are shared structures).
- **K1-OP9 couple to an unowned position.** Implemented: dropped at the barrier and counted (`coupleUnresolved`); the
  addon re-requests. Alternative: keep it pending until someone claims the position.

## K1 results (2026-12-02; evidence `/root/perf1b-rig/keyed/`)

Build `1.20.1-47.4.603-core-keyed-domains` (branch `core/keyed-domains` on top of `core/log-hotpath-001`).

| check | result | label |
|---|---|---|
| Engine suite standalone (`java net.nestworld.region.KeyedDomainTests`, no backend) | all PASS incl. stock-Forge inline handle; negative controls: fault 1 → I1 violations 120–253, fault 2 → order differs at index 2 | CONFIRMED |
| Engine suite at server start (`-Dnestworld.keyedDomainTest=true`) | all PASS (stock-Forge test SKIPPED: backend installed) | CONFIRMED |
| Server self-test, pool 2: two keys, one level | ran on `NestWorld-Keyed-0` and `-1` concurrently; I3: foreign BE → null, `keyedForeignBeAccess` +1 exactly, own BE visible → PASS | CONFIRMED |
| Diverted ticks (2 furnaces, 40 ticks) | diverted 80 = ticked by keys 80, conservation 0, claims released → PASS | CONFIRMED |
| Zero behaviour change, owner's addon set (AE2 0.9.7, MM 0.2.0, DimPockets 0.1.0, Mekanism 0.1.1), tmpfs world copy, 9 min | 595 vs 599 and 598 vs 603: identical ERROR signatures, 19 ERROR / 591 exception lines each, 7/7 self-tests PASS; keyed workers=0 (no pool thread started), every keyed counter 0 | CONFIRMED |
| Kill switch `-Dnestworld.domains.keyed=false` | `/nestworld domains`: "keyed: disabled"; engine suite still runs (pure) | CONFIRMED |
| modapi: zero Core dependencies | jdeps: java.*, net.minecraft.*, org.slf4j only | CONFIRMED |
| AE2 addon compatibility | DomainHandle / NestWorldDomains / DomainBackend javap: only the two additive `openKeyed` methods; GridWorker's 10 MethodHandle lookups resolve against the new modapi; addon unit tests (23) PASS | CONFIRMED (the addon resolves modapi reflectively; its unit tests do not load modapi) |

Not covered in K1: a real addon using keys (K2), pool > 1 under a real workload (K3), CORE-WORLDOPS-SAME-DOMAIN inline
path under real neighbour traffic (counters exist, no consumer yet), coupling with a second mod (K4).
Telemetry: K1 has no periodic log line; `/nestworld domains` is on demand and job failures / I3 reports are fault
reports (synchronous, bounded: one demotion per key, first 20 I3 reports logged). Any future periodic keyed line must
use `DiagReporter` (CORE-LOG-HOTPATH-001).

## K1-HOTPATH-COST (2026-12-02)

What every vanilla hook executes while keyed domains are unused (no keyed submit ever / no keyed claim), after commit
"K1-HOTPATH-COST": one static-final read (`KEYED_ENABLED`, folded to a constant by the JIT) and one plain static volatile
boolean read (`keyedStarted` or `keyedClaims`; on x86 a volatile load is an ordinary load) — no ThreadLocal, no map
lookup, no allocation. With `-Dnestworld.domains.keyed=false` the first test is a constant and the hook body is dead code.

| hook (call site) | unused path | before the fix |
|---|---|---|
| `keyedForeignBlockEntity` (Level.getBlockEntity, every non-region call) | `!KEYED_ENABLED \|\| !keyedStarted` | KEYED + engine.started (2 volatiles) |
| `keyedAwaitLevel` (beforeBlockEntities per level per tick; beforeChunkTasks per pollTask) | same | KEYED + ConcurrentHashMap.get(pendingByLevel) |
| keyed part of `awaitAllDomains` (save / stop) | same | KEYED + AtomicInteger read |
| `keyedKeepOnMain` (keepOnMain, per BE ticker per tick, only when no serial claim matched) | `!KEYED_ENABLED \|\| !keyedClaims` | KEYED + snapshot volatile + isEmpty |
| `keyedBeforeBlockChange` (Level.setBlock, any thread) / `keyedBeforeChunkUnload` | same | KEYED + snapshot volatile + isEmpty |
| `keyedFlushDiverted` (end of BE phase per level) | `!KEYED_ENABLED \|\| map.isEmpty()` (MAIN-only IdentityHashMap) | map.isEmpty() |
| `keyedNeighborInline` (only on a domain thread, after the existing LEASE check) / `keyedCurrentKeyOrNull` (callMain) | `!KEYED_ENABLED \|\| !keyedStarted` | KEYED + engine.started |

Publication rules: `keyedClaims` is set to true BEFORE a non-empty keyed snapshot is published and to false only AFTER an
empty one is (engine `Host.claimsPresent`), so a hook that reads false cannot miss a published claim; `keyedStarted` is
set before the pool starts (`Host.started`), i.e. before any keyed job can run, and never reset.

A/B on pi-smoke (348 mods, owner's current addon set: AE2 0.9.14, MM 0.2.0, DimPockets 0.1.0, Mekanism 0.2.0 with
frequencyTickFast + verify 64; same tmpfs world copy for every run; 8 min measured, JFR profile 300 s per run;
alternating 598 = log-hotpath base / 605 = K1 with this fix; evidence `/root/perf1b-rig/keyed/ab/`, `summary.txt`):

| run | serialMs avg (10 min) | serial p95 | MSPT p50 / p95 (median of 1-min windows) | JFR Server-thread samples with a K1 hook frame in the top 3 |
|---|---|---|---|---|
| 598a / 605a | 44.10 / 40.98 | 64.9 / 62.6 | 49.9 / 82.4 — 44.9 / 78.2 | 0 of 27,985 / 15 of 31,829 (0.047 %) |
| 598b / 605b | 42.59 / 44.47 | 65.0 / 68.7 | 48.0 / 78.8 — 50.3 / 82.8 | 0 of 31,368 / 11 of 32,615 (0.034 %) |
| 598c / 605c | 43.97 / 45.09 | 67.8 / 70.2 | 49.1 / 84.7 — 50.9 / 87.9 | 0 of 31,469 / 11 of 30,987 (0.035 %) |
| 598d (noise pair with 598c) | 41.99 | 61.7 | 46.7 / 80.0 | 0 of 32,160 |
| 605 + `-Dnestworld.domains.keyed=false` | 44.40 | 71.3 | 49.2 / 88.4 | **0** of 31,800 |

- Pair differences in serialMs: −3.12, +1.88, +1.12 ms (mean −0.04 ms); 598/598 noise: 598c−598d = 1.98 ms, the four
  598 runs span 41.99–44.10 ms. **No measurable difference** (CONFIRMED within this noise).
- Region threads: 0 K1 hook samples in every run (2 and 1 samples of the pre-existing ExecutionDomains hooks).
- The K1 samples on the Server thread are `keyedForeignBlockEntity` (12 of 15 in 605a), `keyedKeepOnMain` (2),
  `keyedFlushDiverted` (1): the call into the guard itself, ≈ 0.04 % of Server-thread samples ≈ 0.02 ms per 44 ms tick.
  With the kill switch they disappear (0 samples: the JIT folds the static-final test). Optional further step, not
  needed for acceptance: inline the guard at the `Level.getBlockEntity` call site (vanilla patch).
