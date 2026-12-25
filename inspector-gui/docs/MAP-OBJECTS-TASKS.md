# Load map, world objects, task manager (INS-024 / 025 / 034, SDK 0.4.0)

The terrain itself is NOT part of the SDK: draw it from what the client has (or a map-mod adapter) and overlay
`MapPage` cells. The requests and models are the same for both providers. The DemoProvider serves everything below; a real
server (Core with the sections `core.map` and `core.object`) serves what the Core measures. The rest is UNAVAILABLE with a
reason, or an unknown `Measure`, never 0. The last chapter lists the differences.

## Coordinates (`world.MapCoordinates`) — floor division everywhere
```
chunk = floorDiv(block, 16)          block -1 → chunk -1;  block -16 → chunk -1;  block -17 → chunk -2;  block 16 → chunk 1
cell  = floorDiv(chunk, 2^zoom)      zoom 0 = 1 chunk/cell; zoom 3 = 8×8 chunks/cell; chunk -1 → cell -1 at any zoom
cell covers chunks [cell·2^zoom, cell·2^zoom + 2^zoom − 1]
pixel = (block − originBlock) · pixelsPerBlock;   block under pixel = floor(originBlock + pixel / pixelsPerBlock)
```
A point exactly on a chunk border belongs to the chunk on its positive side. Each dimension has its own coordinates;
the SDK never applies the Nether 1:8 scale. Test set: `testdata/map-testset.json` (points incl. negatives and borders
in two dimensions, expected chunk/cell for zoom 0..3, plus demo layer values of a fixed area).

## Map requests
`MapQuery{dimension, visible block area, zoom 0..6, layer, intervalSeconds, sinceRevision (-1 = full), cursor,
maxCells ≤ 4096}` → `MapPage{revision, delta, unit, precision, attribution, cells, regions, removedRegions, nextCursor,
complete}`. Guidance: answer mouse-over from your cached pages (no request per mouse move); request a new page only
when the view/zoom/layer/interval changes and cancel the previous future; use `sinceRevision` for deltas.
- `MapCell`: cell x/z, zoom, chunks, loaded chunks, status LOADED/PARTLY_LOADED/NOT_LOADED/HIDDEN/UNKNOWN, region id
  (or MIXED), layer value (`Measure`, unknown when not measured), machines, entities, up to 3 object refs.
- `RegionOutline`: current chunk bounds, local TPS, MSPT, p95, queue, lag, `unattributedMs` (work that cannot be tied
  to a chunk — never spread over chunks), top groups (with permission).
- Layers: CPU_TIME vs DURATION (wall time incl. waiting) are separate; MACHINES, ENTITIES, FORCED, BLOCK_UPDATES,
  REDSTONE, GROUPS, CROSS_REGION_DEPS, LOAD_STATUS. Unit on every page.
- Rules: map requests never load or generate chunks (NOT_LOADED instead); players see only their allowed area
  (HIDDEN = no terrain hint, no values, no objects; no region outlines); a split/merge bumps the revision and lists the
  old region id in `removedRegions`. Too large area for a zoom → INVALID_ARGUMENT (raise the zoom).
- Demo: overworld hot spot around chunks 40..44 × −4..0 (region 7); `controls().splitRegion(true)` splits region 7 into 7 + 16.

## World objects (highlight)
`world().object(ref, maxBlocks)` / `objectsAt(dim,x,y,z)` → `WorldObject`: dimension, block positions (≤ maxBlocks,
`truncated` + `totalBlocks`), bounding boxes, machine/network/group/region ids, state (RUNNING, WAITING, SLEEP,
QUARANTINE, IDLE, UNKNOWN), measured time + interval, mode, domain, pool, **resourceOwner** (who owns the work),
**currentExecutor** (who runs it now; null when sleeping/waiting/quarantined), **lastFinishedRun** (executor, tick,
time, duration), waiting since, **distribution** (per-executor share for parallel work), **migrations** (tick, from,
to, reason), last observed tick and time. Never pinned to one fictitious thread. Pulse/transparency are computed by
the GUI locally (no packet per frame).
Demo objects: `minecraft:overworld@100,64,-330` (migrates region-7 ↔ region-8), `net:ae2:alpha` / `group:12`
(parallel network on 3 executors, 40 blocks), `minecraft:overworld@110,64,-332` (SLEEP),
`minecraft:overworld@-200,40,50` (QUARANTINE). Jump chain: map cell `objects` → machine → `groupId`/`networkId` →
`tasks().tasks(new TaskQuery(View.NETWORKS, "alpha", …))` → executor ids.

