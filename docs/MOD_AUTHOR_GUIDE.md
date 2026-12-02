# Writing a mod that runs well on NestWorld Core (and unchanged on Forge)

NestWorld Core is a Forge 1.20.1 server that ticks the world on **several threads at once**. The map is cut into
**regions** (rectangles of chunks); each busy region gets its own thread (a *region thread*), and the usual "Server
thread" (*MAIN*) does the rest. Most mods work unchanged. The ones that break share a handful of habits that are
harmless on a single thread. This page lists them, shows the fix with the example mod's code
(`examples/nestworld-example-mod`), and explains how to test your mod.

## What breaks on a region-threaded server, and why

**1. Static mutable game state shared by block entities or entities.** A `static Map` of "all my machines", a static
queue, a static "current network" — two region threads can touch it at the same time. *Fix:* keep state in the block
entity (or in an object owned by exactly one block entity). Static is fine for constants and for thread-safe
diagnostic counters nobody's game logic reads (`WriteDetector.CONCURRENT_RIGHT` in the example).

**2. A global tick handler that writes into block entities.** `ServerTickEvent` / `LevelTickEvent` run on MAIN; your
block entities may be ticking on a region thread at that very moment. The example's
`antipattern/StaticNetworkRegistry` does exactly this and the test catches it writing into a bin while the bin's own
tick runs elsewhere. *Fix:* do the work in a block entity's own tick (`BinBlockEntity.serverTick`).

**3. Cached references to other block entities kept across ticks.** The other block entity may be unloaded, replaced,
or ticked by another thread by the time you use it. *Fix:* look it up again at tick time from the position
(`level.getBlockEntity(target)` in `BinBlockEntity.pushOne`), get its capability, use it, drop it.

**4. Reaching far away.** NestWorld guarantees that block entities **close to each other** never tick at the same
time: within a region they share one thread, and near a region border (a band of 2 chunks = 32 blocks on each side)
they tick together on MAIN. So a machine may synchronously talk to block entities a few blocks away — the example's
cable is at most 8 blocks long. Talking synchronously to something tens of blocks away (wireless links, long
networks, "ender" storage) is not covered. *Fix:* keep direct interaction short; for long-range networks see "When
you need a pin" below.

**5. Moving items without "simulate first".** Under contention, a half-done transfer loses or duplicates items.
*Fix:* simulate insert → extract → insert, and put back what was not accepted (`BinBlockEntity.pushOne`). This is good
Forge practice anyway.

**6. Doing world changes from your own threads.** Worker threads, async tasks or executors that call `setBlock`,
touch entities or inventories race with every tick thread (also on plain Forge). *Fix:* hand results back to the
server thread with `server.execute(...)`, or use the Mod API (`NestWorldEntities.setVelocity`,
`NestWorldInventory.setSlot`), which applies the change on the right thread on both platforms.

**7. Assuming "the server thread" in `Thread` checks.** `server.isSameThread()` is false on a region thread even
though your block entity tick is legitimate. Do not refuse work or skip logic because of it; if you only need "am I on
a game thread", don't check at all.

## What you get from the API

One small artifact, `net.nestworld:nestworld-mod-api-forge-1.20.1` — see [MODAPI_OVERVIEW.md](MODAPI_OVERVIEW.md) for
everything it offers (velocity and inventory changes from any thread, execution domains, pins, report sections, item
journal) and [PACKAGING.md](PACKAGING.md) ("Versioning, publishing and consuming") for the build setup. Every facade
also works on plain Forge. Check at runtime with `NestWorldApiVersion.platform()` / `nestworldBacked(feature)`.

The example mod uses two of them:
- a **report section** (`NestWorldReports.registerSection("nwexample", "bins", ...)`): your mod's state attached to
  player bug reports;
- an **item journal event** (`NestWorldJournal.active()` then `event(...).offer()`): every item your machine moves,
  visible in the server's item-movement journal, at no cost when nobody listens.

## How to test your mod

The example's test is the template: **a conservation ledger plus a race detector**, run on plain Forge and on
NestWorld with the machines in different places.
- *Ledger:* put a known number of items in, let the machines run, count everything at the end
  (`/nwexample ledger`). On every platform the total must equal what you put in.
- *Race detector:* give every inventory a tiny "who is writing right now" guard (`WriteDetector`: an atomic
  reference to the writing thread) and count overlaps. On plain Forge it is always 0; on NestWorld it must stay 0 for
  correct code. The antipattern makes it climb.
- *Placement:* on NestWorld, test with machines inside one region, inside another region, and straddling a region
  border. A test server can force that layout: `/nestworld splitat <region> x <chunkX>` and
  `/nestworld freerun <region>` (and `-Dnestworld.autoMerge=false` so idle regions are not merged back).
- *Where and what does my code cost:* `/nestworld status full` (regions, which are busy), `/nestworld tickphases`
  (time per tick phase), `/nestworld serialkpi` (serial vs parallel milliseconds per tick), and the inspector's
  per-mod cost views.

Results for the example (2026-12-02): see the "Example results" section at the end.

## When you need a pin and how to declare it

A *pin* makes all entities and block entities of a mod tick on MAIN, i.e. like plain Forge. You need it when your mod
cannot follow rules 1–4: a global network ticked from a server tick handler, static shared state you cannot remove,
long-range synchronous links. Ask for it at startup — it lasts for this server run only and is shown to the server
owner with your reason:

```java
NestWorldPins.requestSessionPin("yourmodid", "yourmodid", "global network manager writes into machines from ServerTickEvent");
```

A pin costs parallelism for your mod (everything of it runs on one thread again), never correctness. The example mod
needs no pin. The server owner can also pin your mod with `/nestworld pinmod <modid>`.

## What is not stable yet

Facades marked **internal-first draft** in MODAPI_OVERVIEW.md (execution domains, keyed domains, pins, report
sections, journal) may still change before they are frozen; the entity-velocity and inventory set-slot facades are
frozen. The keyed execution domains are meant for NestWorld's own compat addons for now: they need claims, barriers
and careful threading; the capability-at-tick-time pattern above is the recommended way for third-party machines.
NestWorld Core accepts exactly the Mod API version it was verified with (see PACKAGING.md, open point V1).

## Example results (2026-12-02; evidence `/root/perf1b-rig/kit/runs/`)

Setup: the example mod jar (provider 1.1.0 inside) on (a) unmodified Forge 1.20.1-47.4.20 and (b) NestWorld Core
47.4.611; a flat test world on tmpfs; three pairs of each variant: one straddling a region border (bins at x=14 and
x=18, border between x=15 and x=16), one deep inside region #1 (x=−300), one deep inside region #2 (x=+300); on Core
both regions free-running (`splitat 0 x 0`, `freerun`, `autoMerge=false`); 500 items per pair moving back and forth
for 5 minutes.

| platform | right way: items | right way: overlapping writes | antipattern: items | antipattern: overlapping writes |
|---|---|---|---|---|
| stock Forge 47.4.20 | 1500 / 1500 (≈12,000 moves per pair) | 0 | 1500 / 1500 | 0 |
| NestWorld 47.4.611 | 1500 / 1500 (≈12,000 moves per pair) | **0** | 1500 / 1500 | **660** |

- The right way is exact and race-free on both platforms (CONFIRMED, 397k inventory writes on Core).
- The antipattern is harmless on stock Forge and races on NestWorld: its server-tick handler wrote into bins while
  the bins' own ticks ran on the region threads (CONFIRMED by the detector). In these 5 minutes the races did not yet
  lose or duplicate items — a race that has not cost items yet is still a bug; the detector shows it long before the
  ledger does.
- The example needed no pin.
