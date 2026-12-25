# Player reports (INS-031) — how the existing laptop feature gets context through the SDK

The player-report feature lives in the GUI (owner's laptop); the SDK adds no second sending channel and sends nothing
by itself. To attach allowed context to a report the GUI may read, at the moment the player opens the report:
- selected machine: `machines().lookAt(null, 0, 0, 0)` (server-validated target; respects the player's rights) or
  `world().objectsAt(dim, x, y, z)` → ids (`dim@x,y,z`, group, network, region), state, measured time — only what the
  player may see (others' objects are not returned);
- timestamp: `Result.asOfMillis()` of that answer (source clock) plus the client's own time;
- incident id: `diagnostics().getActiveIssues()` → `Issue.id()` of findings that concern the selection (P1 adds incident
  records, INS-026; until then there is no incident id and the field stays empty);
- connection facts: `connection().server()` (opaque id), `info().serverVersion()`.
Never attach screenshots or telemetry automatically; the player decides what is sent.
