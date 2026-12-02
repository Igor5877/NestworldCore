# ITEM-JOURNAL-001 — `itemJournal` capability (SPI 1.1) and the `integrity-journal` module

**Status: IMPLEMENTED, stage A (read-only observers through public APIs) and stage B (transaction
bounds at the click handler, mutating thread at block entities, item-entity region transfers).**

## Why

A player report about duplicated, lost or "not applied" items must arrive with what the server
saw around that moment, so the team can read it on the Azuriom report page instead of opening the
container, reading logs and reproducing the bug. The module adds nothing to gameplay.

## SPI surface (minor bump 1.0 → 1.1)

| Type | Role |
|---|---|
| `ModuleContext.subscribeItemJournal(ItemJournalSink, ReportExporter)` | capability `itemJournal: 1`; default method returns null, so 1.0 contexts stay source-compatible |
| `ItemJournalEvent` | immutable record of Java values; absent ints are `ItemJournalEvent.NONE` |
| `ItemJournalSink` | receives batches on Core's delivery thread |
| `ReportExporter` | writes report files into a Core-provided directory |

`ExternalModuleLoader.SPI_TYPES` and the `:module-spi` artifact include the three new types.

## JournalTap

```
Responsibility:
  Move observations off game, network and logging threads without ever blocking them.
Does:
  - offer(): non-blocking, bounded queue of 65 536; a full queue increments a drop counter
  - delivers batches (<= 4096, every 50 ms) on the daemon thread "NestWorld item journal"
  - passes the drop count with each batch, so the module can mark missing data
Does NOT:
  - persist, retry, reorder or invent observations
  - hand any Minecraft object to module code
Threading:
  offer(): any thread. Sink: delivery thread. Exporter: caller of IntegrityReports.export
  (the Integrity mod's report I/O worker). Never a game thread.
Invariant:
  No game, region, network or logging thread waits for the journal or for module code.
Failure:
  sink throws -> tap closes, observers become inert, the module is failed through
  ModuleRegistry.requestRuntimeFailure (thread-safe request, applied by the registry).
Lifecycle:
  Opened on the server thread by subscribeItemJournal; one live tap per JVM; closed by the
  ResourceHandle revoke at quiesce, failure or server stop.
Evidence:
  compile + live dedicated-server boot (module RUNNING, heartbeat/log/command rows exported
  through /nwdiag journal); module smoke ReportWriterSmoke (14 checks).
```

## JournalObservers (stage A)

| Row | Source | Thread recorded |
|---|---|---|
| PACKET | Netty handler `nestworld_item_journal` before `packet_handler`; reads getters of container click/close, place-recipe, creative-slot, pick-item and carried-item packets, then passes the packet on unchanged | network thread |
| SLOT | `ContainerListener` on the player's inventory menu (login) and each opened menu (`PlayerContainerEvent.Open`); before/after from the listener's own snapshot | thread that ran `broadcastChanges` (**observer**, not necessarily the mutator) |
| DROP / PICKUP / CRAFT | `ItemTossEvent`, `PlayerEvent.ItemPickupEvent`, `PlayerEvent.ItemCraftedEvent` | event thread |
| CHUNK | `ChunkEvent.Load/Unload`, `ChunkDataEvent.Save`, only for chunks with a SLOT change in the last 1200 ticks | event thread |
| LOG / COMMAND | log4j appender on the root logger (WARN and ERROR); `CommandEvent` with arguments removed for private-message and login commands | logging / command thread |
| HEARTBEAT | `ServerTickEvent` END every 20 ticks | server thread |
| MENU_OPEN / MENU_CLOSE | `PlayerContainerEvent.Open` / `Close` (see "Menu rows") | thread that opened / closed the menu |

Does NOT:
- cancel or change any event, packet or menu;
- remove listeners from live menus (a region thread may be iterating them); a listener becomes
  inert when the tap closes and disappears with its menu;
- store raw NBT: a 16-hex SHA-256 prefix of the tag text (first 64 KiB plus length) only.

`ContainerListener` dispatch goes through `ModCallbackRouter`; observers live in
`net.nestworld.*`, are classified REGION_SAFE and run inline. They only copy values and offer
to the queue, so they are safe on region threads. `addSlotListener` calls `broadcastChanges()`
once, exactly as vanilla does when it adds its own listener in `initMenu`.

## Menu rows (MENU_OPEN / MENU_CLOSE)

Observation only, REGION_SAFE like the other observers: they copy values and offer to the queue.

| Field | Value |
|---|---|
| `kind` | `MENU_OPEN` (`PlayerContainerEvent.Open`) or `MENU_CLOSE` (`PlayerContainerEvent.Close`); the client's `ServerboundContainerClosePacket` stays a PACKET `CONTAINER_CLOSE` row |
| `container` | menu type registry key (`ForgeRegistries.MENU_TYPES`), or `unknown` |
| `containerId` | the menu's `containerId` |
| `thread` | the thread that handled the open / close (with region threading: which thread served the menu) |
| `dim` | the player's dimension |
| `x/y/z`, chunk | the block the menu belongs to, when known (see below); otherwise absent |
| `detail` | `menu=<type>;class=<menu class simple name>[;block=<block id>;be=<BlockEntity simple name>;face=<face>]` (`blockDim=` when the click was in another dimension; then no position) |

