# SERIAL-KPI-001 — serial vs parallel milliseconds per tick

Status: implemented (commit "Core: SERIAL-KPI-001 …" on `core/kpi-menu`), tested on a 4-CPU test copy of the
island clone (`/root/core-b-test`). Not deployed anywhere.

## Why

docs/NESTWORLD-VISION.md names one yardstick: **serial milliseconds per tick** — the part of a tick that does not
shrink when cores are added. This change measures it on a running server, read-only.

## What is measured (per server tick n)

| number | definition |
|---|---|
| `tickMs` | wall time ServerTickEvent START(n) → END(n) (the span vanilla `tickTimes` covers) |
| `serialMs` | Server-thread CPU time START(n) → END(n) (`ThreadMXBean.getCurrentThreadCpuTime()` delta) |
| `waitMs` | `tickMs − serialMs`: Server thread parked or blocked (region rounds, domain barriers, futures, locks, IO, page faults, or descheduled by the OS) |
| `interTickMs` | Server-thread CPU END(n) → START(n+1) (tasks run while waiting for the next tick). Reported, NOT part of `serialMs` |
| `parallelMs` | sum of CPU-time deltas START(n) → START(n+1) of the **parallel** thread groups |
| `serialFraction` | `serialMs / (serialMs + parallelMs)` |
| `amdahl` | `1 / serialFraction` — upper bound on speed-up from more cores at this workload |

Thread groups (re-enumerated every 20 ticks, by class/name):

| group | threads | counted in `parallelMs` |
|---|---|---|
| region | `RegionThread` instances (`NestWorld-Region-*`) | yes |
| domain | execution-domain workers (`NestWorld-Domain-*`) | yes |
| worldgen | vanilla `Worker-Main-*` | no (not tick-driven; shown with `*`) |
| prefetch | `NestWorld-ChunkPrefetch-*` | no |
| io | `IO-Worker-*` | no |

Netty, the Server thread itself and other mod threads are not in any group.

### Approximations (state them when quoting the numbers)

- `serialMs` is CPU time, not "time the Server thread did useful work". It includes the small CPU cost of the
  region-round wait loop (`RegionThreadPool.awaitLatch`: `pollTask()` + `parkNanos(50 µs)` per iteration); the
  `pollTask()` and `ExecutionDomains.serviceMainCalls()` work done inside that loop is real serial work and is
  correctly counted.
- `waitMs` also absorbs time the OS did not schedule the Server thread (oversubscribed host) — it is not purely
  "waiting for region threads".
- `parallelMs` is CPU time of the parallel groups over the START→START window. Free-running regions tick on their
  own clock, so their CPU is attributed to whatever server tick it fell into. Region threads that spin rather than
  park would inflate it; the current RegionThread parks (`LockSupport.parkNanos`).
- `busyThreads` = threads of the parallel groups that used ≥ 0.2 ms CPU in the window.
- A thread is first seen with no delta (baseline); a thread that dies loses its last partial window.

## Derived lines (`/nestworld serialkpi`, and the cpuplanner Workload section)

- **verdict**: `coresUseful = 1 + min(busyThreads, ceil(parallelMs / serialMs))` — one core for the serial part plus
  enough to finish the parallel work within the serial time. If `coresUseful ≤ availableProcessors`: "at this load N
  fast cores are enough … only a faster core (or moving work off the Server thread) would shorten it"; otherwise
  "more cores would help: parallel work X ms across K busy threads".
- **core speed for a 50 ms tick**: `S = serialMs / 50`; printed with the CPU planner's `singleCoreScore`
  (`CpuBenchmark`) as "needs ≥ S × singleCoreScore". S ≤ 1: this core is fast enough.
- **many-core break-even**: model `tick = serial/r + parallel/(r·c)` for a CPU whose cores run at `r` × this core's
  speed, against this host's `serial + parallel/cNow` (`cNow = min(avail−1, ceil(busyThreads))`). Printed for
  r = 0.8 and 0.6; "never" when the serial part alone on the slower core is longer than this host's whole tick.
  It is a rough argument, not a prediction.

