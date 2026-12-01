# PLAYER-TICK-MENU-SPLIT-001 — keep open menus on MAIN when a player ticks on a region thread

Status: implemented (commit "Core: PLAYER-TICK-MENU-SPLIT-001 …" on `core/kpi-menu`), tested with a protocol bot on
`/root/core-b-test`. Not deployed anywhere.

## Problem (verified in code)

`NestworldDimensionRegion.tick()` step 3b: a player opted into the #31.3 experiment
(`-Dnestworld.playerTickRegionExecution=true` + `/nestworld playertickexperiment add <name>`) has the whole
`level.tickNonPassenger(player)` → `ServerPlayer.tick()` executed on the owner region's thread. `ServerPlayer.tick()`
contains the menu unit

```java
this.containerMenu.broadcastChanges();
if (!this.level().isClientSide && !this.containerMenu.stillValid(this)) {
   this.closeContainer();
   this.containerMenu = this.inventoryMenu;
}
```

so the open menu (e.g. a storage terminal that reads a whole network inventory) was ticked on the region thread while
the mod owning its data may be pinned to MAIN.

## Change

Flag `-Dnestworld.playerTickMenuOnMain` (default **true**; `false` = previous behaviour, for comparison).

1. Vanilla patch (`ServerPlayer`): the menu unit is moved verbatim into `public void nestworldTickContainerMenu()`;
   `tick()` calls it unless `NestworldPlayerMenuDeferral.skipInRoutedTick(this)`.
2. Step 3b, MAIN: when a player is actually bucketed for a region (owner resolved), MAIN first calls
   `NestworldPlayerMenuDeferral.preRunOnMain(player)` = `player.nestworldTickContainerMenu()`.
3. The routed Runnable sets a per-thread marker (`enterRouted(player)` / `finally exitRouted()`) around
   `level.tickNonPassenger(player)`; `skipInRoutedTick(self)` is true only when the marker on the **current thread**
   is this very player → the unit MAIN already ran is skipped.
4. Vanilla patch (`AbstractContainerMenu.broadcastChanges()` head): on a thread carrying a marker, the call is queued
   (`deferBroadcast`) and MAIN runs it in `drainOnMain()` right after `pool.runWorkRound(playerTickBuckets, …)`
   (deduplicated by menu identity). This covers other menu syncs reached inside the routed tick (see call sites).
5. Counters: `/nestworld playertickexperiment status` (new subcommand): menus ticked on MAIN (pre-run), skips in the
   routed tick, menus ticked OFF main (flag false), deferred/drained extra broadcasts, last thread names, top-10 menu
   classes for each.

### No-op for players not in the experiment (the default for everyone)

- `preRunOnMain` is only reached inside `if (PLAYER_TICK_REGION_EXECUTION && PlayerTickExperiment.isEnabled(uuid))`
  and `owner != null`.
- The marker is only set inside the routed Runnable. For every other `ServerPlayer.tick()` /
  `broadcastChanges()` call the marker of the current thread is null → `skipInRoutedTick` / `deferBroadcast` return
  false after one `ThreadLocal.get()`; the vanilla code runs unchanged in the same place.
- `drainOnMain()` returns immediately on an empty queue.
- Run evidence: bot joined, not opted in → all counters 0 (see Results).

## Menu call sites reachable from the player tick

| call site | thread in this Core | inside the routed tick? | handling |
|---|---|---|---|
| `ServerPlayer.tick()` menu unit (broadcastChanges, stillValid, closeContainer → `menu.removed`, `PlayerContainerEvent.Close`) | routed player: region thread | **yes** | runs on MAIN before dispatch (pre-run), skipped in routed tick |
| `AdvancementRewards.grant()` → `containerMenu.broadcastChanges()` (advancement with item rewards, triggered from `CriteriaTriggers.TICK`/`LEVITATION` in `ServerPlayer.tick`) | caller's thread | **yes** (rare) | queued by the `broadcastChanges()` head guard, drained on MAIN after the round |
| `ServerPlayer.take()` (≈ l.852) → broadcastChanges | `Player.aiStep → touch → ItemEntity/ExperienceOrb.playerTouch`, i.e. `ServerPlayer.doTick()` | no — `doTick()` is called from `ServerGamePacketListenerImpl.tick()` (connection tick, MAIN); `tickNonPassenger` calls `tick()`, not `doTick()` | none needed (the head guard would catch it anyway) |
| `ServerPlayer.openItemGui()` (≈ l.1014) → broadcastChanges | use-item packet path | no — packet handler on MAIN, or the separate #31.4 use-item experiment (`PlayerUseItemDispatcher`), which does not set this marker | out of scope (see "for the lead") |
| `openMenu` / `openHorseInventory` → `closeContainer()` (≈ l.974/1001) | interaction / packet paths | no | none |
| `Player.tick()` stillValid → closeContainer; inventory `inventoryTick` | `doTick()` (MAIN) | no | none |
| `ServerGamePacketListenerImpl` container click / close / recipe / creative slot → broadcastChanges, stillValid | packet handlers, MAIN | no | none |
| `AbstractContainerMenu.slotsChanged` / `addSlotListener` → broadcastChanges; vanilla menus' own broadcastChanges (anvil, grindstone, loom, …) | wherever the container changes | only if a container changes inside the routed tick | head guard (queued to MAIN) |
| commands (`give`, `clear`, `item`, `loot`) | MAIN | no | none |

