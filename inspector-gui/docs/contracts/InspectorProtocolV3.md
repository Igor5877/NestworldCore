# InspectorProtocol v3 — NestWorld Inspector 2.1, P1 foundation (INS-007, INS-008, INS-011, INS-023)

Status: contract written FIRST (2026-12-22), implementation on branch `core/inspector-2`. Supersedes nothing: v1
(`InspectorProtocol.md`) and v2 (settings API, handoff contract 2026-12-20) stay valid and are served unchanged to
clients that negotiate them. Everything in this file is additive.

Binding rules carried over: the channel is optional on both sides; the Core never trusts the client (every check is on
the server, for every frame, every push and every action); no file access, no command strings, no Java execution
through the protocol; GAMEPLAY_EQUIVALENCE — the Inspector never throttles, skips or changes gameplay, and with no
Inspector client connected no tick-thread code path changes.

## 1. Transport (unchanged)
Same Forge channel `nestworld:inspect`, same frame codec (frame version 1, `type` ≤ 32 chars, `schema` int, NBT body,
gzip above 8 KiB, strict NBT reader, C2S cap 8 KiB, S2C cap 512 KiB). v3 is selected in-band.

## 2. Handshake and coexistence with v1/v2
- C2S `hello {rid, protocol:3, minProtocol, client, caps?[]}` (the same message type as v1/v2).
- A v3 server answers a hello whose negotiated protocol is 3 with **`v3.welcome`** (a NEW type, so the legacy screen
  model that also receives every frame never sees a v3 welcome). A hello that negotiates 1 or 2 is answered exactly
  as before (`welcome`).
- A v2-only server negotiates `min(3, 2) = 2` and answers `welcome {protocol:2}` → the SDK falls back to v2.
- One player = one server session. The legacy state (`protocol` 1/2, v1 topics) and the v3 state (streams,
  confirmations, outbound queue) live side by side: a later `hello` with protocol ≤ 2 (old screen) never resets the
  v3 state and a v3 `hello` never changes the legacy protocol. A second v3 `hello` resets the v3 state (all streams
  end, all confirmations are void).
- `v3.welcome {rid, protocol:3, serverMin, serverMax, session (random id of this v3 session), core, access, sections[],
  actions?, capabilities[], limits{}, settingsRevision, metricsRevision}`:
  - `access` = §5 `AccessProfile` (profile, permissions[], scopes[], revision, derivation, op);
  - `sections[] {id, v, perm, sub, cost, minPeriodMs, personal}` — ONLY sections this user may read now (the catalog
    itself is permission-filtered: a forbidden section is not even named);
  - `capabilities[]`: `v3.q v3.sub v3.unsub v3.resync v3.cancel v3.preview v3.run settings.validate settings.apply
    settings.reset` (+ future ones; readers ignore unknown names).

## 3. Messages
All v3 types start with `v3.`. Every C2S message except `v3.unsub` carries `rid` (int, client-chosen, 1..2^31-1; the
SDK uses ≥ 2^20 so it never collides with the legacy screen). Every answer echoes `rid`.

| C2S | body | answer |
|---|---|---|
| `v3.q` | `rid, sec, op ("get" default, or a section op such as "page"), a{args}, to? (timeout ms, 100..30000, default 5000)` | `v3.res` / `v3.err` |
| `v3.sub` | `rid, sec, a{args}, per? (period ms ≥ section minPeriodMs, ≥ 1000)` | `v3.res {rid, sid, rev, snap:true, d}` then stream |
| `v3.unsub` | `sid` (0 = all of this session) | `v3.end {sid, reason:"unsubscribed"}` |
| `v3.resync` | `rid, sid` | next stream frame is a `v3.snap` |
| `v3.cancel` | `rid` (of a pending `v3.q`) | `v3.err {rid, code:"cancelled"}` if it was still pending, else nothing |
| `v3.preview` | `rid, id (action id), p{params}` | `v3.preview {rid, id, allowed, refusal?, risk, effects[], tok?, exp?}` |
| `v3.run` | `rid, id, p{}, tok? (confirmation), req (requestId)` | `v3.result {rid, id, req, ok, reason, old?, new?, dup?}` / `v3.err` |
| `settings.validate/apply/reset` | v2 bodies (+ optional per-key `rev`) | v2 `settingsResult` (+ v3 fields §8) |

