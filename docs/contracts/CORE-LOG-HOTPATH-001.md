# CORE-LOG-HOTPATH-001 — no synchronous diagnostic log writes on tick threads

Status: IMPLEMENTED (branch `core/log-hotpath-001` from ddd95c522). Follows `STRESS-001-hot-path-logging.md`.

## Evidence that started it
Mekanism rig 60-min soak (`/root/perf1b-rig/mek-unpin/foreign-003/`, `logs/mek-foreign-waits.log`): 15 of 18 MAIN waits
> 100 ms (max 1.45 s) had the lock holder — a region thread — inside `RegionChunkView.reportIfDue → DIAG_LOGGER.info →
TerminalConsoleAppender → FileOutputStream.write`: a console/file append blocked by the disk while the region held
its lock. `reportIfDue` wrote one INFO line every 20,000 getBlockEntity attempts from whichever region thread crossed
the count (~67 lines/min on the owner's server, all "same-region=100.0%").

## Change
- `DiagReporter` (new): one daemon thread `NestWorld-DiagReporter`. `log(...)`: the caller passes already computed
  values, formatting + appender write happen on the reporter thread; never blocks the caller (hand-off bounded at
  10,000 lines, overflow dropped and counted). `every(sec, task)`: time-based reports.
  Rollback / negative control: `-Dnestworld.diagLogAsync=false` (writes on the calling thread again).
- `ChunkViewDiag` (new): the region thread only increments `AtomicLong`s; a report every
  `-Dnestworld.chunkViewDiagPeriodSec` (default 300, 0 = never) on the reporter thread. INFO only when the window had
  cross-region reads or a STALE fallback, DEBUG for an all-same-region window; the WARN (STALE share > 10 % of
  cross-region reads) keeps its threshold. Counter semantics: each counter drained with `getAndSet(0)` — every increment
  in exactly one window; counters are drained one after another (not an atomic cross-counter snapshot), sums exact.
- Periodic lines moved off the tick threads through `DiagReporter.log` — same text, same cadence (owner tools grep
  them), the thread shown in the log line becomes `NestWorld-DiagReporter`:

| site | thread before | change |
|---|---|---|
| `RegionChunkView.reportIfDue` (ChunkViewDiag) | region, under region lock | time-based 5 min, off-thread, DEBUG when all same-region |
| `RegionThread` "avg ms over 200 ticks" | region, **inside the region chunk write lock** | off-thread; DEBUG when the region owns/ticks/defers nothing |
| `NestworldDimensionRegion` "Tick phases avg ms over 200 ticks" (per dimension) | Server thread | off-thread |
| `NestworldDimensionRegion` "BE phase [dim]: due= main= buckets:" (per dimension, every 200 BE phases) | Server thread | off-thread (found in the first after-run, fixed in a follow-up commit) |
| `RegionThreadPool` "regionPool breakdown" | Server thread | off-thread |
| `SaveRendezvousThrottle` "save-rendezvous last ~10s" (already time-based + quiet) | Server thread | off-thread |
| `SerialKpi` "Serial KPI:" | Server thread | off-thread |
| `ServerLevel` "vanilla sub-phases" (patch) | Server thread | off-thread |
| `ServerChunkCache` "chunkSource sub-phases" (patch) | Server thread | off-thread |

## Audit — what else logs from tick threads (not changed; recommendation)
Volume measured on pi-smoke (348 mods, owner's addon set, 11 min after Done, run `ii-589-recommended`):

| logger (thread) | lines/min | kind | recommendation |
|---|---|---|---|
| `compat.ae2.glue.Ae2Compat` WARN "neighbour affinity release failed: IllegalStateException …" (Server) | 52 | **real fault in the AE2 addon** | do not silence; addon owner to fix the cause (an IllegalStateException from NestworldRegion… on every release) |
| `NestWorld/SplitManager` auto-promoted/demoted (Server) | 17 | events (flapping under autoSplit) | keep (events); consider DEBUG when SPLIT-GUARD flapping is fixed |
| `NestWorld/NWJFR` PROMOTE_BEGIN/COMMIT (Server) | 16 | per-event trace | gate behind a trace flag like `ApiOpTrace` (diagnostic trace, STRESS-001 class) |
| `NestWorld/RegionThreadPool` spawned/removed (Server) | ~9 | events | keep |
| `NestWorld/SplitGuard` SHADOW/PREDICT/MEASURED (Server) | 7 | per-decision trace | keep while SPLIT-GUARD is evaluated; then flag |
| `NestWorld/BoundaryManager` layout changed (Server) | 3 | events | keep |
| `NestWorld/TrackerDiag` "REGIONALIZED_TRACKER skip-check over 200 ticks" (Server, ChunkMap patch) | 0 here | periodic, only with `-Dnestworld.regionalizedTracker=true` (off by default) | same treatment as the lines above when that flag is used |
| `NestWorld #28 trace` (LevelChunk patch) | 0 | debug trace, only for a configured trace position | keep (off by default) |
| rate-limited WARNs (`ApiOpTrace` reroute limit, `EntityOwnershipRecheck`, `FeaturePlacementResilience`, BoundaryManager concurrent ghost changes, merge hysteresis) | 0–low | report actual faults/degradations | keep synchronous: they report faults |

## Tests
`LogHotpathTests` (standalone): counters — 8 threads × 250,000 increments while another thread drains continuously,
sum of windows == increments; levels — same-region DEBUG, cross INFO, 5 % STALE no WARN, 20 % STALE WARN;
DiagReporter — 20,000 calls from 4 threads, written + dropped == calls, callers never block. Server run before/after:
see the report (lines per minute by logger and thread, ERROR signatures, self-tests).

## Results (pi-smoke, 348 mods, owner's addon set, tmpfs copy of the world, 9 min after Done each; evidence
`/root/perf1b-rig/keyed/runs/{base595,loghot-597}`, analysis `/root/perf1b-rig/keyed/logvol.py`)

| | base 595 | 597 (this fix) |
|---|---|---|
| lines/min written by region threads (Core diagnostics) | 85.2 (ChunkViewDiag 30.1, RegionThread avg 55.1) | **0** (2 mod lines at startup) |
| ChunkViewDiag lines | 274 in 9 min | 1 (5-min window: 2,944,994 attempts, 325 deep-lock cross-region reads ⇒ INFO, correct) |
| periodic lines written on the Server thread | Tick phases 47.8, save-rendezvous 22.0, regionPool 8.0, sub-phases 9.0, Serial KPI 4.6 /min | moved to NestWorld-DiagReporter; "BE phase" (22/min) found here and moved in the follow-up commit |
| ERROR lines / exception lines / self-tests | 19 / 591 / 7 PASS | 19 / 591 / 7 PASS, identical ERROR signatures |
| memory.events max | 217 → 217 | 217 → 217 |