Limitation: a **mod override** of `broadcastChanges()` runs its own code before calling `super`. The unit moved to MAIN
covers the normal per-tick call completely (the override runs on MAIN). For the rare *extra* calls inside the routed
tick (row 2), the override's own pre-`super` part still runs on the region thread, then `super` is queued and the
whole override runs again on MAIN during the drain. Covering that would need a transform of every override; not done.

## InventoryMenu decision

All menus go to MAIN, including the player's own `InventoryMenu` (what `containerMenu` is when nothing is open).
Reasons: (1) mods add slots/data to the inventory menu and listen to its slot changes (curios-style hooks, criteria),
(2) one rule is simpler to reason about than a class list, (3) `stillValid`/close logic is identical for both.
Cost: MAIN performs one `broadcastChanges()` over the 46 inventory slots per routed player per tick (a few µs each;
~0.1–1 ms per tick at 100 routed players) — work that the experiment had moved off MAIN. It is accounted in
`playerTick` phase time and in SERIAL-KPI `serialMs`.

## Ordering decision: BEFORE the routed tick (on MAIN)

Vanilla order inside `ServerPlayer.tick()`: `gameMode.tick()`, `wardenSpawnTracker.tick()`, invulnerability
counters, **menu unit**, camera follow, `CriteriaTriggers.TICK`, levitation, fall/lava tracking,
`advancements.flushDirty()`.

Option "after the round" was examined first and rejected because it changes observable behaviour:
`broadcastChanges()` fires slot listeners → `CriteriaTriggers.INVENTORY_CHANGED` → advancement progress; vanilla
flushes it to the client in the same `tick()` (`advancements.flushDirty` at the end). Run after the tick, that
advancement packet would go out one tick later — for every inventory-triggered advancement. It also inverts
"close invalid menu" vs the tick tail, and for a free-running owner region there is no "after the round" in the same
server tick at all (the work is posted, not awaited).

Chosen: **before** (MAIN runs the unit when it buckets the player). This keeps the unit's position relative to
everything after it (incl. `flushDirty`) and is exactly one menu tick per server tick, also for free-running owners.
Remaining differences versus vanilla (all one-tick shifts of rare events):

- `gameMode.tick()` now runs after the menu unit. It can complete a *delayed* block destroy (client finished breaking
  before the server allowed it): the tool's durability change is synced by the next tick's broadcast (50 ms later)
  instead of this tick's; if that destroyed block is the open container, the menu is closed one tick later.
- `wardenSpawnTracker` / invulnerability counters do not touch menus — no difference.
- If a free-running owner region drops or delays the posted player tick ("latest batch wins" mailbox), the menu was
  still ticked on MAIN that tick (an extra, idempotent sync) — vanilla would not tick the player at all; this is a
  property of the existing experiment, not of this change.

Concurrency note: for a free-running owner region the player's previous routed tick can still be running when MAIN
pre-runs the menu. MAIN already touches the same player concurrently in that case (`doTick()` on the connection
tick), so this is the existing hazard class of the experiment, not a new one.

## Self-test

`NestworldPlayerMenuDeferral.selfTest()` (startup, `-Dnestworld.autoPinTest=true` or
`-Dnestworld.menuDeferralTest=true`): marker identity (routed player yes, another player inside the same routed tick
no, null no), no leak to another thread, cleared by `exitRouted`. Log: `[PLAYER-TICK-MENU-SPLIT SELF-TEST] PASS`.

## Results

See summary at the end of this file.

## Results summary (2026-12-01, /root/core-b-test, Core 47.4.572-core-kpi-menu, protocol bot `menubot`)

Same test copy, `-Dnestworld.playerTickRegionExecution=true`, bot joins with the TEST-ONLY
`-Dnestworld.bypassForgeHandshake=true`. Evidence: `/root/core-b-test/out/runA2-menuOnMain/` and
`/root/core-b-test/out/runB-menuOffMain-negctl/` (bot-not-opted.txt, bot-opted.txt, final.txt, bot.log).

| run | bot state | counters |
|---|---|---|
| A2 flag default (true) | joined, NOT in experiment (15 s) | all 0 — CONFIRMED no-op for non-opted players |
| A2 flag true | in experiment, ~60 s | menusOnMain(preRun)=1207, skippedInRoutedTick=1205, menusTickedOffMain=0; lastPreRun=`Server thread`, lastRoutedPlayerTick=`NestWorld-Region-0`; class: `InventoryMenu` 1207 |
| B flag false (negative control) | in experiment, ~60 s | menusOnMain=0, menusTickedOffMain=1221, lastOffMainMenuTick=`NestWorld-Region-0`; class: `InventoryMenu` 1221 |

- CONFIRMED (InventoryMenu): with the flag the player tick ran on a region thread while its menu was ticked on the
  Server thread; without it the menu was ticked on the region thread.
- NOT shown: a container menu. The bot's right-click on a chest placed with `setblock` did not open it
  (`opened=0` in both runs; cause UNKNOWN — possibly island protection or the bot packet). The mechanism is
  menu-class independent (it moves whatever `containerMenu` is), but a real-client check with a chest and a mod
  terminal is still owed.
- `broadcastsDeferred=0` in A2: no extra `broadcastChanges()` was reached inside the routed tick in this run.
  (`broadcastsOffMain` in B counts every `broadcastChanges()` on a marked thread, including the unit's own.)
- `[PLAYER-TICK-MENU-SPLIT SELF-TEST] PASS` on every start.
