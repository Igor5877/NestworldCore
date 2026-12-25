# Inspector telemetry sections (protocol v3) — INS-009 / 010 / 012 / 013 / 026

Server side: `src/main/java/net/nestworld/inspect/telemetry/` (sections on the v3 section SPI of
`InspectorProtocolV3.md` §4; transport, permissions and limits unchanged). SDK side: `compat/nestworld-inspector-sdk/docs/`
TELEMETRY.md, DIAGNOSTICS.md, HISTORY.md, INCIDENTS.md.

## Cost rules (INS-018)
- No tick-thread code was added: the Core's hot paths (block-entity loop, region rounds, `RegionChunkView`) are
  unchanged. The only always-on work runs once per second on the existing Inspector collector thread (tick ring fed
  from vanilla `tickTimes`, one history sample, events, incident triggers) plus a watcher thread that reads
  `server.getTickCount()` four times per second.
- Everything expensive is built only when a client with the permission asks (thread CPU sampling, region rates and
  chunk pages, machine aggregation, MAIN-DEPS tables, diagnostics evaluation, incident detail) and is bounded (pages
  ≤ 256 rows, ≤ 512 threads, ≤ 4096 chunks scanned per region, MAIN sections ≤ 2 ms budget).
- Non-personal collector sections are shared between sessions with the same grant fingerprint (transport rule).

## Sections
| id | permission | thread | ops / args | top-level keys (delta units) |
|---|---|---|---|---|
| `core.server` | VIEW_SERVER | collector | get | t, versions, uptimeS, tick{tps,w1s,w10s,w60s,budgetMs,ticksNotRead}, kpi, cpu, memory, gc, players, dims, subsystems, queues, errors{FAULT,LOAD,POLICY}, alerts, longTicks10m |
| `core.region` | VIEW_SERVER | collector | get/page: dim, sort (tick, debt, entities, id), page, size ≤ 256 → `r:<dim>#<id>` rows + page; get/detail with id + dim: region, chunks (chunkPage, chunkSize ≤ 512) | t |
| `core.rounds` | VIEW_SERVER | collector | windowS 1..120, dim, region | keys[], categories{}, window{}, windowS, legend{}, truncated, t |
| `core.threads` | VIEW_EXECUTORS | collector | get | `t:<threadId>`, groups, states, mainWaits, domains, keyed, t, windowMs, contention |
| `core.maindeps` | VIEW_ALL_MACHINES | MAIN (2 ms) | get; graph (or view=graph): page, size ≤ 256 | state, sizeDistribution, summary, largest, shareDenominator, returnsToMain, cost, activeConflicts, survey, t / nodes, edges, potential, page, legend |
| `core.machines` | VIEW_ALL_MACHINES | collector | by mod/type/dimension/region/chunk (group, machine → unavailable), kind, filter, page, size, sort | `m:<key>`, page, meta{by, method, denominator, mainDenominator}, t |
| `core.block` | VIEW_SELF, personal | MAIN (2 ms) | pos?, dist (as v2 lookAt) | dim, hit, pos, visible, vis, reason, block, be, quarantine (players: state only), diagnosis; sleep, cost, chunk/region/executionOwner (admins) |
| `core.sleep` | VIEW_SERVER | collector | get | availability, reason, mode, nextTick, `type:<id>` |
| `core.quarantine` | VIEW_SERVER (+VIEW_ALL_MACHINES positions, +VIEW_ADMIN_LOGS errors) | collector | get | enabled, threshold, windowMs, isolationLevel, actions, active, hiddenEntries, `q:<id>`, history, t |
| `core.telemetry` | VIEW_SERVER | collector | get: tier 0..3, series (comma list), max ≤ 1440; compare: series, a0, a1, b0, b1 (epoch s); events: sinceMs, kind, max ≤ 512 | tier, step, n, end, t, s{series: int[] centi}, max{}, units{}, budget / series, unit, a, b, deltaMean, ratioMean / events, total, dropped |
| `core.diagnostics` | VIEW_SERVER | collector | get (active), explain (all verdicts), rules, input (the rule input as JSON); windowS 10..300 | `f:<findingId>`, summary, t / `r:<ruleId>` / json |
| `core.incidents` | VIEW_SERVER (raw: VIEW_ADMIN_LOGS; stacks also VIEW_EXECUTORS) | collector | get (list + status); detail: id, part; raw: id | `i:<id>`, status / id, part, d |
| `core.map` | VIEW_SELF; players: ownership rules | MAIN, 2 ms | dim, area {minX,minZ,maxX,maxZ} blocks, zoom 0..6, layer, from, max ≤ 4096 | `h`, `c:<cellX>,<cellZ>` = {loaded, region, machines, entities, value as float bits}, `o:<cellX>,<cellZ>` = up to 3 machine positions; or unavailable = reason |
| `core.object` | VIEW_SELF; players: ownership rules; GROUP: VIEW_ALL_MACHINES; REGION: VIEW_SERVER | MAIN, 2 ms | kind MACHINE, GROUP, REGION + id, or AT + dim + pos; max ≤ 4096 | `objects`; or unavailable = reason |

Map cells: an absent cell of `[h.from, h.to)` has the status `h.fill` (NOT_LOADED for staff, HIDDEN for players). region:
`MIN_VALUE` = none, `MIN_VALUE + 1` = several; -1 machines or entities = unknown; NaN = value unknown. `h.complete` = false:
continue at `from = h.to`.

Encodings: history values are centi-units (value × 100) in int arrays, `Integer.MIN_VALUE` = no data. Unknown
numbers are omitted, never 0. Shares carry a named denominator.

## Actions (registered in the v3 action registry)
| id | permission | risk | what |
|---|---|---|---|
| `core.incident.record` | VIEW_ADMIN_LOGS | DIAGNOSTIC | manual incident record (param note) |
| `core.quarantine.validate` | VIEW_SERVER | DIAGNOSTIC | re-validates a quarantine entry on MAIN (loaded chunks only) |
| `core.quarantine.resume` | MANAGE_QUARANTINE | MODIFY | resumes a quarantined block-entity ticker after re-validation; skipped ticks are not replayed |

## Settings (v3 settings registry, provider core, live; scopes session and persistent)
`inspector.incident.auto`, `.beforeS`, `.afterS`, `.hangMs`, `.budgetSustainS`, `.cooldownS`, `.maxPerHour`,
`.quotaMiB`, `.maxFiles`, `.retentionDays`, `.jfr` — start values from `config/nestworld/core.toml` or `-Dnestworld.inspector.incident.<name>`
(no number or outside the range: default, logged).

## Files
`<server dir>/nestworld-inspector/incidents/<id>.json.gz` (+ `<id>.jfr`; `<id>.open` while open). Written by the
`NestWorld-Inspector-Incidents` thread only.
