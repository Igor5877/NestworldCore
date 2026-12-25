# InspectorProtocol — NestWorld Inspector (INSPECTOR-001)

Status: implemented on branch `core/inspector` (2026-12-02), not merged, not deployed. Owner decisions 2026-11-30
(evening) in `docs/NESTWORLD_INSPECTOR_PLAN-2026-11-30.md` are binding: in-game only; the mod is CLIENT-ONLY and the
server side is part of the Core; the channel is optional on both sides; access by op level only, checked on the server
for every request (view = op 2, change = op 4); no Discord; versioned protocol; every change audit-logged; no access to
files or secrets; GAMEPLAY_EQUIVALENCE (the tool never throttles or changes gameplay).

Code: Core `net.nestworld.inspect.*` (`InspectorProtocol`, `InspectorWire`, `InspectorChannel`, `InspectorServer`,
`InspectorService`, `InspectorQueries`, `InspectorNear`, `InspectorAlerts`, `InspectorHistory`, `InspectorSpikes`,
`InspectorMainCost`, `InspectorAudit`, `InspectorCommand`, `InspectorTests`); client mod `compat/nestworld-inspector`
(`net.nestworld.inspector.net.Wire`/`ClientChannel`, `model.*`, `client.*`).

## Channel
- Forge play channel `nestworld:inspect`, SimpleChannel, two messages: index 0 = C2S frame, index 1 = S2C frame;
  each message is an opaque byte array (one frame).
- Channel version string `"1"` is a FRAMING version only. Both sides register with `clientAcceptedVersions(v -> true)`
  and `serverAcceptedVersions(v -> true)`: any remote version, `ABSENT` and the vanilla marker are accepted, so the
  channel can never fail a Forge handshake. Consequences (all intended):
  - a client without the mod, and a vanilla-handshake client, joins a Core with the inspector;
  - a client with the mod joins stock Forge or an older Core (the mod shows "server has no NestWorld Inspector");
  - compatibility is negotiated in-band (hello/welcome), never by the handshake.
- The server answers a frame only if the player's client announced the channel in the Forge handshake
  (`SimpleChannel.isRemotePresent`); a raw custom payload from a client that did not announce it is ignored and counted
  (`ignoredNoChannel`). Nothing is ever sent to a player without the channel.
- Kill switch: `-Dnestworld.inspector=false` → the channel is not registered and the collector does not start.
- A CLIENT JVM that runs both the Core and the mod: the mod registers the channel first (constructor); the Core's
  registration then fails with "already registered", is logged, and the Core's server side is off in that JVM
  (integrated server = no inspector). A dedicated server never loads the mod's channel (the mod is inert there).

