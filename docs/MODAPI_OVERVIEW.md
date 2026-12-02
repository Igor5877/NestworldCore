# NestWorld Mod API — overview for mod authors

The Mod API is one small artifact, `nestworld-modapi` (packages `net.nestworld.modapi.*`, built from `projects/modapi`).
Build against it; you never need NestWorld Core classes. It has **no dependency on NestWorld Core** (checked with
`jdeps`: only `java.*`, `net.minecraft.*` and `org.slf4j`), and every facade also works on **ordinary Forge**: there it
uses a built-in fallback whose behaviour is part of the contract (see each entry's "stock Forge" column).

Why it exists: NestWorld Core ticks parts of the world on several threads. The facades below are the supported way
for a mod to (a) change game state safely from wherever it runs, (b) run its own heavy work in parallel, or (c) tell
the server about itself. Calling Core classes (`net.nestworld.region.*`, `net.nestworld.api.*`, …) directly or by
reflection is not supported and may break on any Core update.

Status words: **frozen** = public API, changes only with a version bump; **internal-first draft** = used by NestWorld's
own compat addons, may still change before it is frozen (read its "Open points").

| Facade | What it does | Status | One-line guarantee | Stock Forge | Contract |
|---|---|---|---|---|---|
| `entity.NestWorldEntities.setVelocity(entity, vec)` | set an entity's velocity from any thread | frozen (API-1A, verified 2026-09-29) | applied by the entity's owner thread; the latest intent wins, a stale earlier call never overwrites a newer one | applied on the server thread (marshalled if called elsewhere) | [SetVelocityPrimitive.md](contracts/SetVelocityPrimitive.md) |
| `inventory.NestWorldInventory.setSlot(player, slot, stack)` | set one player inventory slot from any thread | frozen (API-1B, verified) | applied by the player's owner; versioned per slot, never applied to a re-created player object | applied on the server thread | [InventorySetSlotPrimitive.md](contracts/InventorySetSlotPrimitive.md) |
| `domain.NestWorldDomains.open(name)` → `DomainHandle` | run a bounded piece of your server-tick work on a dedicated thread (one serial queue per name) | internal-first draft | FIFO, the levels you name are not ticked by MAIN while your job runs; `submit` false ⇒ run it yourself now | `submit` always false (run inline) | [ExecutionDomainPrimitive.md](contracts/ExecutionDomainPrimitive.md) |
| `domain.NestWorldDomains.openKeyed(name)` → `KeyedDomainHandle` | run many independent units (keys) of your mod in parallel on one shared Core pool | internal-first draft (K1) | one key (or coupled group) never on two threads, FIFO per key; your job sees live block entities of its own claims only | `submit` always false, claims/coupling no-ops | [ExecutionDomainPrimitive.md](contracts/ExecutionDomainPrimitive.md) v2, rationale [ExecutionDomainKeyed.md](contracts/ExecutionDomainKeyed.md) |
| `pins.NestWorldPins` | ask that a mod namespace ticks on the MAIN thread for this run; query pin state | internal-first draft | a valid request pins the namespace from the next tick (queued if early); audit trail with your mod id and reason | `state` = SINGLE_THREADED_PLATFORM, `ticksOnMain` true | [ModApiPins.md](contracts/ModApiPins.md) |
| `diagnostics.NestWorldReports` | add a read-only diagnostic section to player bug reports / the inspector | internal-first draft | your provider is called on MAIN, isolated (an exception or timeout affects only your section), bounded size | accepted, never called | [ReportSections.md](contracts/ReportSections.md) |
| `diagnostics.NestWorldJournal` | add observation-only item-movement rows to the server's item journal | internal-first draft | best effort, never blocks or throws; rows namespaced `<source>:<kind>` | `active()` false | [ItemJournal.md](contracts/ItemJournal.md) |

Version and platform at runtime: `NestWorldApiVersion` (API_VERSION = 1.1.0, `platform()` NESTWORLD | STOCK_FORGE,
`nestworldBacked(feature)`). How to build against it and ship it: [PACKAGING.md](PACKAGING.md) ("Versioning,
publishing and consuming"); a complete example: `examples/nestworld-example-mod`; practical rules:
[MOD_AUTHOR_GUIDE.md](MOD_AUTHOR_GUIDE.md).

Rules that apply to everything here
- Facades are thread-safe unless their contract says "MAIN only" (domain `submit`/`claim`/`await*`).
- No facade throws for runtime conditions (missing Core, stopping server, invalid target); only programming errors
  (null mandatory arguments, malformed ids) throw `IllegalArgumentException`.
- Types named `*Backend` / `*BackendRegistry` are the platform SPI between Core and the API — not for mods.
- Timing between "you called" and "it happened" is never part of a contract unless stated (usually ≤ 1 tick);
  ordering guarantees are.

Not in the Mod API (do not use): `net.nestworld.api.NestworldApi`, `net.nestworld.inspect.InspectorSections`,
`net.nestworld.diagnostics.journal.ExternalJournal` and every other Core class. They remain for compatibility with
existing NestWorld addons that bind them by reflection; new code uses the facades above.
