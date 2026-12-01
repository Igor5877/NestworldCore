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
