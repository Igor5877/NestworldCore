# ExecutionDomain — keyed handles (PROPOSAL, amendment to `ExecutionDomainPrimitive.md`, 2026-12-01)

Status: PROPOSAL only. No Core code exists for it. Author: AE2-UNPIN-001 (addon `nestworld-compat-ae2`, model A).
It amends the DRAFT contract `docs/contracts/ExecutionDomainPrimitive.md` (`net.nestworld.modapi.domain`,
`projects/modapi`: `DomainHandle`, `NestWorldDomains`, `DomainBackend`, `InlineDomainHandle`), which the AE2 grid
worker (model A) is built on today. It follows the Documentation/Implementation Contract of
`docs/NESTWORLD_API_ARCHITECTURE.md`: nothing here is "done" until implementation, class contract, JavaDoc,
threading, failure semantics, architecture entry and tests exist together.

Why: today one `DomainHandle` ("ae2") is ONE serial thread. Model A moved every claimed AE2 grid of every base onto that
thread (rig: 23–29 ms of grid work per tick on one thread). The owner's direction (2026-12-01) is independence from any
single thread — so different grids must be able to run on different threads, while each grid keeps the single-writer
property it has today.

## 1. What stays a Level-1 primitive and what does not

`submit(levels, Runnable)` is, in the vocabulary of the architecture document, a generic closure — the "sanctioned escape
hatch" the API-1 audit warned about. The existing draft accepts that for INTERNAL addons only (not frozen public API) and
compensates with two Core-enforced mechanisms: level exclusion (guarantee 1) and the acting-main lease (guarantee 2), plus
per-position ownership (`claim`/`owns`/`submitOwned`). This proposal does NOT make the closure safer; it only changes HOW
MANY closures of one handle may run at once. Therefore:

- The keyed pool stays internal (`net.nestworld.modapi.domain`, platform-provider SPI side), not `net.nestworld.api`.
- Safety still comes from per-key ownership (what a job may touch) — never from "where the job runs".
- No Core-internal type (Region, RegionThread, Mailbox, …) appears in the surface.

## 2. Facade (additive; the existing methods keep their meaning)

```java
KeyedDomainHandle h = NestWorldDomains.openKeyed("ae2", parallelism);   // Forge peer ⇒ INLINE keyed handle
boolean queued = h.submit(Object key, Set<ResourceKey<Level>> touchedLevels, Runnable job);        // MAIN only
boolean queued = h.submitOwned(Object key, Set<ResourceKey<Level>> touchedLevels, Runnable job);   // MAIN only
void    h.awaitAll();                         // MAIN only: every job of every key submitted so far finished
void    h.awaitLevel(ResourceKey<Level> l);   // MAIN only: every job of every key that touches l finished
void    h.claim(Object key, ResourceKey<Level> l, long[] positions, String[] beTypeIds);   // MAIN only
void    h.release(Object key, ResourceKey<Level> l, long[] positions);                      // MAIN only
boolean h.owns(Object key, ResourceKey<Level> l, long pos);   // any thread, published snapshot
Object  h.currentKey();                       // the key of the job running on the CURRENT thread, else null
boolean h.isDomainThread();                   // any thread of this handle's pool
String  h.stats();                            // per key: jobs, job ms, queue depth; pool: threads, idle, steals
```
`key` is an opaque identity object chosen by the caller (AE2: the `Grid`). Core never dereferences it.

## 3. Guarantees — what changes against guarantees 1–4 of the draft

