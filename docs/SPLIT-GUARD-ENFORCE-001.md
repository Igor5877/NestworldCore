# SPLIT-GUARD-ENFORCE-001 — ghost-cost budget per region border

Branch `core/ghostzones-cost` (local, not pushed). Commit 56b299ab1. Builds 47.4.572+ verified at bytecode level on
`/root/pi-smoke`. Evidence: `/root/perf1b-rig/ghostzones/runs/sg-*`, table `/root/perf1b-rig/ghostzones/sg-table.txt`.

## Problem

`BoundaryManager.syncGhostZones()` saves (`saveWithFullMetadata`) every block entity within `GHOST_DEPTH = 2` chunks
of every region border, on MAIN, every tick. The cost depends on WHERE the borders are, not on how many there are
(GHOSTZONES-COST-001):

| layout on pi-smoke (base = 6 727 BEs in chunks x −3..4, z −2..3) | ghost cost |
|---|---|
| 1 region | 0.14 ms |
| 2 regions, line X = 3\|4 at the base edge | 6.6 ms (1 284 BEs) |
| saved 14-region layout with lines through the base | 78–100 ms (6 418 BEs), TPS ≈ 7.6 |
| 9–14 regions, every line ≥ 3 chunks from the base | 0.2 ms NBT (+ lock waits) |

## What the guard does (only WHERE borders are)

Flag `-Dnestworld.splitGuardEnforce=true`, default **off**. With it off nothing changes. With it on, the existing
Stage 2/3 enforce mode (`-Dnestworld.splitGuard=enforce`: guard picks the split line, regret merge, bad-line
memory) is active, plus:

1. **Split eligibility.** For each candidate line (both axes) the scorer already computes
   `G = Σ over block entities in the strip [cut − GHOST_DEPTH, cut + 1 + GHOST_DEPTH] of typeSaveUs(type)`,
   where `typeSaveUs` is the measured EWMA of `saveWithFullMetadata` per block-entity type (8 µs default before any
   measurement). The strip is exactly the two bands `syncGhostZones` would serialise for that line. A line with
   `G > budget` (`-Dnestworld.splitGuardBudgetMs`, default 2.0 ms) is not eligible, nor is a line under a budget
   veto (point 2). Among eligible lines the guard keeps the existing rule: highest `net = gain − G − M` above the
   margin. `net` already subtracts `G`, so a cheaper line wins whenever the load split is comparable. No eligible
   line means no split; the INFO line names the cheapest rejected line and its `G` (at most once a minute per region).
2. **Existing borders.**
   - The actual save time of every border-band block entity is attributed to its owner's nearest edge (per owner
     and side EWMA, α = 0.05). A side whose owner's lock was missed keeps its estimate.
   - The cost of one BSP border = the sum of all leaf edges lying on it.
   - A border whose actual cost stays above `budget × 2.0` (`-Dnestworld.splitGuardBorderHysteresis`) for 30 s
     (`…BorderWindowSeconds`) and is at least 30 s old (`…BorderDwellSeconds`, also the minimum gap after the
     previous collapse) is **collapsed**: one sibling merge per main tick through `RegionSplitManager.doMerge`
     (the existing merge path) until that BSP branch is a single leaf.
   - The line is then **budget-vetoed** until its predicted `G` drops below budget.
   - The worst border goes first, one border at a time.
   - BSP property: a border can only disappear by merging its whole subtree.
3. **Saved layouts.** The same evaluation runs from boot, so a saved layout with a line through a base is collapsed
   within about a minute (30 s window plus dwell).
4. **Telemetry.**
   - `/nestworld ghostzones` shows the budget, per-border actual cost, vetoes and the counters (collapses, merges,
     merge failures, give-ups, budget-rejected lines, vetoes released).
   - Each decision logs one INFO line: `SPLIT_GUARD_BORDER_COLLAPSE / _COLLAPSED / _GAVE_UP`,
     `SPLIT_GUARD_BUDGET_VETO_RELEASED`, and `SPLIT_GUARD_ENFORCE … VETO (… cheapest over-budget line …)`.
5. **Unchanged.** What ghost zones publish, when they publish it, and `GHOST_DEPTH` are untouched. Sync work is
   never skipped; only the region topology changes.

### Default budget 2.0 ms per border

- On this world, lines at least 3 chunks from the dense area cost 0–0.4 ms.
- Lines at the edge of the dense area cost 6.6–14 ms, and lines through it 11–57 ms (actual, measured).
- 2 ms sits between those two groups.
- Collapse requires 2 × budget (4 ms), so a border near the threshold cannot flap.

## Results (pi-smoke, 348 mods, 0 players, 8 CPUs, other test servers on the host)

