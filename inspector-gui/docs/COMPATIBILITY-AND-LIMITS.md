# Compatibility and known limits

## Versions
SDK 0.4.0 · Java 17 (runs on 17+) · Gradle 8.8 wrapper · client mod 0.6.0 for Forge 1.20.1 (47.x; built against
47.4.20) · Core Inspector protocol v1, v2 and v3 (v3: Core with Inspector 2.1; v2: Core ≥ 47.4.621; older Cores:
settings, pinPos, lookAt and every v3-only request UNAVAILABLE).

## SDK 0.3.0 → 0.4.0 compatibility
No API change. `world().map`, `world().object`, `objectsAt` and `tasks().tasks` now answer on a real server; on an older
Core they stay UNAVAILABLE.

## SDK 0.2.0 → 0.3.0 compatibility
Additive only (MINOR): new requests, models and API methods; nothing renamed or removed. `MachineSummary.Kind` gained four
values: a `switch` over it needs a `default` branch. On a Core without the telemetry sections the new requests answer
UNAVAILABLE with the reason.

## SDK 0.1.0 → 0.2.0 compatibility
Additive only (MINOR): new `Request` records (`Metrics`, `SettingsHistory`, `Limits`, `Sections`, `Section`), new
models (`MetricInfo`, `SettingHistoryEntry`, `SectionData`, `SectionInfo`, `ProtocolLimits`), new API methods
(`ServerApi.getMetrics/subscribeMetrics/getLimits/getSections/getSection/subscribeSection`,
`SettingsApi.history`), new optional `SettingInfo` components (`impact`, `risks`, `unit`, `requiredPermission`,
`incompatible`) with the 0.1.0 constructor kept. Nothing renamed or removed. A GUI that `switch`es exhaustively over
the sealed `Request` interface needs a `default` branch (none of the shipped examples does that).

## Verified how
- Automated tests (JUnit, plain JDK): contract tests on Demo, Network-v2 and Network-v3 providers; v3 handshake,
  sections, streams with lost-delta resync, revocation mid-stream, server-issued confirmations (missing / mismatch /
  used / duplicate request), v2 fallback; demo mirrors (single-use tokens revoked by a permission change, subscription
  limit, metrics, settings history).
- Real Core on a rig: in-server harness `/nestworld inspector harness v3` (fake sessions through the real frame
  handler, forged frames) and a protocol bot through the frame bridge — see the handoff status report.
- NOT verified: a real graphical Forge client with this mod version (no graphical client on the build host).

## Known limits
- Network: per-machine cost (INDIVIDUAL) is not measured by the Core → UNAVAILABLE. Load map, objects and tasks: what is
  missing is listed in MAP-OBJECTS-TASKS.md. Articles come from the server only on v3 (older servers: the built-in Core help). Command
  suggestions use the game's own completion packet and need the client mod's binding (or your own `SuggestionSource`). Per-owner machine lists: raw section
  `core.own.blocks` (block entities near the player that the player owns/co-owns) via `Request.Section`.
- Network `MachineTop` TYPE/MOD rows are MAIN-thread cost (ms per second of the window, share of MAIN), not all threads.
- MSPT percentiles need a Core with the telemetry sections; on older Cores they are unknown.
- v1/v2 `pinSession` takes an optional `requestId` on a 2.1 Core (idempotent); on older Cores a retry after a TIMEOUT
  may answer `already_pinned`. On v3 every action has a requestId.
- The demo enforces the subscription limit (8) and the confirmation rules, but not the request rate/cost limits.
- Legacy screen and SDK share one server session per player (v3 state is separate from the legacy state).
- Demo data is invented; numbers only illustrate shapes and edge cases.
