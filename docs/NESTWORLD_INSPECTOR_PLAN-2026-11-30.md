# NestWorld Inspector → server monitoring and configuration — plan (owner 2026-11-30)

Extends the owner spec `docs/NESTWORLD_INSPECTOR_SPEC.md` (2026-08-11). Owner decisions 2026-11-30:
in-game interface only (**no web panel**); this document is the agreed plan, implementation not started.

## Starting point
- `compat/nestworld-inspector` (~1000 lines): op-only, read-only overlay of region bounds and block entities coloured by
  reason (pin, border band, …) + HUD.
- Core data exists but is scattered over commands and logs: `nestworld status/mspt/tickets/hotspots/bepolicy`,
  `forge tps`, the tick-spike log, the GC log, `nwcompatae2 …`. From the 08-11 spec only hotspots + goto are done.

## Architecture
1. **Server data module** (loaded through MODULE-2 — the single public module mechanism). Once per second a snapshot:
   TPS/MSPT per dimension and region, MAIN consumers (mods, block-entity types), heap/GC, players, pins, addon state.
   24 h history in an on-disk ring buffer. Collection off MAIN; MAIN only bumps cheap counters.
2. **Alerts**: rules such as "heap after GC keeps growing for N hours" (the 2026-11-29 leak), "Full GC more often than X",
   "dimension > 50 ms for 1 min", "auto-pin fired". Delivered to ops in chat; optionally Discord (existing webhook).
3. **In-game interface** (op): a screen with tabs Overview / Dimensions+Regions / Mods / Memory / Pins / Alerts, plus the
   world overlay grown from the current one (colour = load, click a chunk = details).
4. **Configuration from the screen** — op level 4 only, every change written to an audit log (who, what, when):
   - pins of mods / types / positions (with the reason they were set);
   - flags changeable at runtime (optimisations, diagnostics); restart-only flags marked "after restart" and written to config;
   - regions: manual split/merge, auto-split toggle.
   - No access to server files or secrets.

## Phases
1. Data + alerts (server only, no client) — most useful first (would have flagged the 11-29 leak hours before the OOM). ~1–2 days.
2. In-game monitoring screen (overview, dimensions, mods, memory, history graphs). ~2–3 days.
3. World overlay with load colouring. ~1 day.
4. Configuration from the screen + audit log. ~2 days.

## Owner decisions 2026-11-30 (evening) — these override the sections above where they differ
1. Access: by op level only (view: op >= 2; change settings: op 4). No separate name list.
2. No Discord alerts. Alerts go to ops in chat and to the in-game screen only.
3. **The mod is CLIENT-ONLY. The server side is built into the Core itself** (not a server mod, not a MODULE-2 module):
   the Core collects the data, keeps the history, evaluates alerts and serves them over its own optional network channel.
   - A client without the mod (and a vanilla-handshake client) must still join: the channel is optional on both sides.
   - The Core sends data only to a player who (a) announced the inspector channel and (b) has the required op level;
     every request is permission-checked on the server, the client is never trusted.
   - `compat/nestworld-inspector` becomes the client mod (rendering + screens); its current server half
     (ServerInspector, CoreBridge reflection) moves into the Core as first-class code.
   - Protocol is versioned (protocol id + per-message schema version) so an older client mod keeps working with a newer Core
     (unknown fields skipped) and vice versa.

## Screen contents (after the 2026-11-30 live session)
- **Now**: TPS, MSPT, per-dimension and per-phase breakdown (block entities, chunk tick, player tick, AE2), who is online and where.
- **Why it dropped**: recent long ticks with a plain-language cause (AE2 terminal open for player X, AE2 crafting simulation wait,
  GC pause, chunk loading burst, save).
- **Memory**: heap after GC with a 24 h graph; alert "growing for N hours".
- **Mods**: share of MAIN per mod / block-entity type, teleport to the most expensive spot.
- **AE2** (data provided by the addon through a generic Core "inspector section" API, no AE2 code in Core): grids, size, which
  thread, blockers keeping a grid on MAIN, optimisation counters / mismatches.
- **Settings**: pins (mod / type / position, with reason), runtime flags, audit log of changes.
