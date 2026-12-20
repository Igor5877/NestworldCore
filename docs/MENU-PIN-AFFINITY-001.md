# MENU-PIN-AFFINITY-001 — a menu of a mod pinned to MAIN is never ticked on a region thread

Status: implemented on `core/menu-pin-affinity` (from `core/integration-1206`, Core 619). Not deployed.

## Incident (owner's island, Core 47.4.619, 2026-12-20)

`NestWorld-Region-0` spun for ~855 s CPU in `HashBiMap.seekByValue ← IncrementalUpdateHelper.getOrAssignSerial ←
MEStorageMenu.broadcastChanges ← ServerPlayer.nestworldTickContainerMenu ← ServerPlayer.tick ← Entity.rideTick ←
ServerLevel.tickPassenger ← ServerLevel.tickNonPassenger ← RegionThread.tickEntities` (thread dump
`/root/incoming/aris-2026-12-20/C-2000-threaddump.txt`).

The frames `Entity.rideTick ← ServerLevel.tickPassenger` show the player was a **passenger**: NestworldDimensionRegion
step 3b skips passengers ("ticked by their vehicle's region"), so the whole `ServerPlayer.tick()` — and the menu unit
in it — ran on the vehicle owner's region thread. PLAYER-TICK-MENU-SPLIT-001 only covers players routed by the #31.3
experiment (thread marker); a passenger never carries that marker, so the ME terminal menu was broadcast on the region
thread while MAIN (where the pinned mod lives, and where every container-click / mod-packet handler runs and calls
`broadcastChanges()` too) touched the same per-menu state. A single writer cannot create a cycle in a hash chain;
an endless `seekByValue` means two threads wrote the BiMap — consistent with region (tick) + MAIN (click/packet
handler) broadcasting the same menu.

Repeat at 20:25 (`D-2025-threaddump.txt`): **both** the Server thread and `NestWorld-Region-0` spun in
`HashBiMap.seekByValue` on the same helper — MAIN opening the menu (`WirelessTerminalItem.use → MenuOpener.open →
NetworkHooks.openScreen → PlayerContainerEvent.Open → FTBQuests containerOpened → addSlotListener → broadcastChanges`,
a use-item packet handled on MAIN) while the region thread ticked the same passenger's menu
(`nestworldTickContainerMenu ← ServerPlayer.tick ← Entity.rideTick`). The open path itself was already on MAIN; the
second writer was the passenger tick.

The earlier `ConcurrentModificationException` in `CraftingCPUMenu.advancedAE$create` (log
`aris-latest-0233.log`, 02:21–02:25) was thrown **on the Server thread** (direct MAIN player tick,
`NestworldDimensionRegion.tick:1300`); its concurrent writer is not identified (it may also be a single-thread
modification inside the mixin). This change does not claim to explain or fix it.

## Rule

When a player's tick runs off the main thread, the **menu unit** (`broadcastChanges` + `stillValid`/`closeContainer`,
`ServerPlayer.nestworldTickContainerMenu`) of a menu that is **pinned** runs on MAIN, once per server tick, in step 3b
(before the region round of that tick), and the call site in the off-main tick skips it.

A menu is pinned when any of its owners is pinned to MAIN by any origin (world, config, session — incl. session pins
requested by addons through `NestworldApi.pinModForSession`; `NestworldPins.isModPinnedAnyOrigin`):

1. the namespace of `BuiltInRegistries.MENU.getKey(menu.getType())`;
2. the mod that defines the menu class (most-derived class first; vanilla/Forge/Core classes have no owner) — a mod
   menu that reuses a vanilla `MenuType` is still the mod's;
3. the mods that define the menu's slot classes, the slots' containers and (Forge `SlotItemHandler`) item handlers —
   a vanilla menu (chest layout) over a pinned mod's inventory reads that mod's state.

Class → mod: the class's JPMS module (FML loads every mod file as a module) mapped to the first mod id of that mod file;
cached per class (`ClassValue`). `minecraft`/`forge` are never owners (unless explicitly pinned by namespace in rule 1).

