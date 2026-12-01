# AE2-COMPAT-MAINTHREAD-SELFPIN-001 — keep AE2 on the main thread unless the server already does (addon 0.9.13)

Status: **IMPLEMENTED + CLONE VERIFIED (engineering)**. Not deployed. Replaces AE2-DEGRADED-SELFPIN-001 (0.9.11).
Class `glue/MainThreadSelfPin` (was `DegradedSelfPin`). Evidence: `/root/island-clone/out/selfpin-0.9.13/`.

## Why the 0.9.11 criterion was wrong
DEVMODS-001 showed that with the manifest ELIGIBLE (kernel NORMAL) and AE2 unpinned the formation plane is REJECTED and
the items are stored instead of placed — the same bug as DEGRADED + unpinned. Unpinned AE2 means unserialised
`NetworkStorage` access (`ingressSerialized=false`) and block callbacks deferred to another thread, whatever the kernel
mode. "Manifest not eligible" is therefore not the safety condition.

## Model A does not need unpinning (CONFIRMED from code and rig configuration)
- Core diverts CLAIMED host tickers to the AE2 domain inside MAIN's BE loop, before the pin decision
  (`Level.java.patch`: `ExecutionDomains.keepOnMain(...)` → `flushDiverted`); unclaimed tickers go on to the normal
  pin/region dispatch.
- Every model A rig run (`/root/perf1b-rig/stage1-waits/drv.sh`, world snapshot `/root/perf1b-rig/world-20261130`) had
  ae2 and 18 other ecosystem namespaces pinned by the world file; model A takes grids off MAIN by ownership claims and
  domain submission, not by unpinning. The pins are its fallback for grids it refuses (model B, refusal list).
- `-Dnestworld.compatAe2.unpinTestCoveredTypes` (used by the driver) has no reader in this tree or the codex tree.
So "grid worker on ⇒ do not self-pin" would put an untested configuration (model A without pins) on servers. The
self-pin therefore applies with the grid worker too, with its own reason.

## Criterion as implemented
At ServerStarted, addon active, not switched off:
1. Manifest NOT eligible → reason `DEGRADED`: session-pin every ecosystem namespace not already pinned (as 0.9.11). WARN.
2. Otherwise, if `ae2` is already pinned by the server's world/config pins → pin NOTHING, one INFO line (the server's
   pin set is a deliberate policy; the owner's main server pins `ae2` in its world file but not every namespace with an
   optional `ae2` dependency, e.g. enderio, mm, advancedperipherals — 0.9.13 leaves those exactly as they are).
3. Otherwise → session-pin every ecosystem namespace not already pinned; reason `NO_PARALLEL_MODE` (grid worker off)
   or `GRID_WORKER_FALLBACK` (grid worker on). INFO.

Netdiag (`addon`): `selfPinned` (1 when this run added pins), `selfPinReason`, `selfPinAlreadyPinned`,
`selfPinnedNamespaces`, `selfPinDisabledBy`. Verdicts: `AE2_SELF_PINNED_DEGRADED`, `AE2_SELF_PINNED_NO_PARALLEL_MODE`,
`AE2_SELF_PINNED_GRID_WORKER_FALLBACK` (informational), `AE2_NOT_PINNED_SELF_PIN_DISABLED`.
Case 2 reports `selfPinned=0`, `selfPinAlreadyPinned=N` and no verdict.

Switches: `-Dnestworld.compatAe2.degradedSelfPin=false` — DEGRADED case only (0.9.11 switch, unchanged);
`-Dnestworld.compatAe2.mainThreadSelfPin=false` — all cases, **experiments only: unpinned AE2 without the grid worker is
known-broken** (WARN + netdiag verdict).

## Clone verification (`/root/island-clone`, Core 47.4.569, jar `219b2fee…`, pristine world each run)
| run | config | startup | pins | formation plane ×4 |
|---|---|---|---|---|
| t1 | default | ELIGIBLE, NORMAL, INFO "parallel AE2 mode (grid worker) is not enabled", 0 addon WARN | 21 session pins, `AE2_SELF_PINNED_NO_PARALLEL_MODE` | PLACED, callbacks in domain (`bkInDomain`, no `bkDeferred`), drive count unchanged |
| t2 | `mainThreadSelfPin=false` | WARN "self-pin DISABLED … experiments only" | none, `AE2_NOT_PINNED_SELF_PIN_DISABLED` | REJECTED ×4, `bkDeferred` 28→64, cobblestone into the drive 283→287 |
| t3 | ecosystem (21) in config/nestworld/pinned-mods.txt | INFO "ae2 is already pinned …", 0 addon WARN | `ae2Pinned=1 selfPinned=0 selfPinAlreadyPinned=21`, no verdict | PLACED |
| t4 | only `ae2` in the world pinned-mods file (main-server-like) | INFO "ae2 is already pinned … the addon pinned nothing" (lists the unpinned ecosystem namespaces), 0 addon WARN, 0 session pins | `ae2Pinned=1 selfPinned=0 selfPinAlreadyPinned=1`, no verdict | PLACED |

Main server: the live world pins `ae2` (STRONGLY INDICATED from the 2026-11-30 world snapshot used by the rig) and the
manifest is ELIGIBLE, so 0.9.13 takes case 2 there: nothing pinned, no WARN, same pin set as 0.9.12 (t4 reproduces it).
An earlier 0.9.13 build (`993386b0…`, superseded) pinned every unpinned ecosystem namespace even when `ae2` was
already pinned; on the main server that would have added ~20 namespaces (enderio, mm, advancedperipherals, … by
optional `ae2` dependency, `live-ecosystem-from-jars.txt`) — hence case 2.
