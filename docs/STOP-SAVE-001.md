# STOP-SAVE-001 — the world must be saved even when shutdown goes wrong

Status: implemented on branch `core/stop-save-001` (on top of `core/integration-1201`), installer
`forge-1.20.1-47.4.594-core-stop-save-001-installer.jar`, tested on /root/pi-smoke with a small fresh world on tmpfs
(`/dev/shm/core-kpi`). Not deployed anywhere. Durations below are tmpfs numbers — they say nothing about the owner's
disk; what is tested is ordering and guarantees.

## Findings verified in code (before the change)

1. `MinecraftServer.runServer`: after `while (running)` exits, `ServerLifecycleHooks.handleServerStopping` runs first,
   then `NestworldShutdownWatchdog.arm("graceful /stop")` (fixed 90 s → `Runtime.halt(1)`), then `stopServer()` in
   `finally`, which is the first save. A stop whose save needed more than ~90 s from that point was cut mid-save.
2. `ServerStoppingEvent` handlers (mods; Core's `NestworldRegionSystem.onServerStopping` →
   `SparkBridge.writeHistoryOnShutdown`, which waits up to 12 s on the server thread for a profile link) run before any
   save: a handler that hangs loses everything since the last autosave.
3. Vanilla `ServerWatchdog` (tick hang): thread dump → crash report → `saveToFile` → `exit()` (System.exit + 10 s halt
   timer). It never saves. On 2026-11-30 (`/root/core-deploy-2026-11-30/hang-2149/latest-hang.log`) the crash report was
   printed at 21:52:58–21:53:00, then nothing more from the watchdog thread: no "This crash report has been saved",
   no crash file in `crash-reports/`, region threads kept logging until 21:57 when the JVM was killed. The installed
   mod serverwarashi 2.1.1.3 wraps `CrashReport.saveToFile` in `ServerWatchdog`
   (`watchdog.ServerWatchdogMixin.onSaveToFile` → `ServerWatchdogTicketAppender.appendTicketInfoToReport`, which walks
   every level's ticket owners and a chunk/entity snapshot while the server thread is hung inside an entity scan).
   STRONGLY INDICATED: the watchdog thread stalled there and never reached `exit()`; there is no later thread dump to
   make it CONFIRMED.

## Changes

| item | what | flag (default) |
|---|---|---|
| 1 | Right after the tick loop exits, before the stopping handlers and region shutdown: `saveEverything(suppressLog, flush=false, force=true)` — the autosave path (players, level data, dirty chunks, entities; the free-running-region save rendezvous lives inside `ServerLevel.save`). Log `[NestWorld/StopSave] pre-stop save done in X ms (players P, chunks C)`. `force=true` because a stop saves even after `/save-off` (vanilla `stopServer` does the same). A failure is logged and the normal stop continues. | `nestworld.stopSaveFirst` (true) |
| 2 | The graceful-stop halt timer is armed at loop exit (covers the pre-stop save AND hung handlers) and is progress-aware: at 90 s it halts unless a chunk was written in the last 15 s; while writes continue it waits, hard limit 200 s after arming (systemd kills at 240 s). Leaked non-daemon threads after a completed stop are halted at ~90 s as before. The chunk counter is `StopSave.onChunkWritten()` in `ChunkMap.save` after a successful write. | `nestworld.shutdownWatchdogProgressAware` (true), `…Ms` 90000, `…HardMs` 200000, `…ProgressWindowMs` 15000 |
| 3 | Spark at stop: the link request and its wait stay on the server thread but are bounded by a flag and now run only AFTER the pre-stop save. Moving the wait off-thread was implemented, measured and rejected (see Results). | `nestworld.sparkStopWaitMs` (12000; 0 = skip) |
| 4a | Tick-watchdog exit guard: when `ServerWatchdog` decides to kill, a daemon thread halts the JVM if `exit()` has not ended it within 30 s (+ the emergency budget), whatever mod code wraps the crash-report path. | `nestworld.watchdogExitGuard` (true), `…ExitGuardMs` 30000 |
| 4b | Emergency copy on watchdog fire (separate thread, 60 s budget, see safety below). | `nestworld.watchdogEmergencySave` (**false** — owner decides) |

Test-only flags (never on a real server): `nestworld.test.hangStoppingHandler`, `nestworld.test.slowStopSaveTotalMs`
(marks the loaded spawn-area chunks dirty at stop and spreads the sleep over their writes),
`nestworld.test.slowStopSaveChunkMs`, `nestworld.test.hangTickOnBlock=x,y,z` (the first tick that sees a non-air
block there hangs), `nestworld.test.blockCrashReportSave` (blocks the watchdog thread right before
`CrashReport.saveToFile`, standing in for the serverwarashi wrapper).

## Emergency copy: what it does and why it cannot corrupt the world

The server thread is hung, possibly in the middle of mutating world state, so the copy never touches the live world:

- Thread: `NestWorld-Watchdog-Emergency-Copy` (daemon), started by the watchdog thread after the exit guard is armed.
- Reads: players (`saveWithoutId` into a fresh tag) and, per level, the loaded `LevelChunk`s whose `isUnsaved()` is set,
  taken from `ChunkMap.visibleChunkMap` — that map is replaced (copy-on-write), never mutated, after publication, so
  iterating the snapshot is structurally safe from any thread. Each chunk is serialised with `ChunkSerializer.write`.
- Writes: ONLY into `nestworld-emergency/<yyyyMMdd-HHmmss>/` next to the world directory: `playerdata/<uuid>.dat` and
  `<namespace>/<dimension>/region/r.X.Z.mca` (fresh `RegionFile`s, closed at the end).
- Never calls: `setUnsaved`, POI flush, save cooldowns, the IOWorker, `saveEverything`/`ServerLevel.save`, the domain
  barrier — nothing that mutates live state or writes live files.
- Risk that remains: a read racing a half-finished mutation can produce a torn chunk/player file **in the emergency
  directory**, or an exception (caught per item, counted as `failed`). A block-entity `save()` (mod code) may block on a
  lock the hung thread holds — bounded by the 60 s budget and the exit guard.
- Not copied: entities (stored apart from chunks since 1.17), level.dat, scoreboard and other SavedData, POI.
- Applying it is an operator decision: the emergency region files contain only the dirty chunks, so they must be MERGED
  chunk-by-chunk into the world's region files (overwriting a whole `.mca` would drop the other chunks of that region).
  No merge tool is shipped with this change.

## Results (pi-smoke, 348 mods, fresh world on tmpfs, build 594; evidence /root/perf1b-rig/stopsave/runs/)

Every scenario restores the same pristine tmpfs world first. Each change has a negative control: the run that fails
without it.

| scenario | build / flags | result | label |
|---|---|---|---|
| (a) normal stop, old | 589 (pre-STOP-SAVE) | exit 11 s, spark link written | — |
| (a) normal stop, new | 594 defaults | exit 13 s; `pre-stop save done in 392 ms (players 0, chunks 0)`; spark link written; all dimensions saved | CONFIRMED (ordering); seconds are tmpfs |
| (b) hung stopping handler | 594, `test.hangStoppingHandler` | `pre-stop save done in 1114 ms (chunks 529)`, handler hangs, progress-aware watchdog halts at 90 s (no progress); restart: `marker has 224305 [nwmark]` (scoreboard set after `/save-off`) | CONFIRMED |
| (b) negative control | + `stopSaveFirst=false` | halt at 90 s, chunks written 0; restart: `Unknown scoreboard objective 'nwmark'` — marker lost | CONFIRMED |
| (c) slow save (529 chunks, 226 ms each) | 594, `test.slowStopSaveTotalMs=120000` | at 90 s: "save is still writing chunks (391 so far) -- extending"; `pre-stop save done in 122016 ms (chunks 529)`; all dimensions saved; halted later only after 15 s without writes (163 s, below the 200 s limit) | CONFIRMED |
| (c) negative control | + `shutdownWatchdogProgressAware=false` | `JVM still alive 90000ms ... forcing exit` with no "pre-stop save done" — save cut mid-way | CONFIRMED |
| (d) tick hang, emergency on, crash-report save blocked | 594, `test.hangTickOnBlock`, `watchdogEmergencySave=true`, `test.blockCrashReportSave` | watchdog fired 30 s after the hang; `emergency copy done in 7262 ms (chunks 529, failed 0)`; exit guard `Runtime.halt` 90 s after fire; process gone 121 s after the trigger. Marker block: emergency copy FOUND, live world NOT_FOUND (live world untouched) | CONFIRMED |
| (d) emergency off | `test.blockCrashReportSave` only | exit guard halts 30 s after fire (exit 60 s after trigger); no emergency dir; marker NOT_FOUND | CONFIRMED |
| (d) negative control for the guard | + `watchdogExitGuard=false` | JVM still alive 200 s after the trigger (killed by the test) — the 2026-11-30 behaviour | CONFIRMED |

Item 3, rejected variant (evidence `runs/a-594-new`, `runs/a-594-localcopy`, `runs/c-fix`): with the link wait on a
daemon thread no link was captured and a non-daemon spark thread (`connectionLostChecker-1`) held the JVM ~60 s after
the save; with `profiler stop --save-to-file` no file appeared and the JVM was held until the 90 s watchdog. Cause
STRONGLY INDICATED: the spark mod's own ServerStoppingEvent handler shuts spark down while the request is in flight.
Hence the bounded server-thread wait, after the save.

Not tested: a real client/player (player data was 0 players in every run); applying an emergency copy back into a
world (no merge tool); behaviour on the owner's disk (all worlds here were on tmpfs).