S2C stream frames:
- `v3.snap {sid, rev, d}` — complete state of the subscription. Always the first frame after `v3.sub`/`v3.resync`,
  and whenever the server had to drop a delta (slow reader, §6).
- `v3.delta {sid, rev, base, put{}, del[]}` — `base` = the `rev` the delta applies to. Generic top-level diff of the
  section payload: `put` replaces whole top-level keys, `del` removes them. A client whose current rev ≠ `base`
  MUST send `v3.resync` (lost/duplicated/out-of-order delta) and ignore further deltas of that `sid` until the snap.
  `rev` strictly increases per `sid`.
- `v3.end {sid, reason, invalidate}` — the server stopped the stream: `unsubscribed`, `revoked` (permission lost),
  `ownership_changed` (owner or team membership changed for a personal section), `section_removed`, `session_reset`,
  `too_slow`. `invalidate:true` = the client MUST drop every cached value of this stream (the stock SDK does).
- `v3.access {access{}, invalidate[] (section ids, "*" = all)}` — unsolicited: the user's permissions or ownership
  revision changed; cached data of the listed sections must be dropped. Sent before the `v3.end` frames it causes.
- `v3.err {rid, code, msg, retry, d{}}` — §7. `d` carries facts only (`need`, `have`, `limit`, `retryAfterMs`),
  never a stack trace, a file path, a class name or another player's data.

## 4. Sections (server SPI `net.nestworld.inspect.v3.InspectorSection`, INS-018)
A section is the unit of data, permission and cost. The transport never knows what is inside. Other executors add
sections by implementing the SPI and calling `InspectorSections3.register(section)` — no transport change.
- `id`: `[a-z0-9_]+(\.[a-z0-9_]+)+`, ≤ 48 chars, namespace = text before the first dot (`core.*` reserved for Core).
- `version()`: payload schema version, announced in the catalog; additions need no bump.
- `permission()`: the Inspector permission (§5) required. Checked at catalog issue, at every `v3.q`, at `v3.sub`, at
  EVERY stream push (with the grant set refreshed on MAIN at most 1 s old) and at outbound drain time.
- `personal()`: the payload depends on WHO asks (ownership-filtered data). Personal sections are never shared
  between sessions and are re-checked on every ownership revision change (§5.3).
- `cost()` 1..10 units against the per-session cost bucket (§6); `minPeriodMs()`; `subscribable()`.
- `thread()`: where `snapshot(ctx)` runs —
  - `COLLECTOR` (default): the Inspector collector thread; the builder may ONLY read published immutable snapshots,
    concurrent counters or volatile fields — never live objects owned by another thread;
  - `MAIN`: queued to MAIN via `server.execute` with a time budget (`ctx.budgetNanos()`), for data whose owner is
    MAIN. No section may block a region thread or take a global barrier.
- `snapshot(ctx)` returns an NBT compound (plain data; ≤ the S2C cap after encoding — larger answers must page:
  args `page`, `size`, answer `next`/`total`) or throws `SectionException(code, msg)` with a §7 code.
- `ctx`: viewer (uuid, name, grants, `OwnershipView`), validated args (plain NBT ≤ 64 KiB, no lists deeper than 4),
  op (`get`/`page`/section-defined), `nowMs`, `server()` (MAIN-thread sections only).
- Sharing (INS-018 "reuse only under equivalent permissions"): a non-personal section's snapshot for (id, args,
  grant fingerprint) is built at most once per collector second and reused for all streams with the same key.