| scenario | ghostZones phase (settled, last 6 min) | MSPT avg (run) | TPS | regions (start → end) | guard events |
|---|---|---|---|---|---|
| A-off: saved 14-region layout, guard off (negative control) | 82.5 ms | 131 | 7.7 | 14 → 14 | — |
| A-on: same layout, guard on, autoSplit=false | **0.97 ms** | 36–38 (settled) | 20 | 13 → **1** | 3 collapses (X=0\|1 at +45 s, Z=−1\|0 +76 s, root X=3\|4 +108 s), 13 merges |
| B-off: single region, autoSplit=true, guard off | 23.3 ms | 65 | 15 | 1 → 6 | first split at X=2\|3, through the base (predicted G = 26 ms) |
| B-on: single region, autoSplit=true, guard on | **3.0 ms** (sync 2.3 ms, 2.1 ms of it lock waits) | 43–55 | 19.6 | 1 → **7** | 7 splits, all lines outside the base (X=7, −101, 100, Z=0, X=−102); the base region `[−100..7]` vetoed (cheapest X=2, G 26 ms) |
| C: soak 47 min, saved 14-region layout, autoSplit=true, guard on | 2.0 ms (last 6 min) | 45 (run), 25–28 last 15 min | 19.0 (run) | 14 → 7 | 3 collapses in min 1–2, 8 applied splits in min 1–5; then 1 split + 1 auto-merge at 15 min, 28 min and 41 min |

Notes:

- **A-on parallelism.** The saved tree's root line runs along the base edge (X = 3\|4), so collapsing it leaves
  ONE region. With autoSplit=false (A) it stays one region at 41 ms region tick (free-running).
- **C parallelism.** With autoSplit=true the guard re-splits along budget-eligible lines: 7 regions, worst 15 ms,
  base region `[−100..7]` kept whole.
- **No watchdog in any run, no exceptions; ERRORs are the pre-existing FTB quest config errors.**
- **Periodic main-thread stalls (5–15 s) are pre-existing.** The A-off control shows stalls of 6.4 s and 53.9 s.
  `CpuPlanner` reports CRITICAL (29 effective cores demanded vs 6.4 available on taskset 8-15). This is
  CORRELATED with the shared, oversubscribed host and not attributed to the guard. UNKNOWN root cause; it also
  explains the single-minute MSPT spikes in the tables.
- The A-off flag-off run repeats the pre-change control's decision classes exactly: no split, no merge,
  `AUTO_SPLIT_SUPPRESSED` only, and no `SPLIT_GUARD_ENFORCE` / `BORDER` lines.

## Stall attribution (lead request 2026-12-01)

Method: `/root/perf1b-rig/ghostzones/tools/stallattr.py`; output `/root/perf1b-rig/ghostzones/stall-attribution.txt`.

- **"Can't keep up" is not a stall count.** Vanilla prints the CUMULATIVE lag at most every 15 s. For example,
  sg-C-soak 14:07:00 reported "39 799 ms behind": that is the boot plus the first minutes at 7 TPS, not one stall.
- **Stalls are therefore taken as overworld ticks ≥ 250 ms.** They come from `spark-spikes.txt`, which carries the
  per-phase breakdown. The overworld spike lines do not reach latest.log.

| run | ticks ≥ 250 ms | within ±2 s of a split / merge / collapse | expected by chance (4 s × events / duration) | dominant phase |
|---|---|---|---|---|
| sg-A-off (guard off) | 42 | 0 | 0 | ghostZones 31, pinnedEntities 7 |
| sg-A-on | 42 | 0 | ~0.3 | pinnedEntities 38 |
| sg-B-off (guard off) | 27 | 1 | ~0.2 | pinnedEntities 24 |
| sg-B-on | 30 | 0 | ~0.2 | pinnedEntities 28 |
| sg-C-soak | 103 | 5 | ~4.8 | pinnedEntities 94, splitMerge 4 |
| hyst2-orig (581, merge hold) | 57 | 2 | ~1.7 | pinnedEntities 50 |
| int-off-1..3 (no guard, no layout events) | 38 / 58 / 41 | 0 | 0 | ghostZones and pinnedEntities |

- **Layout changes do not explain the stalls.** The number of stalls next to a split, merge or collapse equals
  chance. CONFIRMED for these runs.
- **The split or merge operation itself** costs 0–6 ms in the splitMerge phase (spike breakdowns at every applied
  split and merge in sg-C-soak and hyst-orig).
- **Guard decision path (fixed):** 4 ticks of 0.3–1.0 s in sg-C-soak were dominated by splitMerge. Each sat exactly
  between `SPLIT_GUARD_SHADOW` and `SPLIT_GUARD_ENFORCE` for a hot region whose split was being evaluated. In that
  gap the enforce path ran the pre-existing `loadAwareCut` a second time. Since 581 the enforce path reuses the
  shadow's result (same tick, same inputs), so one scorer pass per evaluation. It is still UNKNOWN why one
  `loadAwareCut` occasionally takes about 1 s.