| # | draft guarantee | keyed amendment |
|---|---|---|
| 1 | **Exclusion** per touched level: while a job touching L is queued/running, MAIN does not start L's BE phase, chunk tasks, save, stop. | Unchanged in meaning, aggregated over keys: MAIN's await for level L waits for the jobs of ALL keys that touch L (`awaitLevel`). Jobs of different keys that touch the same level may run concurrently with EACH OTHER — exclusion is against MAIN, not between keys. |
| 2 | **Acting-main lease** for exactly the touched levels. | Per job (per key), for that job's touched levels. Two concurrent jobs may hold leases on the same level at the same time. The lease never grants authority over positions claimed by ANOTHER key: `owns(otherKey, …)` positions are as foreign to a job as region-owned ones. (Evidence item, see §6: the 2026-12-01 pH2-A hang showed a lease-holder thread blocking in `ServerChunkCache.getChunk` for a position outside its lease — the "unloaded ⇒ empty chunk, never a blocking hop" rule must hold for EVERY level, leased or not, on a domain thread.) |
| 3 | **No new deadlock**: MAIN never holds a Core lock while awaiting; a job never waits for MAIN. | Unchanged, plus: a job never waits for another KEY's job (no cross-key await API). Cross-key interaction is the caller's responsibility and must be non-blocking (tryLock) or ordered (§5.3). |
| 4 | **Fallback**: no Core / disabled / failure / non-MAIN submit ⇒ `submit` returns false, caller runs inline. | Unchanged. Stock Forge peer: `InlineKeyedDomainHandle` (all methods no-op / false). `parallelism=1` MUST behave exactly like today's serial handle (regression gate). |
| FIFO | "FIFO per handle" | **FIFO per key.** No order between keys. A caller that relied on handle-wide FIFO (e.g. "the START phase of grid X runs after the END phase of grid Y") must say so per key or drop the assumption. |
| awaitAll | returns when every submitted job finished; ownership barrier (claims effective, epoch bumped) | Same, over all keys. The ownership barrier becomes per key: claims of key K take effect when K's queue is idle at a barrier; the published snapshot stays one epoch for all keys (owners never see a half-applied barrier). |
| claims | per domain | **per key**: a position is owned by at most one key of one handle; claiming a position owned by another key of the same handle is refused (counted), exactly like a position owned by another domain today. |
| diverted ticks | `flushDiverted` delivers diverted BE ticks of a level as one job per level | Diverted ticks are delivered per owning KEY (one job per key per level), so a claimed BE of key K only ever ticks on K's thread. |

Invariant (stated as a rule, per the template): **one key never runs on two threads at once; a job of key K mutates only
positions claimed for K, its own (caller-side) state, and what the caller serialises itself.**

Failure semantics: job exception ⇒ caught, logged, counted per key, next job of that key runs; worker death ⇒ that key's
remaining jobs fail back to inline on MAIN at the next await (counted, `stats()`), other keys unaffected; a key that is
never submitted again keeps its claims until `release` or server stop.

Lifecycle: opened once per server (Core `ServerStartingEvent`), closed at `ServerStoppingEvent` after `awaitAll`; key
identities are weakly held by Core (a key that became unreachable drops its claims at the next barrier — today's
"grids that lost all nodes give their participants back" moved into Core).

Evidence required before it is "done": unit tests for FIFO-per-key and no-two-threads-per-key; a rig run with ≥ 2 large
grids at parallelism 2 and 1 (identical results incl. the transit and interface ledgers = 0); a stress test of cross-key
tryLock misses; a static audit of the addon statics (§4.4).

## 4. What the AE2 addon must stop assuming FIRST (independent of Core; each is a precondition)

1. **MainService assumes one serial requester** (`glue/MainService.java`: one parked worker; MAIN services "the" pending
   call while waiting a lock; `delegatedFor(grid)` compares with the single current delegation). With N workers, MAIN may
   service calls of several parked keys, and `delegatedFor` must be per requesting key.
2. **Worker identity by thread name**: 17 `isWorkerThread` call sites compare the thread name `NestWorld-Domain-ae2`
   (`GridWorker.isWorkerThread(Thread)`). Must become `handle.isDomainThread()` / `currentKey()`.
3. **flushDiverted one job per level** (Core `ExecutionDomains.flushDiverted`): the addon's barrier logic
   (`GridWorker` overlapStart END barrier, `awaitAll` once per tick) assumes one queue; with keys it must await per level.
4. **Cross-grid access**: today two grids never run concurrently on the worker, so cross-grid P(G) acquisition from a
   phase is rare and tryLock-only (`PLocks`, `ChestGuard.enterGrid` cross-grid branch). With keys running in parallel,
   tryLock misses become a normal outcome; each miss today answers "neutral" (no partial mutation) — that is a GAMEPLAY
   difference if it becomes frequent. Needs either a global lock order (by grid id) or a measured miss rate ≈ 0.
