# AE2-TEARDOWN-OVERRIDE-001 — cluster teardown bypassed a crafting core's own breakCluster (addon 0.9.14)

Status: FIXED in nestworld-compat-ae2 0.9.14 (not deployed; live still runs 0.9.7). Evidence: `/root/mm-stop-test/out/`.

## Incident (live, 2026-11-30)
The owner's server ran a large AE2 crafting job in molecularmanipulator's Omni computation controller
(`OmniComputationCoreBlockEntity extends appeng.blockentity.crafting.CraftingBlockEntity`, javd:void 49,147,9).
During the 18:51 and 19:57 server stops, the CPU inventory was dropped at the controller. The 19:57 stop dropped
136,835 item entities holding 2,349,964 items, all Age 0, written to `entities/c.3.0.mcc`. On the next join
`ItemEntity.mergeWithNeighbours` hung the server and the watchdog killed it, twice.
The controller NBT saved in the same stop still held the job and the full inventory (49,839,503 items), so this was a
**dupe**. All 284 dropped types are also in the NBT inventory, 256 of them with exactly the same amount
(`world-before-552.tgz`, checked offline).

## Mechanism (CONFIRMED, call chain captured with a stack-trace agent at the stop)
1. `MinecraftServer.stopServer` runs the vanilla unload loop (`removeTicketsOnClosing` + `chunkSource.tick`).
2. `ChunkMap.scheduleUnload` saves the chunk first (ChunkMap.java:1069). The BE NBT is written with the job and
   inventory at this point. Then it calls `ServerLevel.unload` (:1072) → `LevelChunk.clearAllBlockEntities` (:596) →
   `OmniComputationCoreBlockEntity.onChunkUnloaded` (:250) → `retireStoredCpus(true)`.
3. `retireStoredCpus(true)` snapshots the CPUs, sets `retiringStoredCpus=true` and calls `cpu.destroy()` (:322).
4. `CraftingCPUCluster.destroy` (:126) → addon `ClusterTeardownCoordinator.member` → `CraftingBlockEntity.updateStatus`
   (:120) → `cluster.breakCluster()`.
5. The addon's `CraftingCPUClusterD4aMixin.nw$breakCluster` (0.9.13 :25-34) → `ClusterTeardownCoordinator.request` →
   `MbLane.teardown` → `ClusterTeardownPorts.craftingBreakCluster`.
6. The port is a copy of AE2's breakCluster body: `cancelJob`, drop each key (capped at about 1001 stacks:
   "Tried dropping an excessive amount of items"), `inv.clear`, `destroy`.

Stock `CraftingCPUCluster.breakCluster` is `getCore().breakCluster()`, a **virtual** call. The port never made it, so
the mod's override `OmniComputationCoreBlockEntity.breakCluster()` (a no-op while `retiringStoredCpus` is set) was
bypassed.

Stock AE2 never drops a crafting CPU inventory because of a chunk unload. Checked in the decompiled 15.4.11 code:
- `CraftingBlockEntity` overrides neither `onChunkUnloaded` nor `setRemoved`.
- `AENetworkBlockEntity.onChunkUnloaded` / `setRemoved` (AENetworkBlockEntity.java:48-51 / 76-79 decompiled) only
  destroy the grid node.
- `breakCluster` is reached only from three places, all with the world live:
  - `AbstractCraftingUnitBlock.onRemove` when the block changes (decompiled :59-66);
  - `CraftingBlockEntity.updateStatus` on re-formation or `destroy` (:95-97);
  - `MBCalculator.disconnect` when the structure is invalid (MBCalculator :87/91/113).

The only unload path into a teardown is a mod's own `onChunkUnloaded`, and there stock dispatches virtually to the
mod's override. So reproducing stock's decision exactly means honouring the override. No second mechanism was added.

## Variants (test copy of the live world, stop with job present and chunk loaded)
| variant | ground items at 49,147,9 | controller NBT after stop | stop |
|---|---|---|---|
| Core 559 + addon 0.9.7, RCON stop (auto-spark on) | 137,008 entities / 2,353,147 items | job + 49,839,503 items → dupe | 76.3 s |
| Core 559 + 0.9.7, SIGTERM | 136,915 / 2,353,147 | same | 31.1 s |
| Core 559 + 0.9.13 | 137,191 / 2,353,147 | same | 31.2 s |
| Core 559 + 0.9.7, `-Dnestworld.compatAe2.clusterTeardownOff=true` | 0 | same | 6.6 s |
| Core 559, no AE2 addon | 0 | same | 15.6 s (memory-limit event, timing suspect) |
| stock Forge 47.4.20, no nestworld jars | 0 | same | 5.6 s |

