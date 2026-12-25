# Telemetry history (INS-013, SDK 0.3.0)

The Core keeps a fixed-size, in-memory history; it never changes the world and is not persisted (an incident record
keeps the part around an incident, see INCIDENTS.md).

| tier | step | length | series | aggregation |
|---|---|---|---|---|
| 0 | every server tick | 1200 ticks (60 s) | `mspt` | the tick's own duration |
| 1 | 1 s | 300 points (5 min) | all | the collector's 1 s sample |
| 2 | 10 s | 360 points (1 h) | all | mean, plus `<series>.max` |
| 3 | 60 s | 1440 points (24 h) | all | mean, plus `<series>.max` |

Series (unit): tps, mspt, msptP95, msptMax (ms), serialMs, waitMs, parallelMs (ms per tick, serial KPI), heapUsedMb,
heapAfterGcMb (MiB), gcPauseMs (ms per second), gcCount, cpuProcessPct (% of all processors), players, chunks, regions,
frQueueDepth, frTickDebtMax (ticks), mailboxDepth, bpWaitMs (ms per second MAIN waited for full region queues),
faultEvents, loadEvents, lossUnits (per second). Missing points are NaN (`Measure` unknown), never 0.

Memory budget (arrays, deterministic): 22 series × (300 + 2·360 + 2·1440) floats + slot times + tick ring
(1200 × 12 B) + event ring (512 events, ≈ 256 B each) ≈ 493 KiB; the older v1 history (`core.history`, 9 series ×
2760 floats ≈ 100 KiB) is unchanged. The figure is computed from the array sizes and
reported by `/nestworld inspector` (`historyBudgetKiB`); on a test server heap use with and without it did not differ beyond noise.
The brief's starting tiers were kept: they fit the budget, and tier 0 at 1200 ticks covers the 30 s "before" window of
an incident with margin.

`server().compare(series, aFrom, aTo, bFrom, bTo)` compares two intervals (epoch seconds) with the finest tier that
covers the start of each (n, mean, min, p95, max, delta and ratio of means).

Events (`server().getEvents`): GC, GC_OLD (aggregated per second: count + pause), SAVE (save rendezvous), GENERATION
(bulk chunk generation capped by secondary backpressure), QUARANTINE (count changed), LOAD_PEAK (a second with a tick
over 100 ms), FAULT (failure events counted by the Core), HANG (MAIN stalled / resumed), INCIDENT, SPLIT, MERGE.
Ring of 512, oldest dropped (counted).
