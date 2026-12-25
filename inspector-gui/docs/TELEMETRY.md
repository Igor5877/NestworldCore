# Server telemetry (SDK 0.3.0, Core INS-009 / INS-010 / INS-012 / INS-013 / INS-026)

The Core serves its telemetry as protocol v3 sections. Each SDK request below maps to one section; the same request
works on the `DemoProvider` (invented, marked `Source.DEMO`) and on the `NetworkProvider` (real server). A server
without the section answers `UNAVAILABLE` with a reason (older Core) or `DENIED` (no permission) — never demo data,
never zeros.

| SDK call | request | section | permission | server thread | collected |
|---|---|---|---|---|---|
| `server().getDetails()` | `ServerDetailsOf` | `core.server` | VIEW_SERVER | collector | per request, from the collector's 1 s sample |
| `server().getRounds(dim, region, s)`, `regions().rounds(id, s)` | `Rounds` | `core.rounds` | VIEW_SERVER | collector | per request (Core counters) |
| `regions().getDetails(id)` | `RegionDetailsOf` | `core.region` (args `dim`, `id`) | VIEW_SERVER | collector | per request; rates need two requests |
| `tasks().threads()`, `tasks().executors()` | `Threads`, `Executors` | `core.threads` | VIEW_EXECUTORS | collector | ON DEMAND: thread CPU is sampled only while requested |
| `tasks().mainDeps()`, `tasks().mainDepsGraph(p, n)` | `MainDepsOverview`, `MainDepsGraph` | `core.maindeps` | VIEW_ALL_MACHINES | MAIN, 2 ms budget | per request |
| `machines().getTop(q)` with `DIMENSION`/`REGION`/`CHUNK` | `MachineTop` | `core.machines` | VIEW_ALL_MACHINES | collector | per request |
| `machines().blockContext(dim, x, y, z)` | `BlockContextOf` | `core.block` (personal) | VIEW_SELF (+ ownership) | MAIN, 2 ms budget | per request; target re-validated |
| `machines().sleep()` | `SleepState` | `core.sleep` | VIEW_SERVER | collector | per request |
| `machines().quarantine()` | `QuarantineState` | `core.quarantine` | VIEW_SERVER (positions: VIEW_ALL_MACHINES, errors: VIEW_ADMIN_LOGS) | collector | per request |
| `server().getTelemetry(tier, series, n)` | `TelemetryHistory` | `core.telemetry` | VIEW_SERVER | collector | rings always kept (see HISTORY.md) |
| `server().compare(series, a0, a1, b0, b1)` | `HistoryCompare` | `core.telemetry` (view compare) | VIEW_SERVER | collector | per request |
| `server().getEvents(since, kind, n)` | `TelemetryEvents` | `core.telemetry` (view events) | VIEW_SERVER | collector | event ring always kept |
| `diagnostics().getActiveIssues()` | `ActiveIssues` | `core.diagnostics` (fallback `core.alerts`) | VIEW_SERVER | collector | rules evaluated per request |
| `diagnostics().explain(s)` | `ExplainState` | `core.diagnostics` (view explain) | VIEW_SERVER | collector | per request |
| `diagnostics().incidents()`, `incident(id, part)` | `Incidents`, `IncidentPartOf` | `core.incidents` | VIEW_SERVER (part `raw`: VIEW_ADMIN_LOGS) | collector | records written off MAIN (INCIDENTS.md) |

Raw access to any field the typed models do not carry: `server().getSection(id, args)` (e.g. `core.region` with
`{"id": 3, "dim": "minecraft:overworld", "chunkPage": 0}` for the chunk pages of a region).

## Rules that hold for every field
- A missing measurement is `Measure.unknown` / absent, never 0. Rates need two observations: the first answer after a
  pause says "warming" (`RegionDetails.unavailable["rates"]`, thread `cpu` unknown).
