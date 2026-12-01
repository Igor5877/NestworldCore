# CORE-WORLD-IDENTITY-001: isolate simulation worlds from canonical regions

A ServerLevel may temporarily borrow another world's dimension key while
remaining a different world object. Region ownership must match the canonical
registered ServerLevel instance. A key alone is insufficient.

Observed on live 2026-11-17: items in the real Overworld entity index still had
`entity.level()` pointing to the private drop-simulation world. Querying via
`execute ... at @s if dimension ...` confirmed the mismatch; normal living
chickens formed the negative control. Real-world AIR versus simulation-world
DEEPSLATE explained the conflicting collision/rendering behavior.
Evidence: /root/perf1-evidence/live-chicken-20261117-2341/REPORT.md.

The patch is based on live Core547 source1dcc40e50. It:

- resolves Level-based region queries using both key and ServerLevel identity;
- applies the same classification to the native server world-tick dispatch;
- keeps API telemetry bound to its actual Level instance;
- refuses foreign-world admission to a canonical world's deferred-spawn queue;
- captures the exact queued destination and uses an entity's current server
  world if it legitimately changes worlds before the queue drains;
- emits one diagnostic when a simulation alias is rejected.

It adds no mod-specific production logic, addon dependency, gameplay throttle,
spawn suppression or altered drop calculation. Explicit key-only registry
queries remain available for callers intentionally requesting a canonical world.

Test-copy-only `/nestworld test worldidentity` requires op4 and
`-Dnestworld.worldIdentityFixtures=true` (default false). It discovers an installed
private simulation collector, temporarily aliases its key on MAIN, and always
restores that key. It verifies refusal by both public and destination queues,
then uses native addFreshEntity to capture an unchanged three-item stack exactly
once in the simulation collector with no real-world entity registration. It also
posts an ordinary seven-item spawn to a real RegionThread and checks actual
registration exactly once, original world and payload. Test items and temporary
chunk forcing are cleaned up. Back up the test world before running.

`/nestworld test worldidentity legacy` uses the former key-only resolution for
the admission assertion. It must FAIL before any spawn is queued and restore
the borrowed key. This demonstrates that the regression test detects the old
routing error. Final runtime results, source/artifact hashes and deployment
backup are recorded under /root/perf1b-rig/woot-world-identity/.

This patch addresses the world-routing leak. It does not claim a measured TPS
gain or establish general thread safety for every mod's simulation internals.