A menu with a **null type** (other than the player's own `InventoryMenu`) or a type **not in the registry** has no
provable owner and is treated as pinned (counted as `?null-type` / `?unregistered-type`).

Not pinned (unchanged, stay where the player's tick runs): the vanilla `InventoryMenu`, vanilla menus over vanilla
containers, menus of mods that are not pinned. `pinModExceptions` (BE-type ids) and per-type BE pins do not apply to
menus (a menu type is not a block-entity type).

## Paths

| path | before | now |
|---|---|---|
| passenger player (vehicle owned by a region) — **the incident** | whole tick incl. menu unit on the region thread | pinned menu: unit on MAIN in 3b (`preRunPassengerOnMain`), skipped at the call site; unpinned: unchanged (region thread) |
| passenger whose vehicle ticks on MAIN (pinned vehicle type, 3c) | MAIN | MAIN; the 3b pre-run is not repeated (per-player tick stamp, `mainDuplicateSkips`) |
| #31.3 routed player, `playerTickMenuOnMain=true` (default) | every menu on MAIN (PLAYER-TICK-MENU-SPLIT-001) | unchanged |
| #31.3 routed player, `playerTickMenuOnMain=false` | every menu on the region thread | pinned menu on MAIN (pre-run + stamp), others unchanged |
| other `broadcastChanges()` of a pinned menu reached off MAIN (slot changes, advancement rewards, …) | caller's thread | queued, run by MAIN after the player round (`deferredBroadcasts`), ≤1 tick |
| container click / close / button / recipe / creative slot packets; mod packets (Forge `enqueueWork`) | MAIN (`PacketUtils.ensureRunningOnSameThread`) | unchanged — already MAIN |
| routed interactions (#31.4 experiments: block use, item use, item-on-block, entity interact) — can open a menu or close the open one | region thread | kept on MAIN (dispatcher falls back to its normal MAIN path) when the open menu, the item's mod, the block's mod, the block entity type/position or the entity type is pinned (`interactionsKeptOnMain`) |
| attack, use-control (release/stop using) | region thread (experiment) | unchanged (do not open/close menus) |

### Open / tick / click / close of a pinned menu: all on the Server thread

- open: `openMenu`/`NetworkHooks.openScreen` (Open event, `initMenu`, `addSlotListener` → `broadcastChanges`) runs on
  the thread of its caller: packet handlers (use-item, use-item-on-block, entity interact, click) are MAIN; the only
  callers on a region thread are the opt-in #31.4 experiments, which now keep the call on MAIN when the item / block /
  BE / entity / open menu is pinned (an item of a NOT pinned mod that opens a pinned mod's menu from a routed use-item
  is not caught — the menu would be opened on the region thread; then every later tick/click/close is MAIN);
- tick: as above (pre-run on MAIN, skipped off MAIN);
- click / button / close packets and mod packets: MAIN;
- close by `stillValid` = part of the unit (MAIN for pinned menus).

**Decided instance.** Off MAIN, the call site decides on one read of `containerMenu`. The vanilla unit re-reads the
field; if MAIN opened a pinned menu between the two reads (exactly the 20:25 race), the region thread would broadcast
it. So off MAIN the vanilla call is always skipped: a pinned menu is left to MAIN, an unpinned one is run by Core on the
captured instance (`runUnitOnDecidedMenu`: same `broadcastChanges` + `stillValid`/`closeContainer`; the close part only
while that instance is still the open menu — otherwise MAIN's open path already closed it).

### Order and identity

- The pre-run is in step 3b, i.e. before the region round of the same server tick — the same position relative to the
  rest of the player's tick as PLAYER-TICK-MENU-SPLIT-001 (menu unit first, then the rest of `ServerPlayer.tick`).
  For a free-running region the passenger's tick is not aligned with MAIN's tick at all; MAIN still runs exactly one
  unit per server tick.
- Not run when vanilla would not tick the passenger this tick: player removed, player not in this level, root vehicle
  removed or its position not entity-ticking.
- A menu that becomes pinned / is opened after 3b and is reached on a region thread in the same tick is skipped there
  and run by MAIN at the next 3b (≤1 tick). A menu whose unit MAIN ran this tick is not run again anywhere this tick.
- Same concurrency note as PLAYER-TICK-MENU-SPLIT-001: with a free-running region the passenger's previous tick may
  still be running when MAIN runs the unit; MAIN already touches the player concurrently then (`doTick` on the
  connection tick) — existing hazard class, not new.

### Limitation

A mod override of `broadcastChanges()` reached off MAIN outside the per-tick unit runs its own body before `super`
on the calling thread (only the `super` part is queued) — same limitation as PLAYER-TICK-MENU-SPLIT-001.
A storage-change listener of a pinned mod fired from a region thread (another mod's machine inserting into the pinned
mod's storage via a capability) is not covered here (that is the capability-reach problem, not the menu tick).

## Switches and counters

- `-Dnestworld.menuPinAffinity=false` — kill switch (previous behaviour). Counters still record pinned menu units
  that ran off MAIN (`pinnedMenuUnitsOffMain`) — negative control.
- `/nestworld menuaffinity` (also appended to `/nestworld playertickexperiment status`): menu units run on MAIN by
  owner namespace, region-thread skips, pinned units off MAIN (must be 0 when on), unpinned units off MAIN by class,
  deferred broadcasts, interactions kept on MAIN, last thread names.
- `/nestworld status`: one line "Pinned menus" once anything was routed (or with the kill switch off).
- Self-test (`-Dnestworld.autoPinTest=true` or `-Dnestworld.menuDeferralTest=true`):
  `[MENU-PIN-AFFINITY SELF-TEST] PASS` — null-type and unregistered-type menus are conservative, Core classes have no
  mod owner.

## Results

See the summary appended below.

## Results summary (2026-12-20, /root/island-clone, island flags: seven player*RegionExecution=true, free-running)

Harness (TEST-ONLY, removed after): 7 protocol bots (`-Dnestworld.bypassForgeHandshake=true`), a KubeJS rig that builds an
ad-hoc AE2 network (drive + 256k cells + creative cell + ME terminal part + wireless access point), seats bots in
minecarts (passengers → ticked by the cart's region thread), opens real menus through `MenuOpener.open` (MAIN), churns
20 item keys/tick into the network on MAIN, calls `broadcastChanges()` of every open AE2 menu on MAIN each tick (what a
click / mod packet does), re-opens mA's terminal every 10 ticks on MAIN (openScreen → Open event → addSlotListener).
Two bots hold a linked wireless terminal and send real `use_item` packets every 1.5 s (mW2 is opted into the #31.4
use-item experiment). Thread attribution = JFR `jdk.ExecutionSample` stacks over 240 s (`jfr-menu-threads.txt`)
plus Core counters. Evidence: `/root/island-clone/out/menu-affinity-2026-12-20/<run>/`.

| run | Core | AE2 menu broadcast samples (Server / region) | open path + wireless use samples (Server / region) | AE2 "Failed to send incremental inventory update" (CME) | counters |
|---|---|---|---|---|---|
| N1b | 619 | ME 695/24, CraftingStatus 1/2 | — (scenario added later) | 3 (Server thread) | n/a |
| N2 | 619 | ME 576/9 | open 11/6, use 5/8 | 6 (4 on region thread) | n/a |
| F1 | 621 | ME 554/0, CraftingStatus 2/0 | open 21/0, use 16/0 | 0 | unitsOnMain ae2=1402, regionSkips 1419, pinnedOffMain 0, unpinned off main Inventory 6247 / Chest 602, interactionsKeptOnMain useItem ae2=98 |
| K1 | 621 kill switch | ME 587/20, CraftingStatus 0/2 | open 12/7, use 4/9 | 4 (1 on region thread) | pinnedOffMain ae2=1325 |

Mean MSPT over the 8 samples: N1b 3.70, N2 3.70, F1 3.10, K1 2.96 ms (20 TPS in all). No crash, no watchdog.
The endless `HashBiMap.seekByValue` loop was not reproduced in the bounded runs; the same two-writer race showed as
AE2-caught CMEs in `MEInventoryUpdatePacket.addChanges` on 619 and with the kill switch, 0 with the fix.