5. **Addon statics** shared by all grids must be audited for multi-writer use: `DeferredTickOps.QUEUE` (drained per grid
   — OK if drained by the owning key only), `OwnedBlockCallbacks.PENDING` (per grid map — OK), `CraftCalcDedupe` EPOCH
   (synchronized), `GridOwnership.CACHE` (MAIN only — OK), `BusTransit` records (per record monitor — OK),
   `GridIterationBufferMixin` (per thread — OK), counters (LongAdder — OK), `ChestGuard` per-thread Ctx (OK). Unknown:
   every other mutable static — a census is part of the precondition.

## 5. Ordering guarantees the addon keeps vs. execution-path timing

Using the architecture document's Temporal / Visibility contract vocabulary. "Execution-path timing, not contractual"
means: the same outcome, observed at a different point within ≤ 1 tick, with no promise to callers; "ordering guarantee"
means something the addon must keep exactly, with evidence.

| item | class | rule / evidence |
|---|---|---|
| T1 overlapStart: END phase of tick T concurrent with MAIN's BE phase of T+1 | execution-path timing, not contractual | Ordering guarantee kept: every world write of a grid phase is owner-executed (transit / guards); AE2 device ticks of one grid stay in AE2's own order (single key). |
| T2 DeferredTickOps (wake/sleep/alert from foreign threads applied at the grid's next phase) | execution-path timing | Ordering guarantee kept: per node, the LAST intent wins (`LATEST_INTENT_WINS` per node, coalesced), applied before any device tick of the next phase. |
| T3 asyncMainService (MAIN-serviced device ticks ≤ 1 tick later) | execution-path timing (owner accepted 2026-11-30) | Ordering guarantee kept: per device, ticks are never reordered or doubled (`dueWhilePending` suppresses a second tick). |
| T4 Core worldOps (neighbour/comparator notifications of worker-side changes applied on MAIN later) | execution-path timing today; proposal CORE-WORLDOPS-SAME-DOMAIN below | `ORDERED_COMMAND` per level: notifications are applied in request order (FIFO queue). |
| T5 BLOCK-CB-QUEUE (cable-bus neighbour callbacks of owned hosts at the next phase start) | execution-path timing; ORDERING guarantee relative to device ticks | `ORDERED_COMMAND` per grid: FIFO; every callback emitted before a phase starts is applied before that phase's device ticks (measured: late 0.0015–0.03 %, all at emission concurrent with a phase start); accounting invariant queued = drained + stale + pending, stale must be 0. |
| T6 LATE-STORAGE-BUS (device tick on MAIN while its target chunk is below FULL) | none (same code, same thread kind as pinned) | — |
| T7 CHEM-P2P-LANE (tunnel tax debited at the next phase) — flag, untested | execution-path timing (energy only) | `ORDERED_COMMAND` sum: total tax identical; transfers unaffected (AE2 ignores the tax result). |
| T8 refused ops (`ownedInlineRefused`, `refusedOps`) | NOT acceptable as timing — a skipped operation | gate 0 (0 in every run). |
| Item conservation | not a timing item: a hard invariant | bus transit ledger (exact at stop, gate 0) and interface ledger (in progress) — any non-zero value invalidates a run. |

## 6. Two further Core proposals (same contract style)

**CORE-WORLDOPS-SAME-DOMAIN** (`src/main/java/net/nestworld/region/ExecutionDomains.java`, `domainNeighbor` /
`drainWorldOps0`). Responsibility: neighbour/comparator notifications requested on a domain thread. Does: when every
neighbour block entity of the notification is owned by the CURRENT key (or has no BE / no neighbour behaviour), apply it
inline on the domain thread; otherwise queue it for MAIN as today. Does NOT: run a foreign owner's neighbour code on the
domain thread. Invariant: a notification is executed by the owner of every BE it reaches. Temporal class: ORDERED_COMMAND
per level, same FIFO as today for the queued part. Evidence needed: census of notifications by target ownership (rig),
then a run with the ledgers = 0 and the BLOCK-CB-QUEUE `late` counter ≈ 0.

**Phase-start hook** (`DomainHandle`): `onJobStart(Object key, Runnable hook)` — Core runs the hook on the domain thread
at the start of every job of that key, before the job body. Lets the addon drain its per-grid queues (DeferredTickOps,
BLOCK-CB-QUEUE, deferred tunnel tax) without patching `GridPhaseGate`. Pure convenience; no new guarantee.