## Frame
```
byte   frameVersion   = 1          (another value → frame rejected)
byte   flags          bit0 = body gzip-compressed; other bits reserved, ignored
UTF    type           DataOutput.writeUTF, 1..32 chars
int    schema         schema version of this message kind (currently 1)
...    body           NBT compound (NbtIo.write), gzip-wrapped when flags bit0
```
- Golden vector (asserted by `InspectorTests.wireGolden` and the client's `WireTest`): `frame("hello", 1, {protocol:1})`
  = `0100000568656c6c6f000000010a000003000870726f746f636f6c0000000100`.
- Bodies above 8 KiB are gzip-compressed by the sender.
- Bodies are read with a strict NBT reader (`InspectorNbt`, client `SafeNbt`): same format, depth ≤ 32, accounted size
  ≤ limit, array/list lengths checked before allocation, malformed input = plain IOException. Vanilla `NbtIo.read`
  is NOT used for untrusted bytes: its error path builds a `CrashReport` whose `SystemReport` runs `lshw` — found by
  the in-server self-test, where 2000 fuzzed frames held the Server thread for minutes (seen in a
  thread dump). A malicious client could otherwise freeze MAIN with garbage frames.
- Readers skip unknown NBT keys and treat a missing number as "unknown" (NaN), never as 0. Unknown message types are
  ignored by the client and answered with `error unknown` by the server.

## Handshake (in-band)
C2S `hello {protocol, minProtocol, client, rid}` → S2C `welcome {rid, protocol, serverMin, serverMax, op, needView,
needChange, canView, canWrite, [core, topics, queries, writes, limits — only when canView]}` or S2C
`error {error:"incompatible", serverMin, serverMax}` when `[minProtocol, protocol]` and `[PROTOCOL_MIN, PROTOCOL]`
(currently 1..1) do not overlap; chosen = highest common protocol. Any other message before a successful hello →
`error no_hello`. When the player's op level changes, the server sends an unsolicited `welcome {levelChanged:true,…}`.
An older Core without the inspector never answers: the client shows "no answer" after 10 s (only reachable when the
server announced a `nestworld:inspect` channel but has no handler — not expected; normally the channel is absent).

## Requests (C2S) and answers (S2C)
| C2S | body | needs | answer |
|---|---|---|---|
| `hello` | protocol, minProtocol, client | — | `welcome` / `error incompatible` |
| `sub` | topic (`overview`/`regions`), periodMs (≥ 1000) | op 2 | immediate push of the cached frame, then pushes |
| `unsub` | topic (empty = all) | — | — |
| `get` | q, args | op 2 | `data {rid, what:q, d}` |
| `pinSession` | ns, op (`add`/`remove`) | op 4 | `result {rid, action, target, ok, reason, old, new}` |

S2C push: `data {rid:-1, what:topic, d}`; `alert {id, key, args, text, since, event}` when a new alert is raised;
`error {rid, error, …}`.

Topics (pushed by the collector at most once per period, default overview 1 s, regions 2 s):
- `overview`: `t, tick, tps, mspt, msptMax, kpi{tickMs, serialMs, waitMs, parallelMs, fraction, n} (10 s window),
  heap{usedMb, committedMb, maxMb, afterGcMb?, gcCount, oldGcCount, gcPauseMsTotal, afterGcHeapOnly, afterGcAgeMs?,
  nonHeapUsedMb?, rssMb?, containerUsedMb?, containerLimitMb?, containerInactiveFileMb?} (see "Memory"), players[{name, dim, pos[x,y,z],
  region}] (≤ 200), dims[{id, ms, players, chunks, managed, regions, freeRunning, phases{name: ms/tick}}],
  alerts[...], longTicks10m, uptimeS, core`.
- `regions`: `dims[{id, band, regions[{id, b[minCX,minCZ,maxCX,maxCZ], ms, fr, ents}] (≤ 2048)}]`.

Queries (`get q=…`):
- `history {tier 0|1|2, max}` → `{tier, step, end, n, s{tps, mspt, msptMax, serialMs, parallelMs, heapUsedMb,
  heapAfterGcMb, gcPauseMs, players: int[] centi-units, Integer.MIN_VALUE = no data}}`. `heapAfterGcMb` is heap-only
  (INSPECTOR-MEMORY-001); a point before the first GC with heap data is `Integer.MIN_VALUE` (unchanged encoding).
- `mods {seconds 2..14}` → `{mainActive, main{seconds, mainTickMs, mods[], types[], entityMods[] {k, ms, share}},
  all_blockentity[], all_entity[] {k, ms, n} (since start, all threads), hotChunks[{dim, cx, cz, ms}]}`.
- `pins` → `{mods[], blockEntities[], entities[] {id, origin, session?, inspectorOwned?, auto?}, positionPins,
  autoReasons[]}`.
- `domains` → `{lines[]}` (`ExecutionDomains.status()`, ≤ 80 lines × 300 chars).
- `spikes` → `{ticks[{t, tick, ms, gc?, gcMs?, dim?, dimMs?, phase?, phaseMs?, top?, topMs?}] newest first,
  thresholdMs, spikeLogTotal}`.
- `alerts` → `{alerts[]}`.
- `addons` → `{sections{id: NBT}, hidden, tookMs}`; MAIN, at most 1/s per player.
- `near {radius ≤ 8}` → chunk regions/band flags around the player + block entities with their execution domain and
  reason (moved from the old mod's server half); MAIN, at most 1/s per player, ≤ 4096 BEs, ≤ 1024 types.

## Permissions
- Checked on the SERVER for every request with the player's current op level (`server.getProfilePermissions`, read
  on MAIN). Pushes use the level cached per session, refreshed on MAIN once per second while sessions exist; a de-op
  stops pushes within 1 s (`error permission` sent once, subscriptions dropped).
- view (`sub`, `get`) = op ≥ 2; change (`pinSession`) = op ≥ 4. Below the level: `error permission {need, have}` and
  nothing else. A non-op gets a `welcome {canView:false, op, needView, needChange}` without core version or topics.
- The client's claims are never used. Addon sections are filtered by their own `minOpLevel` (hidden count only).

## The one write: session pin of a mod namespace
- `add`: refused when the namespace is invalid (`invalid_namespace`), not a loaded mod (`unknown_mod`; `minecraft`
  allowed), already pinned by any origin (`already_pinned`), or pins are not loaded (`pins_not_loaded`); otherwise
  `NestworldPins.requestSessionModPin(ns, "inspector: <player>")` — the existing session-pin API (same effect as a
  runtime pin: effective from the next tick, never written to the world).
- `remove`: `NestworldPins.releaseSessionModPin(ns, "inspector:")` removes ONLY session pins whose reason starts with
  `inspector:` (`not_inspector_session_pin` for an addon's session pin, `not_a_session_pin` otherwise); a namespace
  that also has a world/config pin stays pinned (`ok_still_pinned`).
- Rate: 2 writes burst, then 1 per 2 s (`rate_limited`).
- Audit: every attempt (accepted or refused) → one line in `logs/nestworld-inspector-audit.log` (and the server log,
  logger `NestWorld/InspectorAudit`), written by the daemon thread `NestWorld-InspectorAudit`:
  `<ISO time> player=<name> uuid=<uuid> op=<level> action=pinSession.add target=<ns> old=<origins|none>
  new=<origins|none> result=<ok|refused:reason>`.
- Viewing is audited too (same file, same off-thread writer): `action=view-open target=client:<mod version> result=ok`
  when a session with view rights opens (hello accepted, or the level was raised while connected), `action=view-close`
  with `result=logout | permission-lost | gone | server-stop` when it ends, and one `action=view-refused` line per
  connection for a client that said hello without the view level. `/nestworld inspector` lists the active sessions
  by name with `viewing=true|false`.

## Limits
| what | limit |
|---|---|
| C2S frame | 8 KiB (decoder skips bigger without allocating) ; NBT accounting 64 KiB |
| S2C frame | 512 KiB after gzip (bigger → `error too_large`); client NBT accounting 8 MiB |
| requests | token bucket 20 burst, 10/s per player (`rate_limited`, at most one such reply per second) |
| writes | 2 burst, 1 per 2 s |
| subscriptions | ≤ 8 per player, period ≥ 1 s |
| addons / near | ≤ 1/s per player each; addon sections 50 ms each (slower: `slowMs` added), 150 ms total (rest `timeout`), 64 KiB each (`too_large`) — the ReportSections budgets |

## What is never sent
No file paths, no server.properties/config contents, no RCON data, no other players' inventories or UUIDs (player
list = name, dimension, block position, region only — visible to op 2 who can already `/tp` and `/data`), no chat, no
IPs. The only write is the session pin above.

## Collector ("NestWorld-Inspector" daemon thread)
Once per second, off the tick threads, reads: vanilla `tickTimes` and Forge `perWorldTickTimes` (TPS = ticks per wall
second, MSPT mean/max of the ticks completed in that second), `SerialKpi.recentWindow`, MXBeans + a GC notification
listener (heap-only after GC, pauses, old-generation count), RSS and cgroup memory files (cached, re-read at most
every 5 s on this thread), the region grid (CopyOnWrite list, volatile fields), the
dimension phase accumulators (`NestworldDimensionRegion.inspectorPhaseNanosCumulative`, racy long reads, diffed),
pins (concurrent sets), `TickAttribution` (LongAdders), the player list (defensive `toArray` copy). Builds the
overview/regions frames once and sends the same bytes to every subscriber. Touches MAIN only via `server.execute` for
chat alerts and the op refresh (only while sessions exist).

Tick-thread code of the inspector: `InspectorMainCost.counting()` (one volatile read per TickAttribution entity call
and per BE batch flush; counting only while some client viewed the Mods tab in the last 30 s) and
`InspectorSpikes.record` on an already detected spike (the spike path also writes a log line and a file).

## Memory (INSPECTOR-MEMORY-001, 2026-12-21; protocol v1, additive)
Until Core 625 `afterGcMb`, history `heapAfterGcMb` and the heap alert summed `getMemoryUsageAfterGc()` over ALL pools
of a GC notification (heap + Metaspace + CodeHeap + Compressed Class Space), so "after GC" (e.g. 2314) exceeded "used"
(1886). Now only pools of `MemoryType.HEAP` count: the pool name → type map is built from `MemoryPoolMXBean`s when the
GC listener is installed (never inside the callback); a notification naming an unknown pool triggers at most one map
rebuild per 60 s, and if the name stays unknown — or the notification has no heap pool or a missing usage — the value
is NOT updated (no partial/non-heap sum). Concurrent-cycle notifications are skipped as before. No GC is forced.

`overview.heap` (MiB = NBT int, ms = NBT long, an unknown field is omitted, never 0/-1):
| field | meaning |
|---|---|
| `usedMb, committedMb, maxMb, gcCount, oldGcCount, gcPauseMsTotal` | unchanged |
| `afterGcHeapOnly` | byte 1, always present on a fixed Core (also before the first GC). Absent ⇒ old Core, post-GC unreliable |
| `afterGcMb` | heap-only used after the newest GC with heap data; absent before that |
| `afterGcAgeMs` | ms since that GC notification; only with `afterGcMb` |
| `nonHeapUsedMb` | `MemoryMXBean.getNonHeapMemoryUsage().getUsed()` |
| `rssMb` | `/proc/self/status` VmRSS; absent off Linux |
| `containerUsedMb` | cgroup v2 `memory.current` (v1 `memory.usage_in_bytes`) of the governing level, see below |
| `containerLimitMb` | `memory.max` (v1 `memory.limit_in_bytes`); absent when unlimited (`max` or ≥ 2^50 B, the v1 "no limit" value) |
| `containerInactiveFileMb` | `inactive_file` (v1 `total_inactive_file`) of `memory.stat`; absent if unreadable |

Governing cgroup level: from the JVM's cgroup (`/proc/self/cgroup`, v1 memory controller preferred, else the v2 `0::`
entry) up to the namespace root, the level with the tightest finite limit; with no finite limit, the outermost readable
level, without a limit field. Host MemTotal is NOT used for "unlimited" (lxcfs virtualises `/proc/meminfo` in LXC, so
MemTotal equals the container limit there). Files are read only by the collector thread, at most every 5 s; the
overview, alerts and the packet path use the cached numbers.