- Every share names its denominator (`core.machines` `meta.denominator`, MAIN-DEPS `shareDenominator`).
- What the Core cannot measure is UNAVAILABLE with a reason: repeated rounds (test probes only), per-machine cost (the
  Core times block entities per type on MAIN and per chunk on all threads), blocked/waited thread TIMES (JVM contention
  monitoring off), save-rendezvous wait time, per-machine sleep state.
- Availability (LOADING … ERROR) and health (NORMAL … UNKNOWN) are separate.

## Server (`ServerDetails`)
versions (core, minecraft, forge, java, jvm, os, inspectorProtocol), uptime, TPS, tick percentiles over 1 s / 10 s /
60 s (`TickWindow`: ticks, mean, p50, p95, p99, max — nearest rank over vanilla's per-tick durations, read once per
second by the collector; `ticksNotRead` counts ticks it could not read), process and system CPU (share of ALL
processors), memory (`MemoryInfo`), GC (count, old-generation count, total pause, pause in the last 60 s), players,
dimensions, subsystems (region system, free-running, noLostWork, quarantine, secondary backpressure, domains, MAIN-DEPS,
logical sleep, serial KPI, auto-pin), queues (free-running FIFO depth, max tick debt and its cap, mailboxes, domain
pending), errors by class FAULT / LOAD / POLICY (events, units, loss units; never summed together).
`ServerOverview.msptP50/P95/P99` are filled from the same ring (10 s window; unknown on older Cores).

## Regions (`RegionDetails` from `core.region`)
`mode`: REGION (barrier), FREE_RUNNING, DISABLED (thread crashed repeatedly), RETIRED. `executor`: the region thread.
`counters`: `tps` (rounds executed per wall second), `pacePct` (= tps / 20), `msptAvg/P95/Max` (the region's own
100-round ring), `tickDebt`, `fifoDepth`, `mailbox`, `outboundPending`, `entities`, `localTick`, `slowestPerSec`
(how often it was the slowest region of a barrier round: every barrier region waits for it),
`mainWaitMsPerSec` (MAIN waited for its full queue), `roundsExecuted`, `notExecuted:<category>` (emergency_skip,
quarantine, overload_loss, save_pause; units as counted by the Core), `influence.*`, `lag.*`. `unavailable`:
roundsRepeated, dependencyGroup (MAIN-DEPS groups do not run inside regions), machines (not counted per region).
The raw section adds `overloadReason` (DISABLED, STALLED, DEBT_CAP, ROUND_OVER_BUDGET), neighbours, split/merge
history and paged chunk geometry with measured decayed cost (`chunks.list[].c`, `decayedMs`, `borderBand`).
A simulation region is never an owner (`owner: none`).

## Rounds (`RoundsReport`)
Every Core counter key (class, reason, outcome, loss, category, kind, dimension, region, events, units) plus the
per-category totals and the changes in the last `windowSeconds`. Categories keep apart: emergency skip (a mod threw;
never re-run), quarantine (ticks deliberately not run), overload loss, overload signal (executed in full, late — not a
loss; BACKPRESSURE_WAIT units are milliseconds of MAIN wait), sleep (shadow mode never skips: nothing counted), save
pause.

## Threads (`ThreadsSnapshot`, administrators)
MAIN, region threads, execution domains (generic: whatever registered them), keyed (MAIN-DEPS) pool, worldgen, IO,
prefetch, Inspector, Netty. Per thread: state (RUNNING, WAITING_FOR_WORK, WAITING_ON_LATCH, PARKED,
BLOCKED_ON_MONITOR, SLEEPING, IO_OR_NATIVE, UNKNOWN), JVM state, lock kind and owner, CPU ms / % in the window,
region queue, last ≤ 30 intervals (start, end, CPU ms, state) for a thread timeline. `mainWaits`: what MAIN waited
for — barrier rounds per phase, free-running backpressure, domain awaits, keyed phase end (+ the serial KPI split);
`notMeasured` names the waits the Core does not time separately. `Executors()` returns the same data as INS-034
`ExecutorInfo` (busy = CPU share; cpu = ms/s).

