# ExecutionDomain — keyed domains (DESIGN, 2026-12-02) — amendment to `ExecutionDomainPrimitive.md`

Status: DESIGN DECISION by the lead (owner direction 2026-12-01: "максимально незалежність від одного потока", done in
small separately shippable steps). Not implemented. Inputs: the AE2 line's proposal
(`ae2-next:docs/contracts/ExecutionDomainKeyed-PROPOSAL.md`) and the Mekanism line's CR-1..CR-4
(`mek-unpin-001:docs/compat/MEKANISM-UNPIN-PLAN.md` §4). Both asked for the same shape; this document is the single
version a Core agent implements. It follows `NESTWORLD_API_ARCHITECTURE.md` (Definition of Done: implementation +
contract + JavaDoc + threading + failure semantics + tests are one change) and the GMEIL vocabulary.

## 0. Scope and non-goals
- INTERNAL-FIRST, like the draft it amends: `net.nestworld.modapi.domain` in `projects/modapi` (zero Core deps, inline
  backend on stock Forge), consumed by NestWorld compat addons. Not frozen public Mod API. A job is still a closure, so
  safety never comes from "where it runs" but from what the key OWNS (claims) — unchanged principle.
- No Core-internal type (region, mailbox, thread) in the surface. No mod-specific code in Core.
- Not in this design: cross-owner resource transfer (Mekanism CR-4) — separate closed typed message, later.

## 1. Model
A **key** is one single-writer unit of a mod (AE2: a grid; Mekanism: a dependency island). A **group** is the unit of
serialisation: by default one key = one group. Core runs the jobs of one group strictly one at a time, FIFO, on any
thread of ONE shared bounded pool (`NestWorld-Keyed-<n>`); different groups run in parallel. There is no thread per
key and no pool per mod: one pool for the whole server, sized by the CPU planner (default: region-thread budget
permitting, min 1), so adding mods adds queues, not threads.

Decisions where the two proposals differed:
1. **Key type**: `DomainKey`, obtained from `handle.key(Object identity)` (identity compared by `==`, weakly held). Core
   keeps per-key state on the `DomainKey`; callers keep the `DomainKey`, not a map lookup per call.
2. **Keyed jobs are always owned jobs**: they may touch only positions claimed by their own key (+ published chunk
   snapshots, + typed world ops queued to MAIN). The full acting-main lease (draft guarantee 2) stays ONLY on the
   existing serial handle's exclusive jobs. This is the Mekanism line's G2 rule; it removes the "two leases on one
   level" question from the AE2 proposal.
3. **Coupling instead of shared keys** (new, answers "AE2 grid #1 + the Mekanism machine hall on one actor" without the
   addons knowing each other): `handle.couple(key, level, pos)` declares "my key must be serialised with whichever key
   owns `pos`". Core keeps a union-find over keys of ALL handles; a group = one connected component. Coupled keys keep
   their own claims and stats, but never run concurrently, and a job of one may synchronously call into positions of
   the other (same thread, stock-Forge ordering between them). `uncouple` at a barrier. This is the Core form of the
   vision's principle 2 (units of parallelism = dependency islands); each addon only names positions it touches.
4. **Parallelism 1 is a regression gate**: with pool size 1 and no coupling the keyed handle must behave exactly like
   today's serial handle (same order per key, same barriers).