## History
Tier 0: 1 s × 600 (10 min); tier 1: 10 s × 720 (2 h); tier 2: 60 s × 1440 (24 h). Aggregation per series: mean
(tps, mspt, serial/parallel ms, heap used), max (msptMax, players), sum (gcPauseMs), last (heapAfterGcMb). In memory
only (≈ 100 KiB); a restart starts empty.

## Alerts
| id | rule (defaults; `-Dnestworld.inspector.alert.*`) | clears |
|---|---|---|
| `lowTps` | TPS < 18 for 60 consecutive seconds | 30 s ≥ 18 |
| `dimSlow:<dim>` | dimension tick > 50 ms for 60 s | 30 s ≤ 50 |
| `heapTrend` | see below | see below |
| `containerPressure` | cgroup used − `inactive_file` ≥ 95 % of the limit for 60 s (`-Dnestworld.inspector.alert.containerPct`); only with a known finite limit; not again within 30 min of the previous raise | < 90 % for 60 s, or limit unlimited |
| `fullGc` | > 3 old-generation GCs in 10 min | ≤ 1 |
| `autoPin:<kind:key>` (event) | a new auto-pin reason recorded after start | 10 min |
| `counter:<id>` (event) | a watched verify/mismatch counter grew (Core: NearestPlayerIndex verify, recipe index shadow comparator; addons: `InspectorAlerts.watchCounter`) | 10 min |
| `event:<id>` (event) | `InspectorAlerts.report(id, text)` from Core/addon code | 10 min |