The block is known when the player's last `PlayerInteractEvent.RightClickBlock` (server side, any outcome)
happened in the same or the previous server tick before `MENU_OPEN`. That event's handler records the position,
the block id, the class of the **existing** block entity (`getExistingBlockEntity`: a map lookup that never
creates one) and the face. `MENU_CLOSE` repeats the block of the open menu with the same `containerId`. Menus
opened by items, commands or keybinds carry no position. Values in `detail` have `;` and `=` replaced by `_`.

## IntegrityReports

`IntegrityReports.export(UUID player, Path directory)` is the only entry for mods. It calls the
module's exporter on the caller's thread, then keeps only `item-journal.jsonl` (≤ 256 KiB) and
`server-log.jsonl` (≤ 128 KiB) that the exporter reported, and deletes any other new file. Any
failure returns an empty set; the report is saved without journal files.

After the exporter it adds Core's read-only report sections (`IntegrityReports.exportSections`, also called
directly by the `integrity-server` module 1.1.0): `ReportSections.collect(server, player, 50, 150, 65536)`,
waited for at most 400 ms, each entry written as `report-<id>.json` (see docs/contracts/ReportSections.md,
"Report files"). A file the exporter writes under such a name is deleted like any other unknown file.

## Module `integrity-journal` 1.0.0

Pure Java over the SPI (no Minecraft types), so it needs no SRG reobfuscation; the descriptor
declares `"mappings": "srg"` for production servers. Keeps the last 50 000 observations; markers
record observations Core dropped. The report contains the last 6000 ticks for the player plus
global CHUNK and HEARTBEAT rows, at most 1900 rows / 250 KiB (newest kept).

Transaction bounds are **inferred**: an inventory action packet opens a transaction, changes
seen for that player within 3 ticks belong to it, then an inferred `TX_COMMIT` closes it. The
header says `"txBoundaries": "INFERRED", "threadMeaning": "OBSERVER"`, and the Azuriom plugin
shows both limits. Each lost observation becomes one missing `seq` number, which the plugin
reports as missing data instead of drawing a "did not happen" conclusion.

Build: `./gradlew :integrity-journal-module:jar` → `modules/integrity-journal/build/libs/integrity-journal-1.0.0.jar`,
installed as `<server>/nestworld-modules/integrity-journal-1.0.0.jar` (full restart).

## Live verification (2026-11-30, scratch dedicated server, build 47.4.548-feat-integrity-journal)

- Module discovered from `nestworld-modules/` and RUNNING; registry disposed it at `stop`.
- A protocol-763 test client (offline mode, loopback only) joined, received 32 diamonds by RCON
  `/give` and sent five clicks: pickup to cursor, place, shift-click, pickup, drop outside the
  window. `/nwdiag journal <uuid>` exported 5 inferred transactions with packet `stateId`/click
  type, SLOT and cursor rows, the DROP with position and chunk; every transaction balanced to 0.
- WARN lines from Core (`tick spike`) and RCON commands were in `server-log.jsonl`;
  `/msg TestPlayer <text>` was stored as `/msg …`.
- The Azuriom plugin read the exported files: 5 transactions, 0 rule violations, journal complete.

Known noise: `/give` drops a cosmetic one-item entity through `player.drop`, so a DROP of 1 appears
outside any transaction next to the COMMAND row.

## Stage B — hooks in patched classes

`JournalHooks` is the only entry. Each method costs one volatile read when no journal is
subscribed, catches everything and never changes game state.

| Hook | Patch / file | Rows |
|---|---|---|
| `clickStart` / `clickOutcome` / `clickEnd` | `ServerGamePacketListenerImpl.handleContainerClick`, wrapped in try/finally after `ensureRunningOnSameThread` | `TX_START` with packet fields; `TX_COMMIT`; `TX_ROLLBACK` with `rejected_container`, `spectator`, `invalid_menu` or `invalid_slot`; `RESYNC` (`stale_state_id`) when the client's stateId was stale and the server sent the full state |
| `blockEntityChanged` | `BlockEntity.setChanged(Level, BlockPos, BlockState)` | `MUTATE` with the thread that changed the block entity; only at positions with a SLOT row in the last 1200 ticks, once per thread per tick |
| `itemTransferSent` / `itemTransferApplied` | `BoundaryEntityTransfer` (Core source) | `MAILBOX_SEND` / `MAILBOX_RECEIVE` for `ItemEntity` ownership transfers, joined by the mailbox audit id |

SLOT rows observed on the click thread inside the hooked call carry the click's transaction id
(`ThreadLocal`, set and cleared by the same call). The module joins the Netty PACKET row to the
Core transaction by stateId and slot, and infers bounds only for actions without a hook
(place-recipe, creative slot, container close); the report header says `CORE`, `MIXED` or
`INFERRED`. The Azuriom plugin marks CROSS_THREAD when MUTATE rows from two threads hit one block
in one tick.