## MAIN-DEPS (`MainDepsSummary`, `DependencyGraph`)
State, policy, providers, group size distribution (positions per group in log2 buckets), largest groups with their
share of all group time, independent groups, returns to MAIN with reasons (stock returns, refused submissions,
demotions, releases, verify failures), analysis/sync cost, ACTIVE conflicts (concurrent writers, foreign access —
must be 0), the last survey's MAIN routes. Graph pages: nodes (bounds, not positions), ACTIVE edges
(`serialized_with`, `shared_resource` with the writer as owner) and POTENTIAL edges (`contact` between types).

## Machines by area
`MachineQuery.groupBy` = `DIMENSION`, `REGION` or `CHUNK` → `core.machines`: all-thread decayed chunk cost
(`msPerTick` ≈ estimated ms per second / 20), `share` of the sum of all measured chunks, `count` = chunks with cost.
`GROUP` → use `tasks().mainDeps()`. `MOD` / `TYPE` keep the MAIN-cost path (`core.mods`). Raw `core.machines` with
`by=mod` adds all-thread per-mod cost, calls per second, µs per call, MAIN share, execution mode (pins), quarantined
count; `by=type` adds pins, quarantine, sleep contract and survey contacts.

## Block context (`BlockContext`)
The server re-validates the target (ray trace / reach), never loads a chunk. A player sees only blocks the ownership
providers say are theirs (no provider = `ownership_unknown`). Facts: block, block entity, quarantine state of that
position, sleep contract of the type, measured chunk cost; administrators also get region, mode, executor and
execution owner (domain/keyed). `diagnosis` is "quarantined: …" or "cause_unknown" — never invented. The v2 `lookAt`
(`machines().lookAt`) is unchanged.

## Sleep (`SleepReport`) and quarantine (`QuarantineReport`)
Sleep: UNAVAILABLE when the Core build has no logical-sleep layer, DISABLED when it is off; otherwise per contracted
type: enabled / reason sleep is impossible, adapter (audit evidence + jar hash), wake sources and wake events, ticks,
empty calls that WOULD be skipped, mismatches (violations + wake misses), measured saving upper bound. Next tick per
machine: not published (UNAVAILABLE).
Quarantine: enabled, threshold/window, isolation level actually supported (one block-entity ticker), allowed actions
(`core.quarantine.validate` DIAGNOSTIC, `core.quarantine.resume` MODIFY with confirmation), entries (state, reason,
failures, skipped ticks, since), history.

## Measured cost (INS-018)
Test server, Core build 712, 5 players, about 225 entities, 90 s windows, medians of 18 windows of 100 ticks:
| configuration | MSPT mean | p50 | p95 | p99 | process CPU, cores | allocation, MB/s |
|---|---|---|---|---|---|---|
| Inspector off (2 runs) | 2.78 / 2.64 | 2.36 / 2.26 | 4.52 / 4.50 | 7.15 / 6.54 | 0.45 / 0.46 | 29.2 / 28.3 |
| on, no client (2 runs) | 2.78 / 2.83 | 2.43 / 2.51 | 4.83 / 4.79 | 6.98 / 7.04 | 0.47 / 0.47 | 28.0 / 27.8 |
| 1 administrator, 8 streams | 2.41 | 2.19 | 3.97 | 6.04 | 0.44 | 27.0 |
| 5 administrators, 8 streams each | 2.43 | 2.13 | 4.06 | 5.61 | 0.43 | 26.8 |

No cost above noise was found. The lower numbers with administrators come from the order (the same server had run longer),
not from the Inspector. Traffic: about 5.9 KB/s per administrator with 8 telemetry streams. The collector spends about
2.2 ms per second on telemetry without clients (its own thread). Not measured: many regions, a loaded modpack.

## Map, objects, tasks (SDK 0.4.0)
`core.map` and `core.object` read the same per-chunk window, chunk snapshot and owner lookups as the sections above. The
task list is joined in the SDK from `core.threads`, `core.region` and `core.maindeps`. Nothing is collected twice. See
MAP-OBJECTS-TASKS.md.