- **Multi-second stalls are whole-JVM freezes**, from JFR `pinned-stall2.jfr` during int-soak:
  - Between 16:30:29.720 and 16:30:32.194 not a single thread was sampled, including JFR's own periodic `jdk.CPULoad`.
  - No GC pause above 126 ms, no long safepoint, no long park on the server thread.
  - Host CPU was 13–17 % (`machineTotal`); no swap was in use.
  - The freezes land mostly in the pinnedEntities phase: Botanical Extra Machinery mana-spark entities, pinned to
    MAIN, logging at debug level through the `logfilter` mod's regex filter. Freezes also hit vanilla, ghostZones
    and other phases (int-soak 17:08: 8 s each in three different phases).
  - STRONGLY INDICATED: they come from outside Core logic. Cause UNKNOWN; OS scheduling or the logging path is a
    HYPOTHESIS. They occur with every flag combination, including the controls.

## Flapping and the merge hold

- **Cycle in sg-C-soak** (minutes 15, 28, 41):
  - A region with about 180 entities (35 ms) is split (avg-threshold or p95-tail) into children of about 3.6 and
    7.6 ms.
  - The existing auto-merge rule (`costMs < 10 ms` and `active > SPLIT_TARGET_PARALLELISM`, which is 7 on the
    8-CPU taskset) merges them back after 25–27 s.
  - The merged region is at 35 ms again, and the next split follows 12–13 min later.
  - Pre-existing heuristic, not the guard. It triggers because target parallelism is 7 on 8 CPUs; on a 36-CPU host
    the target is 35.
- **Cost of one cycle:** 0–6 ms in the splitMerge phase. There is no measurable stall from the split or merge itself.
- **Fix** (`-Dnestworld.splitGuardEnforce=true` only; 578 / 580):
  - Children of an automatic split whose parent cost more than the merge threshold are not auto-merged back while
    together they still cost ≥ the merge threshold (`SPLIT_GUARD_MERGE_HOLD`).
  - Border collapses do not use this path.
- **Evidence:**
  - hyst-orig (578, rule only for parents > 25 ms): a p95-tail split of a 19.3 ms parent still cycled (18:08:41
    split, 18:09:07 merge, re-split at 18:15:25).
  - hyst2-orig (580/581, parent > 10 ms): the hold fired, and there were 7 regions from minute 5 to 25 with no split
    or merge after minute 4. STRONGLY INDICATED (one 25-min run).

## Quiet-host confirmation (QUIET window 19:17–19:59, no other test JVM, load1 6–14, pi-smoke on CPUs 8-23, build 581)

| run (single-region world, 15 min after Done) | MSPT avg | p95 (1 min) | TPS | ghost phase | ticks ≥ 250 ms (max) | largest cumulative lag | layout |
|---|---|---|---|---|---|---|---|
| quiet-1: autoSplit off (= the owner's server today) | 41.6 | 64 | 19.2 | 0.7 ms | 23 (1.9 s), all pinnedEntities | 8.2 s | 1 region |
| quiet-2: autoSplit on + splitGuardEnforce | 40.2 | 70 | 19.4 | 3.3 ms (2.6 ms lock waits) | 27 (3.75 s), all pinnedEntities, none within ±2 s of a layout change | 9.5 s | 4 → 6 regions in 2 min (6 splits, 1 merge), then 1 split at minute 10; base never cut |

**Answer to "does (ii) have stalls that (i) does not?"**
- No layout-change-related stalls are visible: 0 of 27 long ticks were near a split or merge.
- The same pinned-phase freezes occur with one region and auto-split off.
- (ii) had 27 vs 23 long ticks and a larger maximum (3.75 vs 1.93 s). With n = 1 run each that difference is UNKNOWN,
  not shown.
- The one early merge (19:45:03) was of children of a freshly created region whose recorded parent cost was below
  10 ms, so the merge hold did not apply. That gave one split/merge/split within the first two minutes after start.

## Relation to the 2026-11-09 live incident (memory live-watchdog-x23-split-2026-11-09)

- Live: auto-split X=2\|3 through the base, ~3 300 block entities serialised, 21–30 ms per tick, 5 watchdog
  hangs (single tick > 60 s).
- Here, on the live world copy, auto-split without the guard chose exactly X=2\|3 as its first line (B-off),
  predicted G 26 ms, measured ghost phase 23 ms per tick. With the guard it vetoes that line (B-on, C).
- CORRELATED: the measured border cost reproduces the live per-tick cost.
- HYPOTHESIS: the watchdog hangs themselves needed an extra factor (GC / allocation spikes were suspected; the stalls
  seen here are 5–54 s with and without the guard). Not reproduced here.

## Flags

| flag | default | meaning |
|---|---|---|
| `nestworld.splitGuardEnforce` | false | enable everything above (implies Stage 2/3 enforce) |
| `nestworld.splitGuardBudgetMs` | 2.0 | predicted ghost cost allowed per border |
| `nestworld.splitGuardBorderHysteresis` | 2.0 | collapse when actual > budget × this |
| `nestworld.splitGuardBorderWindowSeconds` | 30 | sustained window |
| `nestworld.splitGuardBorderDwellSeconds` | 30 | minimum border age / gap between collapses |
| existing: `nestworld.splitGuardMarginMs` 3.0, `…RegretMs` 3.0, `…BadLineMinutes` 30, `nestworld.autoSplit` | | unchanged |