Hot-path cost: `setChanged` performs one `ConcurrentHashMap` lookup (boxed long key) while the
journal is subscribed; nothing when it is not. No locks are taken on game threads.

Patches were regenerated with `:forge:genPatches`; only `ServerGamePacketListenerImpl.java.patch`
and `BlockEntity.java.patch` carry the change (an equivalent reshuffle of
`TheEndGatewayBlockEntity.java.patch` produced by the generator was reverted). The pre-existing
`checkAndFixPatches` findings (import changes in other patches) are unrelated.

### Stage B live verification (2026-11-30, scratch server, reinstalled from the installer)

Test client opened a real chest and clicked: shift-click into the chest (`TX_START/TX_COMMIT`,
chest +32 at `9 -60 7`, inventory −32, header `CORE`), invalid slot 99 (`TX_ROLLBACK invalid_slot`),
stale stateId (`RESYNC stale_state_id`, `MUTATE` by `Server thread`), click back (balance 0).
Item-entity ownership transfers appeared as MAILBOX_SEND/RECEIVE pairs.

Not verified: two region threads changing one container in one tick (needs a multi-region world).

## External events

Compat addons may add observation-only rows through the Core facade
`net.nestworld.diagnostics.journal.ExternalJournal` (an addon binds it reflectively, so it keeps
loading on Cores without it):

```java
public static boolean active();   // one volatile read: true iff a journal subscriber is live (same condition as JournalHooks)
public static void offer(String source, String kind, java.util.UUID player, String item,
                         long requested, long accepted, String dim, long posAsLong,
                         String target, String detail);
public static long rejected();    // events dropped for an invalid source/kind format
```

Rules:

- `offer` may be called from any thread; it never blocks and never throws (RuntimeException and
  LinkageError are caught). Callers check `active()` first and build their strings only after it.
- `source` must match `[a-z0-9_]{1,32}` and `kind` `[A-Z0-9_]{1,48}`; otherwise the event is dropped
  and counted in `rejected()`. The row kind written is `"<source>:<kind>"`, so external kinds are
  namespaced by source and can never collide with Core kinds.
- `item`, `dim` and `target` are truncated to 200 characters, `detail` (`key=value;key=value`) to
  1000 characters with control characters removed.
- `posAsLong` is `BlockPos.asLong` or `Long.MIN_VALUE` for "no position" (then x/y/z/chunkX/chunkZ
  are `ItemJournalEvent.NONE`).
- Record mapping: `item` → `item`, `requested` → `before`, `accepted` → `after` (clamped to int),
  `target` → `container`, plus the record components `source` and `detail` (null on every Core
  row). `thread` is the calling thread's name and `tick` the current server tick, like other rows.
- The event goes through the normal `JournalTap.offer` path (no second queue): a full queue drops
  it and counts it in the existing dropped counter.
- External events are observation-only: they describe what a mod saw and never change gameplay.

## Mod API facade — `net.nestworld.modapi.diagnostics.NestWorldJournal` (MODAPI-FACADES-001)

Status: INTERNAL-FIRST DRAFT (implemented 2026-12-02). `ExternalJournal` stays for existing reflective callers.

```java
if (NestWorldJournal.active()) {                         // registry volatile read + Core's one volatile read
    NestWorldJournal.event("mymod", "BUS_EXPORT")        // source [a-z0-9_]{1,32}, kind [A-Z0-9_]{1,48}
        .player(uuid).item("minecraft:iron_ingot").requested(64).accepted(60)
        .level(level.dimension()).pos(pos).target("ae2:storage_bus").detail("k=v")
        .offer();                                        // never blocks, never throws
}
long NestWorldJournal.rejected();
boolean NestWorldJournal.validNames(String source, String kind);
```

- Same semantics as "External events" above (field mapping, limits, namespacing, observation only). Unset amounts and
  position are passed as `Long.MIN_VALUE` = NONE.
- Delivery: best effort (inactive → dropped, full queue → dropped + counted, invalid names → dropped + `rejected()`).
  Temporal: the row's tick and thread are taken at `offer()`. Visibility: rows are visible to journal subscribers only
  (integrity module / reports).
- `active()` stays cheap: build the event only when it is true.
- Stock Forge: `active()` false, `offer()` no-op, `rejected()` 0.

Tests: `ModApiFacadeStandaloneTests` (builder → backend field mapping incl. defaults, stock behaviour),
`ModApiFacadeTests.runServer` (`active()` equals `ExternalJournal.active()` on a real server).

Migration note — AE2 addon `glue/DiagJournal` (frozen): `ExternalJournal.active()` / `offer(source, kind, player, item,
requested, accepted, dim, posAsLong, target, detail)` via MethodHandles → `NestWorldJournal.active()` /
`NestWorldJournal.event("ae2", kind).player(..).item(..).requested(..).accepted(..).level(..).pos(..).target(..)
.detail(..).offer()`. Open point J1: a typed `dim` from `ResourceKey<Level>` and a raw `String` are both offered; the
Core row stores the string either way.
