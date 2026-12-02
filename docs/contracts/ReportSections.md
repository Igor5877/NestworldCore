# REPORT-SECTIONS-001 — read-only report sections

**Classes:** `net.nestworld.inspect.InspectorSections` (registry), `net.nestworld.inspect.ReportSections` (collector).

## Purpose

A player bug report should carry what the server knows about the subsystems near the player at
the moment of the report. Mods (usually compat addons) register named, read-only providers; the
report system collects them in one pass on MAIN. Core contains no mod-specific code: it only knows
the registry.

## Registry

```java
InspectorSections.register(String id, int minOpLevel,
        BiFunction<MinecraftServer, CompoundTag, CompoundTag> provider);
InspectorSections.unregister(String id);
```

Naming convention for report sections: `report.<mod>.<name>` (for example `report.ae2.netdiag`).
Only ids starting with `report.` are collected for reports.

## Collector

```java
public static CompletableFuture<Map<String, String>> collect(MinecraftServer server, UUID player,
        int perSectionMs, int totalMs, int maxBytes);
```

- Callable from ANY thread (typically the report I/O thread). The work is scheduled on the server
  MAIN thread (`server.execute`); when already on MAIN it runs inline. It never reads off MAIN.
- On MAIN the player is resolved; an offline player gives args without a position.
- Args NBT passed to every provider (a fresh copy each):
  `{player: UUID, dim: String, x: int, y: int, z: int, radius: 32}` (dim/x/y/z only when online).
- Every registered section whose id starts with `report.` is evaluated in sorted id order with op
  level 4. Map key = id without the `report.` prefix (e.g. `ae2.netdiag`); value = JSON text.
- NBT → JSON: compound → object, list and arrays → array, numbers → numbers (NaN/Infinity as
  strings), strings escaped. Object keys are sorted (a 1.20.1 `CompoundTag` keeps no insertion
  order), so the output is deterministic.
- Per section:
  - provider threw → `{"error":"exception","message":"…"}`
  - took longer than `perSectionMs` → the result is kept and `"slowMs": N` is added
  - total elapsed exceeds `totalMs` → remaining sections get `{"error":"timeout"}` without being called
  - JSON larger than `maxBytes` (UTF-8) → `{"error":"too_large","bytes":N}`
- The future ALWAYS completes and never completes exceptionally. A daemon watchdog completes it
  with `{"_core": "{\"error\":\"main_thread_timeout\"}"}` if MAIN has not run the task within
  `totalMs + 2000` ms. Other `_core` errors: `server_stopped`, `not_main_thread`, `no_server`,
  `exception`.

## Limits (defaults)

| Limit | Value |
|---|---|
| per section | 50 ms (`DEFAULT_PER_SECTION_MS`) |
| total | 150 ms (`DEFAULT_TOTAL_MS`) |
| per section JSON | 64 KiB (`DEFAULT_MAX_BYTES`) |

## Provider rules

- A provider runs on MAIN and **must never block MAIN**: it must not wait on locks, futures or other
  threads without a short deadline. The provider itself is responsible for tryLock/deadline.
- When it cannot read its data safely (lock busy, state owned by another thread), it returns the
  parts it can read safely plus an `"error"` string; it never reads unsafely.
- It must not mutate game state, load chunks or send packets.
- Output is bounded by the provider (cap arrays; counts instead of item contents).

## Report files (`report-<id>.json`)

`net.nestworld.diagnostics.journal.IntegrityReports.exportSections(UUID player, Path directory)` turns the
collected map into files of a player report folder. The `integrity-server` module (1.1.0) calls it from its
report I/O worker ("NestWorld server diagnostics") after the item journal; `IntegrityReports.export` calls it too.

- `collect(server, player, 50, 150, 65536)`; the I/O thread waits at most **400 ms** on the future
  (`SECTIONS_WAIT_MS`). On the server thread itself collect runs inline, so nothing waits. It must not be called
  from a region thread.
- Timeout → **no file at all** and a debug log line (the section id is unknown in advance, so nothing can be
  written "for" it). The site shows the section as missing; missing data is "unknown", never "fine".
- File name: `report-` + key lowercased with every character outside `[a-z0-9._-]` removed + `.json`
  (`ae2.netdiag` → `report-ae2.netdiag.json`, the Core error map → `report-_core.json`). Pattern
  `report-[a-z0-9._-]{1,64}\.json` (`IntegrityReports.SECTION_FILE`).
- At most 8 files, each at most 64 KiB (UTF-8); a larger value is skipped; an existing file is never replaced.
- The value is written exactly as collected (JSON text, possibly `{"error": …}`); the module lists the names
  in `summary.json` under `reportSections`.

## Mod API facade — `net.nestworld.modapi.diagnostics.NestWorldReports` (MODAPI-FACADES-001)

Status: INTERNAL-FIRST DRAFT (implemented 2026-12-02). `InspectorSections.register` stays for existing reflective
callers; new code uses the facade (zero Core dependency, works on stock Forge).

```java
String NestWorldReports.registerSection(String modId, String name, ReportSectionProvider provider);              // op 2
String NestWorldReports.registerSection(String modId, String name, int minOpLevel, ReportSectionProvider provider);
void   NestWorldReports.unregisterSection(String modId, String name);
boolean NestWorldReports.isAvailable();                       // a Core collector is present
interface ReportSectionProvider { CompoundTag provide(MinecraftServer server, CompoundTag args); }
```

- Id = `report.<modId>.<name>` (the facade adds the prefix; `modId` `[a-z][a-z0-9_]{1,63}`, `name` `[a-z0-9_.-]`, ≤ 31,
  full id ≤ 48 — the registry limit). Re-registering replaces. A mod can only create ids under its own `modId` prefix
  (self-declared, like pins).
- Threading, budget, failure: exactly the collector rules above (MAIN only, sorted order, 50 ms / 150 ms / 64 KiB,
  provider exceptions isolated per section, report I/O waits ≤ 400 ms). Delivery: best effort — a section can be
  missing (timeout, stopping server); a missing section means "unknown", never "fine".
- Visibility: reports collect at op 4; the inspector shows the section to op ≥ `minOpLevel` (default 2 = viewer).
- Registration before NestWorld Core is constructed: kept by the facade and replayed at install.
- Stock Forge: registration accepted, provider never called, `isAvailable()` false.

Tests: `ModApiFacadeStandaloneTests` (stock, replay, op level, validation), `ModApiFacadeTests.runServer` (a facade
section is collected by `ReportSections.collect` on MAIN and unregisters).

Migration note — AE2 addon `glue/NetDiag.registerSection` (frozen): `InspectorSections.register("report.ae2.netdiag",
2, NetDiag::snapshot)` by reflection → `NestWorldReports.registerSection("ae2", "netdiag", NetDiag::snapshot)` (the
facade's `modId` is the id prefix; the addon keeps the existing `report.ae2.netdiag` id, so files and the site do not
change). Open point R1: should the prefix be the caller's own mod id (`nestworld_compat_ae2`) instead of the adapted
mod (`ae2`)? Today's id uses the adapted mod; the facade allows either. Recommendation: adapted mod, as today.