`heapGrowth` (Core ≤ 625) is retired and no longer sent.

`heapTrend` args `[last block minimum MiB, max heap MiB, growth MiB, minutes]`, english "Heap after GC (heap only)
trending up: lowest L of M MiB, +G MiB over 60 min" (no leak claim, no restart advice). Rule: 10-min blocks aligned on
the collector start; a block counts only if it starts after the warm-up (30 min, `-Dnestworld.inspector.alert.heapTrendWarmupMin`)
and at least one GC with heap-only data happened in it; value = the minimum post-GC heap of those GCs. The newest 6
complete blocks m0..m5 (60 min) form pair minima a = min(m0,m1), b = min(m2,m3), c = min(m4,m5). Rising when
c − a ≥ 256 MiB (`heapTrendMinMb`) AND c − a ≥ 10 % of a (`heapTrendMinPct`) AND b − a ≥ 64 MiB AND c − b ≥ 64 MiB
(growth spread over the hour; any single step-like jump leaves one step at 0) AND c ≥ 50 % of max heap. Raised when
rising in 2 consecutive window evaluations (10 min apart; rejects a one-hour ramp that drops right after, i.e. a G1
sawtooth), at most once per 2 h. Clears when c − a < 128 MiB or c < 45 % of max heap. A window with a block without GC
data neither raises nor clears. Justification (a modded server, Core 621, 2026-12-21): heap-only old gen ~1840 of 4096 MiB
flat for 2 h → growth ≈ 0 and c = 45 % < 50 % → no alert on both counts; the false `heapGrowth` at 2287/2297 rose
~10 MiB per 10 min from mixed-in non-heap → 40 MiB per hour ≪ 256. 50 % of max sits above G1's default IHOP (45 %),
below which old-gen creep between marking cycles is normal. Sustained growth of ≥ ~260 MiB/h above half the heap raises
70 min after it starts (window 60 + confirmation 10), never earlier than 100 min after start (warm-up 30 + 70). Tests: `InspectorTests` heapTrend*/containerPressure.

