# Diagnostics (INS-012, SDK 0.3.0)

Local rule engine in the Core (no neural network). Rules are data (`nestworld/inspector/diagnostics/rules.json` in the
Core: id, component, level, thresholds, expected range, causes, advice, article ids, action ids); each rule names a
small Java predicate. The verdict is a pure function of one input value (the last 60 s of the 1 s history + Core
counters), so every rule is tested on recorded inputs. Diagnostics never change anything.

`diagnostics().getActiveIssues()` → the MATCH findings as `Issue`; `diagnostics().explain(window)` → every rule's
verdict (`MATCH`, `NORMAL`, `NO_DATA`) plus a summary text and level.

## Confidence
- `CONFIRMED` — the finding is a direct measurement or a Core counter ("MSPT above 50 ms for 12 s", "12 units dropped").
- `SUSPECTED` — a likely cause inferred from measurements ("MAIN waits, not computes: locks / IO / regions").
- `CORRELATED` — happened together, causality not established (a shadow-sleep prediction, a hot chunk in a slow region).
- `NO_DATA` — the source needed to decide is absent ("cause unknown"); such a rule never raises an active issue.

## Rules
| id | what | norm / threshold | source |
|---|---|---|---|
| diag.main.overload | MAIN over budget | mean MSPT > 50 ms for ≥ 10 consecutive seconds (CRITICAL > 100 ms); single long ticks = spike | history mspt, msptMax, serial/wait |
| diag.main.stall | MAIN completed no tick for whole seconds | ≥ 2 s without a completed tick, or one tick ≥ 2 s (CRITICAL ≥ 10 s); seconds before the first tick do not count | history mspt, msptMax |
| diag.region.overload | region over its round budget | own tick mean > 40 ms, or tick debt at its cap | region rings, FIFO stats |
| diag.maindeps.sequential | one MAIN-DEPS group dominates | largest group > 50 % of all group time | MAIN-DEPS |
| diag.sleep.redundant | mostly idle calls (shadow prediction) | ≥ 80 % predicted idle over ≥ 1000 ticks | logical-sleep shadow layer |
| diag.jvm.gc | GC pressure | pauses > 50 ms/s (5 % of wall time) or heap after GC > 85 % of max | GC notifications |
| diag.queue.backlog | queue at its bound | tick debt at cap ≥ 10 s, or mailboxes > 10 000 and growing | region queues |
| diag.main.waits | MAIN waits more than it computes | over-budget tick with wait > own CPU | serial KPI |
| diag.rounds.lost | work lost/deferred by overload | any LOAD-class loss unit in the window | NestworldFaults |
| diag.rounds.repeated | repeated rounds | always NO_DATA in production (test probes only) | — |
| diag.mods.failures | mod failures | any FAULT event; a new quarantine = CRITICAL; a machine already in quarantine = WARNING with 0 new failures | NestworldFaults, quarantine |
| diag.maindeps.returns | groups returned to MAIN | any stock return / refusal / demotion / release / verify failure | MAIN-DEPS |
| diag.generation | chunk work dominates the tick | chunk phases > 30 % of an over-budget tick, or bulk generation capped | dimension phases, backpressure |
| diag.backpressure | MAIN paced by a free-running region | MAIN waits > 100 ms/s for ≥ 5 s | NestworldFaults BACKPRESSURE_WAIT |

Negative cases built in and tested: a single spike is not sustained overload; idle CPU at stable 20 TPS raises no
finding (load rules only have a "high" direction); a gap in the history is skipped, never read as 0; an executed-late
round (OVER_BUDGET) is not a loss.

Article ids come from the Core knowledge pack (`core.tps-mspt`, `core.regions`, `core.maindeps`, `core.quarantine`,
`core.pins`); action ids from the action registry (`core.incident.record`, `core.quarantine.validate`,
`core.quarantine.resume`). Each action still needs its own permission and preview.

## Tests
`net.nestworld.inspect.telemetry.TelemetrySelfTest` (pure Java, no Minecraft): rings, history, incident policy, every
rule with positive and negative synthetic inputs, plus recorded inputs from a real server (`*.json` fixtures:
`{"input": …, "expect": {ruleId: MATCH|NORMAL|NO_DATA}}`, captured with section `core.diagnostics` view `input`).