## Where it shows

1. Log, every 200 server ticks (logger `NestWorld/SerialKpi`):
   `Serial KPI: serialMs=… waitMs=… parallelMs=… serialFraction=… (10s, n=…) tickMs=… p95serialMs=… interTickMs=…
   region=… domain=… busyThreads=… amdahl=… | 1m serialMs=… p95=… parallelMs=… | selfCostUs=… (last 200 ticks; since
   boot …) selfCpuUs=…`
2. `/nestworld serialkpi`: 10 s / 1 min / 10 min windows (avg, p95 of serialMs), per-group breakdown, verdict, core
   speed and break-even lines.
3. `/nestworld cpuplanner`: a `Workload (SERIAL-KPI-001, 1m window):` section **appended** after the existing report;
   no existing line changed (`/nestworld cpuplanner recommend|apply` unchanged).

## Flags and cost

- `-Dnestworld.serialKpi=false` disables it (default ON; read-only).
- If the JVM does not support thread CPU time, it reports `disabled: …` and does nothing.
- Cost per tick: one bulk `com.sun.management.ThreadMXBean.getThreadCpuTime(long[])` over the tracked threads, two
  `getCurrentThreadCpuTime()` calls, one small record; thread re-enumeration every 20 ticks; window maths every 200
  ticks. Self-reported as `selfCostUs` (wall, includes preemption) and `selfCpuUs` (Server-thread CPU of the
  sampling at START). The START sampling happens before `serialMs` starts counting, so it does not inflate it.
  Off-line microbenchmark (JDK 21, CPUs 16-19, 300 threads): bulk read of 10 threads ≈ 10 µs, current-thread read
  ≈ 1–2 µs, enumerate 300 threads ≈ 35–100 µs (every 20 ticks).

## Self-test

`SerialKpi.selfTest()` runs at startup under the existing self-test flag (`-Dnestworld.autoPinTest=true` /
`NESTWORLD_AUTOPIN_TEST`) or `-Dnestworld.serialKpiTest=true`: synthetic per-thread CPU readings (incl. a dead and a
new thread), a 100-tick window (avg, p95, wait, fraction, Amdahl), `coresUseful`, `breakEvenCores`, wall-clock
window selection on a wrapped ring, and thread classification. Log: `[SERIAL-KPI SELF-TEST] PASS`.

## Results on the test copy

See the "Results" section of the report in `/root/core-b-test/out/` (runA2…, runB…, runA3…). Summary at the end of
this file.

## Results summary (2026-12-01, /root/core-b-test, Core 47.4.572-core-kpi-menu, 4 CPUs, -Xmx4G, idle island + 1 bot)

Evidence: `/root/core-b-test/out/runA2-menuOnMain/` (noplayers.txt, bot-opted.txt, final.txt, serialkpi-loglines.txt),
`/root/core-b-test/out/runB-menuOffMain-negctl/`. `memory.events max` 217 before and after every run (no reclaim events).

- CONFIRMED: `[SERIAL-KPI SELF-TEST] PASS` on every start.
- CONFIRMED: `/nestworld serialkpi` and the cpuplanner `Workload` section print; all existing cpuplanner lines unchanged.
- Idle island + 1 bot, 1 min window: tickMs ≈ 3.6–11.7, serialMs ≈ 3.5–4.7 (p95 4.5–6.6), parallelMs ≈ 2.5–3.8 on 1
  busy region thread, serialFraction ≈ 0.49–0.58, Amdahl ≈ 1.8×, interTickMs ≈ 2–5. Verdict: "2 fast cores are
  enough". These are idle-server numbers, not the owner's workload.
- Sampling cost (last 200 ticks): `selfCpuUs` ≈ 39–44 µs Server-thread CPU per tick, `selfCostUs` (wall) ≈ 50–170 µs
  on the oversubscribed 4-CPU test set. The first build reported a since-boot average that included the one-off
  MXBean initialisation (≈ 130 µs → decaying); fixed: init is excluded and the windowed value is printed.