Core sections (v1 data re-exposed per section, plus new ones):

| id | perm | personal | content |
|---|---|---|---|
| `core.access` | VIEW_SELF | yes | the viewer's own AccessProfile |
| `core.public` | VIEW_PUBLIC_METRICS | yes | tps, mspt, ping (the viewer's own, ms), players (visible to the viewer, viewer included); `off` = names of values the owner switched off; `unavailable` = {name: reason}. Argument `value` = one name: switched off → `permission`, not determinable → `unavailable`. Switches `inspector.public.*` bind viewers without VIEW_SERVER; MAIN |
| `core.overview` | VIEW_SERVER | no | v1 overview without `players` |
| `core.players` | VIEW_PLAYER_POSITIONS | no | players[{name, dim, pos, region}] (≤ 200) |
| `core.regions` | VIEW_SERVER | no | v1 regions, top-level keyed by dimension |
| `core.history` | VIEW_SERVER | no | v1 history (args tier, max) |
| `core.alerts` | VIEW_SERVER | no | active alerts keyed by alert id |
| `core.pins` | VIEW_SERVER | no | v1 pins |
| `core.metrics` | VIEW_PUBLIC_METRICS | no | metric registry (§9): definitions + current value + evaluation; entries the viewer may not see are omitted; without VIEW_SERVER only core.tick.tps / core.tick.mspt (as far as switched on), without source, method, history, baseline |
| `core.actions` | VIEW_SELF | yes | action registry (§10) with availability and refusal reason FOR THIS USER |
| `core.settings` | VIEW_SETTINGS | no | v2 settings list with v3 key metadata (§8) |
| `core.settings.history` | VIEW_SETTINGS | no | last applied changes (§8) |
| `core.own.blocks` | VIEW_OWN_MACHINES or VIEW_TEAM_MACHINES | yes | block entities near the viewer that the viewer owns or co-owns (§5.3); `hidden` (count of others') only with VIEW_ALL_MACHINES; MAIN |
| `core.lookat` | VIEW_SELF | yes | the v2 `lookAt` answer, ownership-checked (§5.3); MAIN |
| `core.audit` | VIEW_ADMIN_LOGS | no | last audit journal lines (no secrets, §10) |

## 5. Access (INS-023)
### 5.1 Permissions and nodes
Server permissions are Forge PermissionAPI boolean nodes (LuckPerms and other handlers override them). Defaults are
derived from op levels so that existing op 2 / op 4 users keep exactly today's rights:

| permission | node | default |
|---|---|---|
| VIEW_SELF | `nestworld.inspector.view.self` | everyone |
| VIEW_PUBLIC_METRICS | `nestworld.inspector.view.public` | everyone |
| VIEW_OWN_MACHINES | `nestworld.inspector.view.own` | everyone (data only with a confirmed owner) |
| VIEW_TEAM_MACHINES | `nestworld.inspector.view.team` | everyone (data only with a confirmed team) |
| VIEW_SERVER | `nestworld.inspector.view.server` | op ≥ 2 |
| VIEW_PLAYER_POSITIONS | `nestworld.inspector.view.players` | op ≥ 2 |
| VIEW_ALL_MACHINES | `nestworld.inspector.view.machines` | op ≥ 2 |
| VIEW_SETTINGS | `nestworld.inspector.view.settings` | op ≥ 2 |
| CHANGE_SETTINGS | `nestworld.inspector.settings.change` | op 4 |
| PIN_SESSION | `nestworld.inspector.pin.session` | op 4 |
| PIN_POSITION | `nestworld.inspector.pin.position` | op 4 |
| MANAGE_QUARANTINE | `nestworld.inspector.quarantine.manage` | op 4 |
| VIEW_EXECUTORS | `nestworld.inspector.view.executors` | op 4 |
| VIEW_NETWORK_PROFILES | `nestworld.inspector.view.networks` | op 4 |
| VIEW_ADMIN_LOGS | `nestworld.inspector.view.audit` | op 4 |
| DEVELOPER_TOOLS | `nestworld.inspector.developer` | nobody |

Profiles are LABELS derived on the server from the granted set: DEVELOPER (developer node) > ADMINISTRATOR (any of
settings.change / pin.*) > MODERATOR (view.server) > PLAYER. The mode chosen in the GUI never grants anything.
Legacy v1/v2 checks use the same nodes (view = VIEW_SERVER, settings list = VIEW_SETTINGS, writes = CHANGE_SETTINGS /
PIN_SESSION / PIN_POSITION / MANAGE_QUARANTINE); with default nodes this is identical to "op 2 view, op 4 change".
Without the node in the grant set nothing of the protected data is sent: e.g. a VIEW_SERVER holder without
VIEW_PLAYER_POSITIONS gets the v1 overview with `players` removed.

### 5.2 When permissions are checked
Catalog (welcome, `core.actions`), every `v3.q`, `v3.sub`, every stream push, outbound drain, `v3.preview`, `v3.run`
(re-read on MAIN at execution time, never from the cache), settings writes. Grants are read on MAIN from the
PermissionAPI for every request; pushes use the session's grant set refreshed on MAIN once per second while sessions
exist. A change bumps the session `access.revision` → `v3.access` + `v3.end {revoked, invalidate:true}` for every
stream that lost its permission + all outstanding confirmations of the session become invalid + queued outbound
frames of now-forbidden sections are dropped.

### 5.3 Ownership (Mod API `net.nestworld.modapi.inspector`)
- `OwnershipProvider` (adapters for islands, claims, teams): `id()`, `scopes()`, `ownerAt(dim, x, y, z)` →
  `Optional<Owner{kind PLAYER|TEAM|ISLAND|CLAIM, id, displayName, members}>`, `groupsOf(uuid)`, `revision()`.
  Must be cheap, side-effect free and thread-safe (called from MAIN and the collector thread).
- Registry `NestWorldOwnership.register/unregister`; several providers may be installed. Resolution: the set of
  owners from all providers; the viewer sees a block's private data only if visible under EVERY defined owner;
  no owner from any provider = undefined.
- Scopes SELF, OWNED_BLOCKS, OWNED_CLAIMS, TEAM, ISLAND, REGION, DIMENSION, SERVER. SELF = the viewer's own
  profile/ping; OWNED_* / TEAM / ISLAND need a provider that declares them; REGION / DIMENSION / SERVER are
  administrative (VIEW_SERVER / VIEW_ALL_MACHINES) — a simulation region border never defines an owner.
- Rule (same as SDK `OwnershipPolicy`): VIEW_ALL_MACHINES → all; owner undefined → denied (`ownership_unknown`);
  PLAYER owner = viewer + VIEW_OWN_MACHINES → own; viewer ∈ members of TEAM/ISLAND/CLAIM + VIEW_TEAM_MACHINES →
  shared; otherwise denied — including "same simulation region".
- No provider installed → every personal private query answers `ownership_unknown`; the welcome's `access.scopes`
  is `[SELF]`.
- Shared networks / aggregates: a personal section lists ONLY blocks visible to the viewer; aggregates in a personal
  section are computed over visible blocks only (never "N hidden blocks of player X at …"); how many blocks
  are hidden (`hidden`, no coordinates, owners or types) is told only to holders of VIEW_ALL_MACHINES.
- The ownership revision (sum of provider revisions + registry changes) is polled once per collector second; a
  change ends every personal stream with `ownership_changed, invalidate:true` and pushes `v3.access`.

## 6. Limits and flow control (announced in `v3.welcome.limits`)
| limit | value |
|---|---|
| C2S frame | 8 KiB (decoder skips larger frames without allocating; answered `too_large`) |
| S2C frame | 512 KiB (a larger answer → `too_large`; sections page) |
| requests (all types, shared with v1/v2) | burst 20, 10/s |
| cost bucket (v3) | burst 20 units, 10 units/s; section cost 1..10 |
| in-flight `v3.q` per session | 4 (more → `busy`) |
| subscriptions per session (v3) | 8 (`too_many_subscriptions`) |
| min period | 1000 ms (or the section's larger minimum) |
| outbound queue per session | 32 frames and 1 MiB; never more |
| request timeout | default 5 s, 100 ms..30 s |
| confirmation TTL | 60 s, single use |
| requestId memory | 64 per session (+ consumed-token memory) |
| writes | burst 2, then 1 per 2 s (shared with v2) |

Slow reader: frames are handed to the connection only while the Netty channel is writable and the session queue is
not over its cap. Stream frames are COALESCED per `sid` (only the newest pending state is kept; the frame is rendered
when it is sent, as a delta from the last state SENT to this client, so skipped states never break the revision chain).
A stream frame above the S2C cap ends the stream with `v3.end {too_large, invalidate:true}`. Replies to requests are queued; a
request arriving while the queue is full is refused with `busy` (never queued). A session whose queue stays full for
30 s gets `v3.end {too_slow}` for all streams. Nothing about a slow client is ever buffered without a bound.

## 7. Errors (`v3.err.code` → SDK `ErrorCode`)
`permission`→PERMISSION, `ownership_unknown`→PERMISSION (d.reason=ownership_unknown), `rate_limited`→RATE_LIMITED
(d.retryAfterMs), `too_large`→MALFORMED, `too_many_subscriptions`→RATE_LIMITED, `cost_exceeded`→RATE_LIMITED,
`busy`→BUSY, `malformed`→MALFORMED, `unknown_section`/`unknown_op`/`unknown_action`→NOT_SUPPORTED,
`invalid_argument`→INVALID_ARGUMENT, `not_found`→NOT_FOUND, `conflict`→CONFLICT, `confirmation_required`→
CONFIRMATION_REQUIRED, `confirmation_invalid`→CONFIRMATION_REQUIRED (d.reason expired|used|mismatch|revoked),
`timeout`→TIMEOUT, `cancelled`→CANCELLED, `unavailable`→NOT_SUPPORTED (d.reason), `failed`→SERVER_ERROR (no
stack), `no_hello`→DISCONNECTED, `incompatible`→INCOMPATIBLE. `retry` true for rate_limited, cost_exceeded, busy,
timeout. Unknown codes map to SERVER_ERROR.

## 8. Settings (INS-011, extends the v2 settings API)
- New types (v3 sessions see them; v1/v2 sessions see the legacy type in brackets): `duration` (args unit `ms|s`;
  accepts `250ms`, `30s`, `5m`, `1h`, plain number = base unit) [long], `percentage` (0..100, accepts `42%`) [double],
  `memory` (base unit `b|kib|mib`; accepts `512M`, `2G`, `64k`) [long], `list` (item type, maxItems; canonical
  comma-separated, items trimmed, no empty items) [string]. Old types unchanged.
- New key metadata (v3 only, additive NBT): `impact` (text), `risks[]`, `incompatible[] {key, value, reason}` (the
  batch is refused when the value after restart of `key` equals `value` and this key is set to a non-default
  value), `perm` (Inspector permission needed to change THIS key; default CHANGE_SETTINGS, may be DEVELOPER_TOOLS),
  `restartRequired` (= v2 `restartOnly`), `unit`, `itemType`, `maxItems`.
- Preview = `settings.validate`: per key `old`, `new`, `restartRequired`, `impact`; nothing changes.
- Revision conflicts (two admins): unchanged v2 semantics (global `expectedRevision` and per-key `rev`; a stale
  revision refuses the WHOLE batch with `conflict` and the current revision).
- Batch: all-or-nothing, max 16 changes; incompatibilities and dependencies are checked across the batch.
- History: every applied change (time, actor name, key, old, new, scope, requestId) in a 256-entry ring, section
  `core.settings.history`, plus the audit journal. Reset to default = `settings.reset` (unchanged).

## 9. Metric registry (INS-007)
`core.metrics` entries: `{id, name, unit, source, method, accuracy, window, measuredAt, value?, norm?, thresholds{
direction high|low, warn?, crit?, warnRel?, critRel?, sustainS}, history? (series id for the server's own baseline),
baseline?, related[], articles[], state, spike, since}`. Rules: the tick budget is 50 ms at 20 TPS; `state` is
NORMAL/WARNING/CRITICAL/UNKNOWN; a value is UNKNOWN when not measured (never 0); a single sample over a threshold is
`spike:true` with state NORMAL — the state changes only when the deviation lasts `sustainS` seconds; relative
thresholds compare with the baseline (median of the last hour of the server's own history); metrics without a
justified norm have no thresholds (idle CPU / low MSPT is never a fault — only `high` direction for load metrics).

## 10. Action registry (INS-007) and confirmations
- Descriptor `{id, cat, params[{name, type, req, min, max, values[], hint, secret}], perm, risk, impact, available,
  reason}`; risk READ / DIAGNOSTIC / MODIFY / DISRUPTIVE / DESTRUCTIVE / DEVELOPER / UNKNOWN.
- `v3.preview` computes availability and effects WITHOUT acting. For risk ≥ MODIFY (and UNKNOWN) it issues a
  server-side confirmation token: random 128 bit, bound to (player uuid, v3 session, action id, canonical params,
  access revision), TTL 60 s, single use. `v3.run` of such an action without a valid token → `confirmation_required`;
  wrong user/params/session/revision, expired or already used → `confirmation_invalid` (the token is consumed by
  the first attempt either way).
- Replay: `req` (requestId, 1..64 chars `[A-Za-z0-9_.:-]`) — a repeated `req` returns the remembered result with
  `dup:true` and is never executed twice (also for v2 `pinPos`/settings and, when the client sends `requestId`, for
  v1/v2 `pinSession`).
- Execution: on MAIN; permission re-read from the PermissionAPI at execution; the same shared service is used by the
  console (`/nestworld inspector action <id> [k=v …]`, op 4) and the Inspector, so both paths have identical checks
  and journal lines.
- Journal: every preview refusal, run and refusal → `logs/nestworld-inspector-audit.log` (`action`, `target`,
  `old`, `new`, `result`, `requestId`, `risk`); parameters declared `secret` are written as `<redacted>`.
- Core actions: `core.pin.mod.session` (namespace, op add|remove; MODIFY; PIN_SESSION), `core.pin.position` (dimension, x, y, z,
  expectType, op; MODIFY; PIN_POSITION), `core.settings.apply` / `core.settings.reset` (listed for discovery; use the
  settings messages §8; CHANGE_SETTINGS).

## 11. What is never sent
To anyone: file paths, server.properties / RCON / tokens, Java stack traces, class names in errors. To users without
the matching permission: other players' names/positions (VIEW_PLAYER_POSITIONS), admin journals (VIEW_ADMIN_LOGS),
internal infrastructure (threads, pools, executors — VIEW_EXECUTORS / DEVELOPER_TOOLS), Inspector actions and
commands they cannot run (the action catalog lists them as unavailable with reason `permission` only to users who
have VIEW_SERVER; a PLAYER sees only actions it could run).

## 12. Compatibility
- v1 client ↔ v3 server: identical v1 behaviour (golden vector unchanged). v2 client ↔ v3 server: identical v2.
- v3 SDK ↔ v2 server: SDK falls back to v2 (`welcome protocol 2`) and serves what v2 has; v3-only requests answer
  UNAVAILABLE with reason `server protocol 2`.
- SDK contract: additive only (new Request records, new enum constants, new optional record components via extra
  constructors). See SDK `docs/CHANGES.md`.