## 2. Facade (additive; the existing `DomainHandle` is unchanged)
```java
KeyedDomainHandle h = NestWorldDomains.openKeyed("ae2");            // stock Forge ⇒ inline handle
DomainKey k = h.key(identity);
boolean h.submit(DomainKey k, Set<ResourceKey<Level>> touched, Runnable job);   // MAIN only; false ⇒ run inline NOW
void    h.claim(DomainKey k, ResourceKey<Level> l, long[] pos, String[] beTypeIds);   // effective at next barrier
void    h.release(DomainKey k, ResourceKey<Level> l, long[] pos);
boolean h.owns(DomainKey k, ResourceKey<Level> l, long pos);        // any thread, published snapshot
void    h.couple(DomainKey k, ResourceKey<Level> l, long pos);      // effective at next barrier
void    h.uncouple(DomainKey k, ResourceKey<Level> l, long pos);
DomainKey h.currentKey();  boolean h.isDomainThread();              // any thread
void    h.awaitAll();  void h.awaitLevel(ResourceKey<Level> l);  void h.awaitKey(DomainKey k);   // MAIN only
void    h.onJobStart(DomainKey k, Runnable hook);                   // runs on the job's thread before each job of k
String  h.stats();
```

## 3. Guarantees (diff against `ExecutionDomainPrimitive.md` 1–4)
| # | keyed rule |
|---|---|
| I1 | One group never runs on two threads at once (so one key never does). |
| I2 | Claims are disjoint over all keys of all handles; a conflicting claim is refused at the barrier and counted. |
| I3 | A keyed job reaches live block entities only at positions of its own GROUP; any other live access is refused through the existing owner assertion (`keyedForeignBeAccess`, release gate 0). Chunk reads: published snapshot. World writes: typed world-op queue, applied by MAIN in request order — or inline when every affected block entity belongs to the current group (CORE-WORLDOPS-SAME-DOMAIN). |
| I4 | FIFO per key; no order between groups. Within a group, jobs run in submission order across its keys. |
| G1 | Exclusion against MAIN: MAIN does not start level L's block-entity phase, chunk tasks, save or stop while any keyed job touching L is queued or running (`awaitLevel`). Keyed jobs touching the same level may run concurrently with each other. |
| G3 | No new deadlock: MAIN holds no Core lock while awaiting; a job never waits for another group; `callMain` (BARRIER_MAIN_SERVICE) is serviced for SEVERAL parked requesters, each identified by its group. |
| G4 | Fallback: no Core / disabled (`-Dnestworld.domains.keyed=false`) / pool failure / non-MAIN submit ⇒ `submit` false, caller runs inline. Stock Forge: inline handle, claims and coupling are no-ops. |
| Barrier | Claims, releases, couple/uncouple of a group take effect when that group's queue is idle at a MAIN barrier; the published ownership snapshot is one epoch for all keys. Group merges/splits happen only there. |
| Failure | Job exception ⇒ contained, logged, counted per key, the KEY IS DEMOTED: its claims are released at the next barrier and `submit` returns false from then on (the addon falls back to MAIN). Never retried. Other groups unaffected. |
| Temporal | Execution-path timing is not contractual (≤ 1 tick). Ordering guarantees are per key (ORDERED_COMMAND); world ops are ORDERED per level. |

## 4. Stages (each shippable; nothing later is promised by an earlier one)
- **K1 Core**: backend in `ExecutionDomains` (per-group FIFO + shared pool + union-find + barriers + multi-requester
  `callMain` + per-key diverted ticks), facade in `projects/modapi`, inline handle, contract merged into
  `ExecutionDomainPrimitive.md` v2, `/nestworld domains` telemetry. Tests: I1 under contention; I2 refusal; I4; coupling
  merges/splits only at barriers and serialises; `keyedForeignBeAccess` negative test; failure ⇒ demotion; pool size 1
  ≡ serial handle; stock-Forge inline. No addon uses it yet ⇒ zero behaviour change on any server.
- **K2 AE2 addon preconditions** (AE2 proposal §4: MainService per requester, worker identity by `currentKey()`, per-key
  diverted ticks, cross-grid policy, statics census), still at pool size 1.
- **K3** pool size > 1 on the rig with ≥ 2 large grids: transit + interface ledgers 0, detector 0, results identical to
  pool size 1; then the owner's server.
- **K4 Mekanism islands on keys** + `couple` with the AE2 grid they exchange with (Mekanism plan M3/M4) — only if K3's
  measured gain and the M2 census still justify it.