## Fix (0.9.14)
- `ClusterTeardownPorts`:
  - `overridesBreakCluster(core)`: `ClassValue` cache of `getMethod("breakCluster").getDeclaringClass() != CraftingBlockEntity.class`.
  - `craftingOverrideBreakCluster(core, cluster)` is the transition the coordinator runs for such cores. It runs
    `core.breakCluster()` virtually, in the claimed teardown and on the thread/domain the coordinator selected, with a
    thread-local marker for the cluster.
  - If the override declines (cluster not destroyed), the claim is released (`NwCluster.nw$releaseTeardown`), as stock
    leaves the cluster intact.
  - If the core already belongs to another cluster (re-formation), the old D4a captured-cluster port runs and
    `overrideStale` is counted.
- `CraftingCPUClusterD4aMixin.nw$breakCluster`: an overriding core goes through the override transition above.
- `CraftingTeardownD4aMixin.nw$breakCluster`: inside the override dispatch for the same (already claimed) cluster,
  `super.breakCluster()` runs the stock body (port) inline instead of filing a second request, which would have been a
  duplicate claim.
- Visibility:
  - One WARN per teardown that drops a CPU inventory:
    `[nestworld-compat-ae2] cluster teardown dropped N stacks / M items at <dim> <pos> (trigger=<block-removed|structure-invalid|chunk-unload|server-stop|unknown>, core=<class>)`.
    The trigger is diagnostics only. `chunk-unload` comes from a `LevelChunk.clearAllBlockEntities` scope in `LevelChunkMixin`.
  - New counters in `/nwcompatae2 status` `teardown{… honorOverrides overrideDispatched overrideNoop overrideStale dropTeardowns dropStacks dropItems dropOnUnloadOrStop …}`.
  - A netdiag verdict `CLUSTER_TEARDOWN_DROPPED_ON_UNLOAD`.
  - A DiagJournal event `CLUSTER_TEARDOWN_DROP` when the Core facade is present.
- Kill switch unchanged (`-Dnestworld.compatAe2.clusterTeardownOff`). Negative control:
  `-Dnestworld.compatAe2.teardownHonorOverrides=false` (default true) restores the 0.9.13 port-only behaviour.

Override scan of the owner's pack (top-level jars), covering subclasses of the D4a-ported hosts and clusters:

| AE2 class | subclasses in the pack | overrides |
|---|---|---|
| `CraftingBlockEntity` | `CraftingMonitorBlockEntity` (AE2) | none |
| | `OmniCraftingBlockEntity` (ae2omnicells) | none |
| | `OmniComputationCoreBlockEntity` (molecularmanipulator) | `breakCluster`, `updateSubType`, `onChunkUnloaded`, `setRemoved` |
| `CraftingCPUCluster`, `QuantumBridgeBlockEntity`, `QuantumCluster`, `SpatialPylonBlockEntity`, `SpatialPylonCluster` | none | — |

AdvancedAE uses its own cluster classes, which the addon does not wrap.

The only bypassed virtual call was `getCore().breakCluster()`. The port calls `updateSubType` virtually already, and the
QNB / pylon wrappers wrap the BE's own method, so overrides dispatch normally there.

## Tests (0.9.14, Core 559, javd:void from world-before-559.tgz with the pile removed; evidence `/root/mm-stop-test/out/f-*`)
- (a) Stop scenario as in the live incident (job present, chunk loaded, SIGTERM; `f-a3-0914-term-clean`):
  0 item entities, controller NBT unchanged (job + 49,839,503 items), stop 5.5 s.
  The probes show `Omni.breakCluster` reached through the override dispatch.
- (b) `teardownHonorOverrides=false` (`f-b-0914-honorOff-term`): pile back, 137,053 entities / 2,353,147 items, NBT
  unchanged (dupe). The WARN line reads `trigger=server-stop`. Stop 32.6 s.
- (c) Stock CPU removed during play (`ae2:1k_crafting_storage` placed with NBT `core:1b` and inventory 100 diamond +
  10 iron ingot, then `setblock … air`): 110 items in 3 entities, dropped once.
  - Identical with no AE2 addon and on stock Forge.
  - WARN `trigger=block-removed`; counters dropTeardowns=1, dropItems=110, captured=delivered=110.
- (c) Omni, removing structure casing 49,148,9 during play with the job present: no drop, job kept.
  Stock Forge 47.4.20 with the job present (`f-g-stockforge-omniremove`) gives exactly the same.
  Removing the controller with `setblock air`: no drop with 0.9.14 and no drop on stock Forge.
- (d) Chunk unload during play (`forceload remove`/`add`), 0.9.14:
  - No ground items. The override dispatch made no port call, so no `cancelJob`/`storeItems`.
  - After the reload the controller shows no job and no inventory in NBT. Stock Forge and Core without the addon show
    the same, so this is mod behaviour, identical across variants; its root cause is UNKNOWN.
  - Grid power and ME storage were not verified: netdiag needs a player.
- Timings after 20:35 were taken while the test group was cgroup-throttled (6 MB/s write). They are not comparable
  with the earlier runs: stock Forge took 144.5 s to stop in `f-g`. The pass/fail criteria (ground items, NBT, call
  chain) are unaffected.
- (e) Addon unit tests: 23/23 pass. "startup gate PASS". The status counters behaved as expected.
