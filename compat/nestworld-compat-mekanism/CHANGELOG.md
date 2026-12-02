# nestworld-compat-mekanism changelog

## 0.3.3 — 2026-12-02 (diagnostics only)
- Long-wait reports (> 100 ms) are written by a daemon reporter thread; the waiting thread no longer does file/log I/O
  (in 0.3.2 that I/O stretched one 100 ms MAIN wait to 3.3 s).
- An S.write long wait lists the threads currently inside S.read with their stacks.

## 0.3.2 — 2026-12-02 (MEK-FOREIGN-THREAD-001 release candidate)
- `fine`: registry tick takes S.write only when there is housekeeping work (`writeSkipped`); all guard thread state in
  one thread-local; ledger snapshots exact under the container leaves; long waits (> 100 ms) with 64-frame holder
  stacks appended to `logs/mek-foreign-waits.log` and included in `/nwcompatmek foreign stacks`.
- Gate results and release note: docs/compat/MEK-FOREIGN-THREAD-001.md §10 (verdict: not yet for live -- MAIN stalls from
  synchronous Core diagnostic logging under the lock).

## 0.3.1 — 2026-12-02 (MEK-FOREIGN-THREAD-001 v2)
- `-Dnestworld.compatMek.foreignGuard=off|global|fine` (`true` = `global`, the 0.3.0 lock). `fine`: structure lock S
  (read for transmitter/network entries, write for the registry housekeeping), one lock per network (L1), one leaf per
  container owner (L2) for every container mutation with the change notification deferred to the leaf release, leaves
  for the registry sets and PathfinderCache; incompatible-network merges deferred to the registry write section; the
  energy network emits from a buffer copy. Deadlock-freedom argument in docs/compat/MEK-FOREIGN-THREAD-001.md §9.2.
- Item ledger (detector mode). Watchdog default 100 ms with holder stack. `foreignGuard` reports per-lock statistics.
- `-Dnestworld.compatMek.refreshFast=true` (+`refreshFastVerify=N`): no-change fast path for refreshConnections(side);
  NOT equivalent on the tested pack (verify disables it) — keep off.

## 0.3.0 — 2026-12-02 (MEK-FOREIGN-THREAD-001)
- New, default OFF: `-Dnestworld.compatMek.foreignGuard=true` — one global reentrant Mekanism guard taken on every
  thread by the network tick, transmitter ticks / neighbour callbacks / lifecycle, connection refresh, ticks of
  Mekanism-family tiles that own capability containers (or are a formed multiblock master), every capability proxy
  mutator and the logistical transporter insert. Removes the main-thread vs region-thread races on network buffers,
  transmitter state and tile containers (docs/compat/MEK-FOREIGN-THREAD-001.md). Nothing is deferred or skipped.
- Diagnostics: `-Dnestworld.compatMek.foreignDetect=true` (foreign-thread container mutations per path, guarded /
  UNGUARDED, overlaps), `-Dnestworld.compatMek.foreignLedger=true` (energy / fluid / chemical conservation ledger, exact
  at stop), TEST-ONLY `-Dnestworld.compatMek.testLoseOne=true`. `/nwcompatmek foreign [stacks]`; report logged at stop.
- Needs MixinExtras >= 0.4 (bundled via jarJar: use the `-all` jar).

## 0.2.0 — 2026-12-01 (MEK-COST-001)
- New, default OFF: `-Dnestworld.compatMek.frequencyTickFast=true` skips `TileComponentFrequency.tickServer()` from
  `TileEntityMekanism.tickServer` for tiles whose frequency component never had a frequency type tracked
  (`track(..)` never called: multiblock parts, tanks without security, generators' fission/turbine parts, ...).
  For those tiles the original call is a proven no-op (docs/compat/MEK-COST-001.md); every other tile runs the original.
  The check reads one boolean on the tile instead of the separate component object.
- Gated separately from M-A: jar SHA (as before) + class SHA of TileComponentFrequency, its FrequencyData and
  TileEntityMekanism; no foreign Mixin on TileComponentFrequency/FrequencyData; a foreign Mixin on TileEntityMekanism
  must not mention `tickServer`. When the flag is off the three new mixins are not applied at all.
- `-Dnestworld.compatMek.frequencyTickVerify=N`: every N-th skipped call per thread also runs the original and compares
  the component state; a difference logs ERROR and disables the fast path for the run.
  TEST-ONLY negative control: `-Dnestworld.compatMek.testIgnoreTrack=true` (+ `frequencyTickVerifyInvariant=false`).
- `/nwcompatmek freq` (also appended to `stats`/`status`): calls, fastExits, passes, verified, mismatches.

## 0.1.1 — 2026-10-27 (MEK-GATE-PERF-001)
- Compatibility gate is ~28x faster (median 5795 ms → 204 ms on a 196-mod pack): it reads only the Mixin
  configs registered with the Mixin runtime and the classes under their packages, instead of every class of
  every mod. Same ACTIVE contract (exact Mekanism 10.4.16 jar SHA, exact target-class SHA, no foreign Mixins).
- **Fix:** the compatibility gate no longer misses `@Mixin` targets declared with dotted class names
  (`@Mixin(targets = "mekanism.common...NetworkAcceptorCache")`). 0.1.0 reported ACTIVE in that case.
- New runtime fail-closed guard: if a foreign Mixin config targets a protected class while the gate said ACTIVE,
  startup is refused (`acceptTargets`).
- `/nwcompatmek status`: state, reason, fingerprints, foreign-Mixin count, gate timing per phase, implementation.
- M-A (the MEKANISM-REGISTRY-RACE-001 fix itself) unchanged.

## 0.1.0 — 2026-10-26 (MEKANISM-REGISTRY-RACE-001)
- M-A: region-thread-safe publication of Mekanism transmitter acceptor changes, exact-version gated.
