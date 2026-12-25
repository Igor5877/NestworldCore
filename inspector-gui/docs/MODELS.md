# Models

- `Result<T>`: `availability`, `value` (only for AVAILABLE/STALE), `error` (`InspectorError{code, message, detail,
  retryable}`), `asOfMillis`, `revision`, `source` (SERVER, CLIENT, DEMO).
- Availability (can I show it?) ≠ Health (is it good?). Availability: LOADING, AVAILABLE, STALE, UNAVAILABLE,
  DISABLED, DENIED, ERROR. Health: NORMAL, WARNING, CRITICAL, UNKNOWN.
- `Measure{value, unit}`: `isKnown()` false (NaN) = not measured → display "—". Never treat as 0.
- Tick budget: 20 TPS = 50 ms. `ServerOverview.tickHealth`: CRITICAL TPS < 15 or MSPT > 50; WARNING TPS < 19 or
  MSPT > 40; idle CPU at stable 20 TPS is NORMAL.
- Error codes: PERMISSION, RATE_LIMITED, NOT_SUPPORTED, DISCONNECTED, TIMEOUT (writes: outcome UNKNOWN — retry with the
  same requestId), CANCELLED, STALE_SESSION, INVALID_ARGUMENT, NOT_FOUND, CONFLICT (re-read revision), BUSY,
  CONFIRMATION_REQUIRED, INCOMPATIBLE, MALFORMED, SERVER_ERROR, INJECTED_FAILURE (demo).
- Paging: `PageRequest{cursor, limit ≤ 500}` → `Page{items, nextCursor, total (-1 unknown)}`.
- Risk: READ, DIAGNOSTIC (no confirmation), MODIFY, DISRUPTIVE, DESTRUCTIVE, DEVELOPER, UNKNOWN (confirmation token
  from `preview`, single use, bound to user + action + parameters, 60 s).
- Ids shared across views: region `dim#id`, machine `dim@x,y,z`, group `group:n`, network `net:<adapter>:<id>`,
  task `task:…`, executor `exec:…` (`world.WorldObjectRef`).
