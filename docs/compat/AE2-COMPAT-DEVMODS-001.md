# AE2-COMPAT-DEVMODS-001 — dev-island builds of aeinfinity and ae2_ftbquest_detector (2026-12-01)

Status: **AUDIT + CLONE VERIFICATION (engineering)**. Addon 0.9.12. Not deployed anywhere. **Do not ship to the islands
as-is**: see "Consequence" below.

Same criterion as ALLOWLIST-002: BYTECODE-SCREEN-1 (`tools/screen.py`, depth-1 screen of the add/remove-path methods
`IGridServiceProvider.addNode/removeNode`, `ICraftingProvider.getAvailablePatterns/getPatternPriority/getEmitableItems`
for world, capability, blocking or topology calls), plus a full decompiled diff (ForgeFlower 2.0.629) against the
previously audited builds (`aeinfinity-0.7.0` `dfd0dbfd…`, `ae2_ftbquest_detector-1.1-SNAPSHOT` `513d5be9…`, taken from
`/root/airis-2026-10-25/server/mods`). Evidence: `/root/island-clone/out/audit-dev-mods/`.

| build (sha256) | classes | BYTECODE-SCREEN-1 | diff vs audited build | verdict |
|---|---|---|---|---|
| aeinfinity 0.9.9 (`a02319c7…`) | `{AutoRecipe,ExtremeAuto,Fusion,Seed,Singularity}AssemblerBlockEntity` (ICraftingProvider) | all CLEAN (patterns/priority return fields; `getEmitableItems` not declared) — identical to 0.7.0 | Extreme/Fusion/Seed bytecode identical; Singularity adds `usesCostMultiplier()`. Base: (1) `pushPattern` now extracts 200 AE from the grid `IEnergyService` (SIMULATE then MODULATE) — runs in the Crafting phase, same nesting as AE2 `CraftingCpuLogic`'s own extraction; (2) BE ticker `tickServer`: `setBlock` of its own `ACTIVE` state (flag 3, only on change) + delivery of buffered outputs via `NetworkStorage.insert` (0.7.0 did insert + energy extract in the same ticker); (3) new helpers `PendingCraftOutputs` (per-BE map, NBT-saved), `Ae2PatternFactory` (`PatternDetailsHelper` via reflection, `Level` only for decode; static `warned` log flag). No threads/executors, no capability or neighbour access, no mixins | **(a)** same tiers as 0.7.0 |
| ae2_ftbquest_detector 1.1-nestworld.1 (`d3d4dd2c…`) | `DetectorBlockEntity` (IGridServiceProvider) | no IGridServiceProvider method declared (no add/remove, no phase hook, not registered as a grid service) — identical to 1.1-SNAPSHOT | FTB Teams → FTB Quests `IslandData` port; `SubmitHelper` extracts MODULATE (no SIMULATE) only from active nodes; new `IslandDataMixin` (markDirty → sets a boolean on detectors via the synchronized static list copy); `TeamDataMixin` removed; listener, `DetectorEntityList`, `FluidTaskMixin` unchanged; `tick()` has no ticker (dead) | **(a)** same tiers as 1.1-SNAPSHOT |

No other class of either mod implements an AE2 interface or is a grid participant (binary grep of `appeng/` references:
helpers, pattern details, menu, block only). Neither build has a block entity in the island world (region scan).

Pre-existing hazards (unchanged by these builds, outside the BYTECODE-SCREEN-1 scope, HYPOTHESIS until reproduced):
aeinfinity's ticker inserts into `NetworkStorage` from the BE's own thread, and the detector's `SubmitHelper` extracts
from any detector grid on the thread that runs FTB Quests `submitTask` (player thread). Neither is serialised by P(G)
when AE2 is not pinned (`ingressSerialized=false`).

## Registry / manifest
Descriptors `aeinfinity 0.9.9` (CUSTOM_MACHINES) and `ae2_ftbquest_detector 1.1-nestworld.1` (API_ONLY), manifest rows
5 + 1 (`BYTECODE-SCREEN-1+DIFF`); 0.7.0 / 1.1-SNAPSHOT rows kept. Note: machine / callback / storage / fallback
policies are display-only (no runtime branch); eligibility = no unknown or mismatched provider of the three manifest
interfaces. An unregistered ecosystem mod with no such class does not affect eligibility ("fallback KEEP_PINS" is a label).

## Clone verification (`/root/island-clone`, Core 47.4.569, addon 0.9.12 `13f65ed5…`)
- startup gate PASS, **manifest ELIGIBLE**, 0 `COMPAT_MANIFEST_*`, kernel **NORMAL**, unauditedPaths 0, **no self-pin**,
  `ae2Pinned=0`, grid ticks on `Server thread`.
- Formation-plane scenario (priority 10, 4× `setblock -26 103 118 cobblestone`): plane **REJECTED** every time,
  `FORMATION_PLANE_BLOCKED_CALLBACK_DEFERRED`, cobblestone went into the drive (284 → 287) — the known unpinned bug,
  now in NORMAL mode (`v12-unpinned-formation.txt`).
- Negative control: a repacked copy of aeinfinity 0.9.9 with one constant changed in
  `AutoRecipeAssemblerBlockEntity.class` (`50475014…`) → 5× `COMPAT_MANIFEST_VERSION_MISMATCH`, NOT ELIGIBLE, DEGRADED,
  21 session self-pins (`negctl/`).

## Consequence
On islands (no base pin of `ae2`) these entries make the manifest ELIGIBLE, which switches off the 0.9.11 self-pin and
runs the whole AE2 ecosystem off main: the formation-plane callback-deferral bug returns. Ship only together with an
island pin of the AE2 ecosystem (base/world pin) or a fix of the block-callback deferral — owner decision.