## Task manager (INS-034)
`tasks().executors()` → `ExecutorInfo{ref(id,name,pool), kind MAIN/REGION/POOL_WORKER/WORLDGEN/IO/DOMAIN, state,
idleReason ("UNKNOWN" when unknown), busy share, CPU ms/s (unknown if the JVM has no thread CPU time), queue depth,
current task}`. `tasks().tasks(TaskQuery{view TASKS/EXECUTORS/REGIONS/GROUPS/NETWORKS, filter, sort, page})` →
`TaskInfo{id, type, owner, executor, state, queued, duration, cpu, waitingOn, dependencies, progress, cancellable}`.
View only: `cancellable` is false for every task.
Rights: VIEW_EXECUTORS (administrator).

## What a real server answers
### Map
| layer | real server | who |
|---|---|---|
| DURATION | wall time of machine and entity ticks per chunk, ms per 50 ms tick, all threads; estimate, about ±15 % | staff; players: own machines on region threads only |
| MACHINES | block entities in loaded chunks, exact (containers and decorative ones included) | staff; players: own chunks |
| LOAD_STATUS | loaded chunks of a cell | staff; players: own chunks |
| ENTITIES | entities by position, exact; unknown when there are more than the time budget allows. Players are left out without VIEW_PLAYER_POSITIONS | staff |
| FORCED | 1 = forced by `/forceload` or by a mod through Forge | staff |
| GROUPS | applied MAIN-DEPS groups touching the cell; UNAVAILABLE when they are not applied | VIEW_ALL_MACHINES |
| CPU_TIME, BLOCK_UPDATES, REDSTONE, CROSS_REGION_DEPS | UNAVAILABLE: the Core does not measure them per chunk | — |

- `intervalSeconds` is the server's real window (about 1 to 2 s). It cannot be chosen; `attribution` says so.
- A chunk whose cost is below about 0.05 ms has an unknown load, not 0.
- A page can be shorter than `maxCells`: the server stops at its time budget (2 ms of a tick). Follow `nextCursor` until it
  is null. Region outlines and top groups come with the first page only.
- `sinceRevision` works for the last maps this client received. After a permission change, a reconnect or a longer pause
  you get a full page (`delta` = false): replace, do not merge.
- With `subscribeMap` the server sends changes about every 2 s. Pages of a subscription are complete, unless the area needs
  more than one page: then the subscription covers the first page, and you request the others. An update can also end earlier than the one before
  (a busy tick): keep the cells it does not contain.
- Players need an ownership provider on the server (otherwise the error `ownership_unknown`). They see only chunks in their
  own dimension and view distance that belong to them completely, with every machine in them. Everything else is HIDDEN; the
  answer does not say whether something is there.

### World objects
MACHINE, GROUP and REGION are served, `objectsAt` too. NETWORK is UNAVAILABLE: the Core has no register of mod networks.
A machine has its position, type, region, mode (REGION, MAIN, PARALLEL, QUARANTINE), resource owner and group. Unknown, and
said so: the time of one machine, `currentExecutor`, `lastFinishedRun`, `migrations`, `distribution`, sleep. `pool` names
the thread the machine is assigned to; that does not mean it is running now. Players get position, type and quarantine of
their own machines nearby. An object that is missing, not loaded or not visible gives the same NOT_FOUND.

### Tasks
Tasks are joined by the SDK from data the server already sends: the main tick, one round per region, one per execution
domain, one per applied group. `queued` is unknown (the Core knows how many entries wait, not for how long), and a group has
no executor (the Core does not record which worker ran it). View NETWORKS is UNAVAILABLE. View GROUPS needs MAIN-DEPS.
