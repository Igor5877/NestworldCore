# GHOSTZONES-INTEREST-001: interest-set ghost-zone sync

Branch `core/ghostzones-cost` (local). Commits 944156bdf, 02fcba522, the seeding/slab commit, and the idle-owner
lock-skip commit (build 47.4.577; 578 adds only the split-guard merge hysteresis). Evidence:
`/root/perf1b-rig/ghostzones/runs/int-*`, `func-*`, `fmod-*`; table `/root/perf1b-rig/ghostzones/int-ab-table.txt`.

## Owner decision (2026-12-01)

The FIRST cross-region read of a border-band position that is not yet in the interest set may be served one sync
(one tick) late. Everything else stays strictly equivalent.

## Contract before and after

Readers: a region thread calls `Level.getBlockEntity(pos)` for a position owned by another region
(Level.java:686) → `RegionChunkView.getBlockEntity` (RegionChunkView.java:158/162) → `BoundaryManager.getGhostChunk`
→ `ChunkSnapshot.getBlockEntity`. That last call returns `BlockEntity.loadStatic(pos, state, tag)` from the owner's
last published snapshot.

| | before (flag off) | after (`-Dnestworld.ghostZonesInterest=true`) |
|---|---|---|
| sync point / thread / exclusion | MAIN, step 5, parked owners / free-running owners under `tryReadLock` | unchanged |
| what is saved | every block entity in the band (GHOST_DEPTH 2) | interest positions; slab (default 0); the full band for regions younger than 60 s and while the set is over its bound |
| reader result for a saved position | detached copy of the state at the last sync | identical (same `saveWithFullMetadata`, same instant) |
| reader result for a band block entity that was not saved | not possible | null for that one read; the position is registered and saved at the next sync. This is the approved relaxation. |
| lock miss on a free-running owner | previous snapshot retained | unchanged; an owner that published no tag and has no interest position keeps its snapshot without waiting, which is exactly the lock-miss result |

**Telling a first read from a real "no block entity".** Every band block entity that was NOT saved is listed in
the published snapshot (`GhostSnapshot.skipped`). A null that is not in that set is the same exact null as before.

**Retention.** A position is kept while it is read and for 600 s after its last read (`…InterestRetainSeconds`).
The measured reader re-reads the same position about 240 times per tick, so retention only matters for idle
positions.

**Bound.** 100 000 positions (`…InterestMax`). Above it the whole dimension goes back to the full band; nothing is
dropped.

**Seeding.** A region publishes its full band for 60 s after it is created (server start, split, merge, layout
load), while its readers register. Regions whose bounds did not change keep filtering. Nothing is persisted.

## Who reads through the ghost path (consumer review)

- **Border-band block entities tick on MAIN** (`interiorRegionFor`, NestworldDimensionRegion.java:309), and MAIN
  reads live (Level.java:686 redirects only RegionThreads). So BE-to-BE neighbour access across a border — hoppers,
  pipes, cables, comparators — never uses the ghost path.
- **What does use it** is code running on a region thread that reads a position owned by another region:
  entities, and interior block entities that reach at least 2 chunks.
- **The only reader on this world:** 294 820 reads, 1 distinct position, earlier read diagnostic. Its stack:
  `BlockCollisions.computeNext → BlockStateBase.getCollisionShape → CableBusBlock.getCollisionShape →
  AEBaseEntityBlock.getBlockEntity → Level.getBlockEntity` — entity collision against an AE2 cable bus across the
  border.
- **What a miss would do:** for that single read, the cable has no block entity, so AE2 returns its default
  collision shape for one tick.
- **Caching:** no caching consumer was observed on the ghost path. Collision shapes are recomputed per query.
  Capability `LazyOptional`s on ghost copies point to detached copies already today.
- **Neighbour-update / capability-invalidation notification:** not implemented. A notification from MAIN to blocks
  in other regions would add `neighborChanged` calls that do not exist today (BUD-style blocks would see a visible
  difference). No consumer needs it on this world.
