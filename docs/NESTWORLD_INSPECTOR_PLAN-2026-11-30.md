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

## Open questions for the owner
- Discord alerts: reuse the existing dump webhook?
- Access: op level 4 only, or a separate role / name list?