`containerPressure` args `[used MiB without inactive_file, limit MiB]` (raw `memory.current` when `inactive_file` is
unknown). Only `inactive_file` is discounted (as kubelet's working set): `active_file` is the hot file working set,
reclaiming it is what thrashes. Island case 6820/7168 MiB with inactive_file 376 → 6444 = 89.9 % → no alert.

Delivery: ops (op ≥ 2) in chat as `Component.translatableWithFallback("nestworld_inspector.alert.<key>", english, args)`
(Ukrainian/English with the mod, English without), rate-limited to one line per alert id per 10 min and one line per
5 s overall (`-Dnestworld.inspector.chatAlerts=false` turns chat off); subscribed clients get an `alert` frame (toast)
and the active list in `overview`.

## Failure semantics
- Malformed/oversized C2S frame → `error malformed`/`too_large`, frame dropped; handler exceptions → `error failed`.
- A collector second that throws is counted (`/nestworld inspector`) and skipped; the next second runs.
- Addon section failures are isolated per section (ReportSections rules).
- Audit file write failure → logged at most once per minute, counted; the change is not undone.
- Server stop: collector stopped, sessions dropped, MAIN-cost counting off.

## Console
`/nestworld inspector` (status: channel, collector, sessions, counters, active alerts), `/nestworld inspector get
<overview|regions|history|mods|pins|domains|spikes|alerts|addons|near>` (the NBT a client would get),
`/nestworld inspector selftest` (`InspectorTests`).

## Open points (conservative choices made, owner may change)
- P1 Channel accepts every remote version (framing frozen at 1; real versioning in-band). Alternative: strict match —
  rejected because it would disconnect players on any mismatch.
- P2 History is in memory only (tiers above). Optional off-thread persistence not implemented.
- P3 Alert thresholds are the ones listed; the lang file hard-codes the defaults 18 / 50 in its sentence.
- P4 MAIN-by-type attribution covers block entities of dimensions the Core manages (TickAttribution's BE batch); BE
  ticks of unmanaged dimensions (vanilla loop) are only in that dimension's ms. Entity ticks are covered everywhere.
- P5 Teleport buttons only for the overworld (`/nestworld goto chunk|region` are overworld-only today); other
  dimensions show coordinates.
- P6 Player positions are sent to op 2 viewers (they can already see them with vanilla commands).
- P7 Chat alerts default ON for op ≥ 2.
- P8 The `near` view (block-entity domains) runs on MAIN on demand (≤ 1/s per player, measured 2–3 ms at r = 8 with
  680 BEs on the old mod); all other data is collected off-thread.