- **Measured misses after seeding: 0 in every run** (resolvedLate counter, a first read logs the reader's stack).
  If a caching consumer shows up on another world, it will appear there with its stack.

## Verify and negative control

- **Verify** (`-Dnestworld.ghostZonesVerify=N`): every N-th sync, every filtering owner is also saved in full under
  the same lock hold.
  - Every published entry must equal its full save, and every block entity must be either published or listed as
    skipped. Otherwise: ERROR, and the filter is disabled for the run (back to the full band).
  - A first read of a position that was in the set before the snapshot's sync started is also an ERROR plus disable.
- **Negative control** (`-Dnestworld.ghostZonesTestDropInterest=true`, test only: one interest position silently not
  published). Run int-negctl, 16:16:49:
  `VERIFY MISMATCH … pos (46,75,-7) (ae2:cable_bus): a full save exists but the filtered snapshot neither published
  nor skipped it [TEST …] -- interest filter DISABLED`.
  CONFIRMED: the verifier fails on a real omission.

## Results (pi-smoke, ORIGINAL saved 14-region layout with lines through the base, autoSplit=false)

Ghost phase from Done+4 min (after seeding and the one auto-merge's 60 s re-seed), verify=64 in the ON runs:

| pair | OFF gz ms | ON gz ms | OFF MSPT / TPS (run) | ON MSPT / TPS (run) | ON: interest set, saves / skipped per sync, first reads, verify runs / mismatches |
|---|---|---|---|---|---|
| 1 | 84.3 | 2.9 | 140 / 7.2 | 55 / 18.2 | 1, 1.0 / 1 580, 0, 830 / 0 |
| 2 | 85.2 | 2.5 | 170 / 6.5 | 54 / 18.3 | 1, 1.0 / 1 566, 0, 845 / 0 |
| 3 | 82.2 | 2.6 | 123 / 8.1 | 75 / 15.7 | 1, 1.0 / 1 561, 0, 818 / 0 |

- **Phase breakdown:** about 1.3 ms of the ON ghost phase is verify=64 (a full save every 64th sync). The rest is
  the scan and lock waits.
- **Run averages include boot and freeze minutes.** Settled ON minutes run at 20 TPS, 40–50 ms. The host-level
  freezes are described in docs/SPLIT-GUARD-ENFORCE-001.md, stall section.
- **Seeding cost:** a region created by a layout change costs the full band (60–90 ms per tick here, because the
  lines cut the base) for 60 s.
- **Soak, 47 min, verify=8:** ghost 10.8 ms median, of which about 10 ms is the verify (1 in 8 syncs saves the full
  band).
  - Interest set 1, 0 first reads, 0 stale errors, 49 323 verify runs, 4 820 compared entries, 0 mismatches.
  - 29 M block entities were skipped as "exposure" (they would be first reads if read).
- **Functional, cross-border hopper → chest:** both mods are on MAIN band, CONFIRMED equal. Flag off 0.99 items per
  8 ticks, on 1.00; total 320 of 320 in both. Raw files: `func-int-off-1.txt`, `func-int-on-1.txt`,
  `func-smoke-interest-on-2.txt`.
- **Functional, modded `IItemHandler` (hopper → sophisticatedstorage:chest):** off 0.984, on 1.000 items per
  8 ticks; 320 of 320 in both. Raw files: `fmod-int-off-2.txt`, `fmod-int-on-2.txt`.

## Flags

| flag | default | recommended for a real server |
|---|---|---|
| `nestworld.ghostZonesInterest` | false | true, together with verify |
| `nestworld.ghostZonesVerify` | 0 | 64 (about 1.3 ms per tick on a base-cut layout, much less with the split guard) |
| `nestworld.ghostZonesInterestSlabBlocks` | 0 | 0 (1 measured +3–5 ms here with no benefit) |
| `nestworld.ghostZonesInterestRetainSeconds` | 600 | 600 |
| `nestworld.ghostZonesInterestSeedSeconds` | 60 | 60 |
| `nestworld.ghostZonesInterestMax` | 100000 | 100000 |
| `nestworld.ghostZonesTestDropInterest` | false | never (test only) |
| `nestworld.ghostReadDiag` | false | false (measurement) |
