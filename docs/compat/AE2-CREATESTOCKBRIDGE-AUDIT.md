# AE2-CREATESTOCKBRIDGE-AUDIT — Create Stock Bridge 0.2.0 (2026-12-06)

Jar `createstockbridge-1.20-0.2.0.jar`, sha256 `5eda896c93997d5920c8721f52c577c5195c25b0cb043840ed181dec2a4ecab7`
(Cube Warper 1.15 pack). Method: bytecode screen with `javap -p -c` of the four classes below (no decompiler);
level BYTECODE-SCREEN-1. Not a runtime test: no bridge exists in a test world yet.

## What it is
`com.tom.stockbridge.ae.AEStockBridgeBlockEntity` (extends `AbstractAEStockBridgeBlockEntity` → `AbstractStockBridgeBlockEntity`
→ Create `LinkWithBulbBlockEntity`): one block entity that is both a Create logistics link (frequency-linked network,
`BridgeBehaviour`) and an AE2 in-world grid node host. To AE2 it is an `IStorageProvider` (inner `BridgeStorage`: an
`MEStorage` view of the Create network's item summary) and an `ICraftingProvider` (virtual patterns = "request N of item
X from the Create network").

## Who calls what
| caller | thread today (pinned AE2 family, Create unpinned) | entry | touches |
|---|---|---|---|
| bridge BE tick | MAIN (namespace pinned by the addon) | `tick` → `fetchSummaryFromPackager` → `BridgeBehaviour.getItems` | Create `GlobalLogisticsManager` summary of the frequency network (reads packagers anywhere on that network) |
| AE2 grid (storage) | MAIN | `BridgeStorage.getAvailableStacks` / `extract` / `insert` | the cached `InventorySummary items`; `extract(MODULATE)` → `BridgeBehaviour.requestItem` (a Create package request) |
| AE2 crafting | MAIN | `getAvailablePatterns`, `pushPattern`, `isBusy`, `insertCraftedItems` | own `StockBridgeInventory`, `MultiCraftingTracker` |
| adjacent Create packager | REGION thread unless pinned | `preparePackages` / `processRequest` / `pull` | `IStorageService.getInventory()` + `StorageHelper.poweredExtraction` / `poweredInsert` on the AE2 grid |

## Hazards
1. CONFIRMED by bytecode: the adjacent packager (found by `getPackager0`, any of the six sides) calls `pull` /
   `processRequest`, which extract from / insert into the AE2 network. Unpinned, that runs on the packager's region thread
   while AE2 ticks on MAIN — the same class as AE2-NEIGHBOR-AFFINITY-001. **Mitigation in the addon:**
   `StockBridgeNeighborAffinityMixin` pins the six neighbours to MAIN while the bridge is loaded.
2. OPEN (not an AE2 question): the bridge reads the Create logistics network summary on MAIN while other links and
   packagers of that frequency network tick on their own region threads (Create's logistics is frequency-linked, not
   adjacency-linked). This is Create's own cross-region exposure on a region-threaded server and exists for every Create
   stock link / packager, with or without the bridge. Needs a Create audit (candidate: nestworld-compat-create).
3. Model A: the bridge must stay MAIN-serviced (never claimed by the grid worker) — not evaluated here; this pack runs
   AE2 without the grid worker.

## Registry decision
`createstockbridge 0.2.0` registered as CUSTOM_MACHINES / PARTIAL / MAIN_ONLY; manifest rows for both classes ×
(IStorageProvider, ICraftingProvider). Effect: the compatibility manifest of this pack becomes ELIGIBLE; AE2 stays on the
main thread (self-pin, "parallel AE2 mode not enabled").
