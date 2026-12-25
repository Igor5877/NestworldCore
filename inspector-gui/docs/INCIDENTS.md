# Incident records (INS-026, SDK 0.3.0)

The Core keeps the available history around an incident and writes one record per incident, off MAIN. Recording never
sends anything to players (one log line on the server only) and never changes the world.

## Triggers
| kind | when | notes |
|---|---|---|
| HANG | the watcher thread sees no MAIN tick for `hangMs` (default 3000) | a separate low-priority thread; it does NOT wait for the next tick; MAIN stack sampled at detection and every second while stalled (≤ 5 samples, 48 frames) |
| BUDGET | mean MSPT above 50 ms for `budgetSustainS` (5) consecutive seconds | a single spike never triggers; re-armed after 5 s back under budget |
| QUEUE | a free-running region at its tick-debt cap for 10 s, or region mailboxes above 10 000 and growing for 10 s | |
| FAILURE | the Core counted a FAULT-class loss (mod exception skip, region disabled) or a hang-guard ABANDONED round | |
| MANUAL | action `core.incident.record` (console twin: `/nestworld inspector action core.incident.record note=…`) | VIEW_ADMIN_LOGS, risk DIAGNOSTIC |

## Record
`before` (the last `beforeS` s, default 30: 1 s history of every series, per-tick MSPT, events, the 16 slowest regions,
thread states) — captured when the incident opens; `after` (until `afterS`, default 15 s, after the trigger; a HANG
closes 15 s after MAIN resumed, at the latest 120 s after it opened); `triggers` (merged repeats, ≤ 32); `rounds`
(Core counters that changed during the incident); `machines` (mods by measured tick time during the incident, hot
chunks); `gcSaveGeneration`; `diagnostics` (active findings at close); `raw` (MAIN stack samples, settings values,
subsystem flags) — VIEW_ADMIN_LOGS, stacks additionally VIEW_EXECUTORS; header: id, kind, headline, times, repeats,
suppressedBefore, versions, window, `complete`, `jfr`.

Incomplete records: while an incident is open a marker with the `before` part is on disk; if the server stops (normal
stop, crash, kill, power loss) before the incident closes, the next start turns the marker into a record with
`complete=false` and `incompleteReason`.

## Limits (settings `inspector.incident.*`, live; INS-011 settings API)
auto (true), beforeS 5..120 (30), afterS 5..60 (15), hangMs 1000..60000 (3000), budgetSustainS 2..60 (5), cooldownS
10..3600 (60: after a record of a kind closed, the same kind is suppressed and counted into the next record), maxPerHour
1..120 (12, all kinds), quotaMiB 1..256 (32, records + JFR dumps), maxFiles 1..256 (64), retentionDays 1..90 (14), jfr
(false). Oldest records go first. Memory: at most 2 open incidents. One record ≈ tens of KiB gzip.

Two scopes, chosen by the administrator with each change: `session` is lost at the next start; `persistent` is also written
to `config/nestworld/core.toml` of the server (with a backup of the file) and kept over restarts. Both apply at once. A value
in the file that is no number or outside the range is ignored at start (default, with a warning in the log). A `-Dnestworld.inspector.incident.<name>` start argument wins over the
file; `persistent` is then refused with `overridden_by_jvm`.

## SDK
`diagnostics().incidents()` → `IncidentList` (newest first, open ones included, plus the recorder status);
`diagnostics().incident(id, part)` → `IncidentPart` (plain values). Manual record: `actions().execute("core.incident.record", …)`.

## Java Flight Recorder
Optional and OFF by default (setting `inspector.incident.jfr`): an in-memory JFR recording with the JDK's "default"
settings is kept and dumped next to the record (`<id>.jfr`, counted against the quota; when the quota is full JFR files are deleted first, oldest first, and records after them). Started/stopped on the incident
writer thread, never on MAIN. Availability depends on the JVM (the `jdk.jfr` module must be visible to the Core);
otherwise the status says UNAVAILABLE with the reason. 
Measured on a small test server (Core build 712, 5 players, one 90 s window per run, two runs per configuration): mean
MSPT 2.78 / 2.94 ms with the recording against 2.78 / 2.83 ms without it (Inspector on) and 2.78 / 2.64 ms with the
Inspector off; process CPU 0.48–0.50 against 0.47 cores. The difference is inside the run-to-run noise of this server. One
dump covers about 40 s and takes 0.6–1.5 MB (an incident record itself takes 5–10 KB). Not measured: a loaded server.
Recommendation: keep it OFF by default, turn it on for the time an unexplained incident is being chased; the record
without JFR already holds MAIN's stacks during a hang, thread states, per-tick times and region queues.
