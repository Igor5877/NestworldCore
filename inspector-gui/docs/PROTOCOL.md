# Protocol (what the NetworkProvider speaks)

The SDK (0.2.0 and later) offers protocol 3 and falls back automatically: `hello{protocol:3, minProtocol:1}` → a Core with
Inspector 2.1 answers `v3.welcome` (protocol v3); an older Core answers `welcome{protocol:2}` (or 1) and the SDK uses
v2/v1 exactly as SDK 0.1.0 did. GUI code does not change: the same requests work on both; v3-only requests
(`Metrics`, `SettingsHistory`, `Limits`, `Sections`, `Section`) answer UNAVAILABLE "server protocol 2" on an old Core.

Full contract: `docs/contracts/InspectorProtocolV3.md` in the Core repo (v1/v2: `InspectorProtocol.md` + the v2
settings contract). Summary of v3:
- Same channel `nestworld:inspect`, same frame codec (`byte 1 | flags | UTF type | int schema | NBT`, gzip > 8 KiB).
- Every v3 message type starts with `v3.`; the server's welcome is `v3.welcome` so the legacy screen (which shares the
  channel and the player's server session) never mistakes it for its own. A legacy `welcome`/push arriving while the
  SDK is in v3 belongs to the legacy screen and is ignored by the SDK.
- Data comes in **sections** (`core.overview`, `core.players`, `core.public`, `core.regions`, `core.alerts`,
  `core.metrics`, `core.settings`, `core.settings.history`, `core.actions`, `core.own.blocks`, `core.lookat`,
  `core.pins`, `core.mods`, `core.history`, `core.audit`, …). The welcome lists ONLY the sections this user may read
  (`Request.Sections`). A section request is `v3.q{rid, sec, op, a, to}` → `v3.res` / `v3.err`.
- Subscriptions are streams: `v3.sub` → first answer is a snapshot (rev 1), then `v3.delta{base, rev, put, del}`
  (top-level keys) or `v3.snap`. A delta whose `base` is not the client's revision (lost frame) → the SDK sends
  `v3.resync` and ignores deltas until the next snapshot. `Subscription.close()` sends `v3.unsub`.
- `v3.end{reason, invalidate}`: `revoked` (permission lost → DENIED to the subscriber), `ownership_changed` /
  `too_slow` / `too_large` / `section_removed` (the SDK re-opens the stream; the server re-checks).
- `v3.access{access, invalidate[], sections[]}`: permissions or ownership changed → new epoch (the `Inspector` facade
  drops its cache and stale answers), new access profile, new catalog.
- Actions: `v3.preview` returns a SERVER-issued confirmation token (128-bit, bound to user, v3 session, action,
  parameters and access revision, 60 s, single use); `v3.run{tok, req}`. The SDK never mints tokens in v3.
- Cancellation: cancelling a request future sends `v3.cancel{rid}` (the server drops it if not started).
- Errors: `v3.err{code, msg, retry, d}` → `InspectorError(ErrorCode, message, detail incl. serverError, retryable)`.
- Limits (server-announced, `Request.Limits`): 20 requests burst / 10 per s; cost 20 / 10 per s; 4 in flight;
  8 streams; period ≥ 1000 ms; outbound per session 32 frames / 1 MiB (a slow client is coalesced, then refused
  `busy`, never buffered without bound); C2S ≤ 8 KiB, S2C ≤ 512 KiB; timeout 5 s default, ≤ 30 s; writes 2 burst, 1/2 s.
- SDK request ids start at 2^20 (the legacy screen uses small ids).
