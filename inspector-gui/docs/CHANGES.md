# Changes

## Upgrading a GUI from SDK 0.3.0 to 0.4.0
A drop-in update, the same steps as below: replace `sdk/`, `examples/`, `docs/`, `shared/`, `testmod/`, `builds/` and the
files `build.gradle`, `START-HERE.md`, `AGENTS.md`, `VERSIONS.txt`, `CHECKSUMS.txt`; leave `mod/` alone; build the root,
then `mod/`. Nothing was renamed or removed. The mod keeps its version 0.6.0 and has SDK 0.4.0 inside.

What changes for a screen that ordinary players see (profile PLAYER):
- Use `server().getPublicStatus()` / `subscribePublicStatus(cb)` for the four values. Show `isOff(name)` as "switched off by
  the server owner" and `unavailable()` with its reason. Never show an unknown value as 0.
- `getOverview()` still works for players: `playerCount` is now the number of players VISIBLE to them, -1 when unknown;
  `uptimeSeconds` is -1. `getMetrics()` gives them TPS and MSPT only, without `source`, `method` and `baseline`.
- Articles: players find only the category `player-help`. The technical articles answer NOT_FOUND to them.

## SDK 0.4.0 — what players may see (owner decision)
- New: `PublicStatus`, `Request.PublicStatusOf`, `ServerApi.getPublicStatus/subscribePublicStatus`,
  `KnowledgeStore.categories(locale, profile)` and `image(ref, sync, profile)`.
- Demo: `controls().publicValue("tps" | "mspt" | "ping" | "players", false)` plays the owner's switch; one demo player is
  hidden, so a player sees one less than an administrator.
- Core pack `nestworld:core` 1.1.0: four player articles in Ukrainian and English (`core.player-quarantine`,
  `core.player-sleep`, `core.player-slow`, `core.player-report`); all other articles and the command documentation are for
  ADMINISTRATOR and above.

## SDK 0.4.0 — load map, world objects, task list on a real server (INS-024 / 034, part of INS-025)
- No API change: `world().map/subscribeMap/object/objectsAt` and `tasks().tasks` that worked with the demo now answer from
  a Core with the sections `core.map` and `core.object`. Older Cores: UNAVAILABLE as before.
- What the Core does not measure is UNAVAILABLE with a reason or an unknown value. See "What a real server answers" in
  MAP-OBJECTS-TASKS.md.
- `tasks().executors()` fills `currentTask` for a running thread that is bound to one task.
- Incident settings can be saved for the next start (scope `persistent`). No GUI change: the settings API reports the
  available scopes.

## Upgrading a GUI from SDK 0.2.0 to 0.3.0
A drop-in update: replace the folders and files below, build, done. No source change, no new dependency, no Forge or Gradle
change. In `mod/` nothing changed at all.

1. Unpack the new archive next to your working copy.
2. In your copy delete these folders, then copy them from the new archive: `sdk/`, `examples/`, `docs/`, `shared/`,
   `testmod/`, `builds/`. (Move your own notes out of `docs/` first, if you keep any there.)
3. Copy these files over yours: `build.gradle`, `START-HERE.md`, `AGENTS.md`, `VERSIONS.txt`, `CHECKSUMS.txt`.
4. Leave everything else as it is, the whole `mod/` folder included (your `gui/`, `client/`, `model/`, assets, tests,
   `build.gradle`, `mods.toml`).
5. `./gradlew build` in the root, then `../gradlew build` in `mod/`. The mod keeps its version 0.6.0 and now has SDK 0.3.0
   inside (`SdkVersion.VERSION`).

`sha256sum -c CHECKSUMS.txt` describes the unpacked archive, not your working copy (your GUI files differ by design).

The one thing to check in your code: `MachineSummary.Kind` has four new values (`DIMENSION`, `REGION`, `CHUNK`, `GROUP`).
A `switch` over it needs a `default` branch. Without one, a `switch` expression does not compile, and code compiled
against 0.2.0 fails when it meets a new value. You receive the new values only if you ask for the new groupings.

What you gain without changing code, on a server with the matching Core:
- `ServerOverview` fills MSPT p50 / p95 / p99, region details fill rounds, pace and debt.
- `diagnostics().getActiveIssues()` reports findings with reasons instead of bare alerts, `tasks().executors()` answers.
- On an older Core the same requests answer as they did with 0.2.0.

## SDK 0.3.0 — server telemetry (Inspector 2.1 P1, INS-009 / 010 / 012 / 013 / 026)
- Additive requests and models (old ones unchanged): `ServerDetailsOf` → `ServerDetails`, `Rounds` → `RoundsReport`,
  `Threads` → `ThreadsSnapshot`, `MainDepsOverview` → `MainDepsSummary`, `MainDepsGraph` → `DependencyGraph`,
  `SleepState` → `SleepReport`, `QuarantineState` → `QuarantineReport`, `TelemetryHistory` → `MetricHistory` (tiers 0–3),
  `HistoryCompare` → `IntervalComparison`, `TelemetryEvents` → `TelemetryEvent` list, `ExplainState` → `StateExplanation`,
  `Incidents` → `IncidentList`, `IncidentPartOf` → `IncidentPart`, `BlockContextOf` → `BlockContext`.
- API: `ServerApi.getDetails/subscribeDetails/getRounds/getTelemetry/compare/getEvents`, `RegionsApi.rounds`,
  `MachinesApi.blockContext/sleep/quarantine/subscribeQuarantine`, `DiagnosticsApi.explain/incidents/subscribeIncidents/incident`,
  `TasksApi.threads/subscribeThreads/mainDeps/mainDepsGraph`.
- `MachineSummary.Kind` gains `DIMENSION`, `REGION`, `CHUNK`, `GROUP` (a `switch` over it needs a default branch).
- NetworkProvider (v3): `ServerOverview.msptP50/P95/P99` filled from the server (10 s window); `RegionDetailsOf` from
  `core.region` (counters: rounds executed / not executed by category, pace, debt, influence; unavailable: repeated
  rounds with the reason); `ActiveIssues` from `core.diagnostics` (fallback: alerts); `Executors` from `core.threads`.
  A v3 server without a telemetry section → UNAVAILABLE "Core older than …" for users who hold the permission, DENIED
  otherwise; v2 servers → UNAVAILABLE.
- DemoProvider mirrors every new request with the server's permissions; demo actions `core.quarantine.validate`,
  `core.quarantine.resume`, `core.incident.record` (server ids). The P0 demo id `core.quarantine.release` stays
  (marked demo-only legacy).
- Docs: TELEMETRY.md, DIAGNOSTICS.md, HISTORY.md, INCIDENTS.md. Example: `examples/TelemetryTour` (`:examples:telemetryTour`).

## Upgrading a GUI from SDK 0.1.0 to 0.2.0
Replace the SDK-owned folders (`docs/OWNERSHIP.md`), keep yours, build. No source change is needed: nothing was renamed or
removed, records that gained components keep their 0.1.0 constructor, and the provider line stays the same.

What you gain without changing code:
- On a server with protocol v3 the same requests use sections and streams (snapshot, then deltas); on older servers
  the SDK falls back to v2/v1.
- `in.knowledge()` answers in the game: the built-in Core help works offline, server packs are added when offered. In 0.1.0
  the network provider answered UNAVAILABLE.
- The command catalog knows all documented `/nestworld` commands, their risk and gate, in uk_ua and en_us.
- Server-side permissions per node: a revoked right ends the stream with DENIED instead of old data staying on screen.

What you can add: metric registry with norms and reasons, settings history, connection limits, article categories, tables /
comparisons / example telemetry in articles, server suggestions and local validation in command forms, favourites /
history / templates, command coverage. Every item is described in the sections below.

Behaviour to know about:
- `DemoProvider` now enforces what the server enforces: a confirmation token works once and only for the previewed action, and
  the ninth live subscription answers RATE_LIMITED. A GUI that previews, confirms and closes its subscriptions sees no difference.
- `Article` blocks: three new kinds. Render a kind you do not know as nothing.
- Not in 0.2.0: map, world objects and executors on a real server (demo data only). They answer UNAVAILABLE there.

## SDK 0.2.0 / client mod 0.6.0 — Inspector 2.1 P1 foundation (protocol v3)
- NetworkProvider speaks protocol v3 when the server offers it (sections, streams with snapshot/delta/resync,
  server-issued confirmations, access changes) and falls back to v2/v1 otherwise. GUI code unchanged.
- Additive API: `ServerApi.getMetrics/subscribeMetrics/getLimits/getSections/getSection/subscribeSection`,
  `SettingsApi.history`; new requests `Metrics`, `SettingsHistory`, `Limits`, `Sections`, `Section`; new models
  `MetricInfo`, `SettingHistoryEntry`, `SectionData`, `SectionInfo`, `ProtocolLimits`; `SettingInfo` gains `impact`,
  `risks`, `unit`, `requiredPermission`, `incompatible` (old constructor kept); setting types `duration`,
  `percentage`, `memory`, `list` (v3 servers); new `Permission.MANAGE_QUARANTINE` (Core: op 4).
- DemoProvider mirrors the server: confirmation tokens single-use and bound to the access revision, subscription
  limit 8 (`RATE_LIMITED`, serverError `too_many_subscriptions`), metric registry with spike-vs-sustained evaluation,
  settings history, limits, section catalog filtered by profile.
- `ErrorCode` mapping extended for v3 codes (`ownership_unknown`→PERMISSION, `cost_exceeded`→RATE_LIMITED,
  `confirmation_invalid`→CONFIRMATION_REQUIRED with `detail.reason`, …).
- Mod: version 0.6.0 (SDK inside); GUI-owned packages untouched.

## SDK 0.2.0 — commands and knowledge (Inspector 2.1 P1, INS-014 / INS-021 / INS-022) — additive only
- Knowledge (INS-014): pack format 1 (`knowledge.KnowledgePack`, `PngGuard`, `PackIndex`), client store
  (`knowledge.KnowledgeStore`) with the built-in Core help (6 articles, uk_ua + en_us, available offline), sync by
  version and hash through the new SPI `spi.KnowledgeSync` (only changed files, images on demand, content-addressed
  cache `spi.ByteCache` / `knowledge.DirectoryByteCache`), search with bilingual synonyms
  (`bundled/synonyms.json`, data only). New request `Request.ArticleCategories` + `KnowledgeApi.getCategories`.
- `Article`: new block records `Table`, `Comparison`, `Telemetry` (sealed interface extended — render unknown blocks as
  nothing; Java 17 code with instanceof chains is unaffected); new components `summary`, `related`, `packId` (the
  0.1.0 constructor still exists). `ArticleSummary`: `summary`, `packId` (old constructor kept). New `KnowledgeCategory`.
- Commands (INS-021): `ArgumentSyntax` (local validation of every standard argument kind incl. relative/local
  coordinates, selectors, NBT, time, colour; fixed choices for enum-like kinds), `TreeRevisions` + `CommandTree.fingerprint()`
  (new revision only when the visible set changes or a new session starts), `CommandTree.redirects()` (aliases, forks),
  `CommandLibrary` (favourites / history / templates; password-like input and documented secret arguments are never
  recorded; undocumented commands store only `root <…>` unless the user opts in), `CommandCoverage` (report),
  `CommandCatalog.search(..., synonyms)`, `CommandCatalog.category(entry)`, `CommandDocs.addLenient(...)`.
- `CommandDoc`: new components `testOnly`, `gate`, `secretArguments`, `actionId` (0.1.0 constructor kept).
- `NetworkProvider.Options`: `knowledgeSync`, `knowledgeCache`, `suggestionSource` (all optional).
- New SPI `spi.SuggestionSource` (client mod: `binding/ForgeSuggestions` = the chat's completion path).
- Client mod (binding only): tree revision rule, server suggestions, knowledge cache directory
  `<game dir>/nestworld-inspector/knowledge-cache`. GUI-owned files untouched.
- INS-02 follow-up (same 0.2.0, additive): knowledge sync over Inspector v3 sections `knowledge.index` / `knowledge.file`
  (automatic when the server offers them; re-sync on every v3.access change); files already present in any loaded pack
  are never downloaded; files fetched one at a time (stays inside the v3 in-flight limit); test corpus now includes a
  vanilla-only 1.20.1 tree.

## SDK 0.1.0 / client mod 0.5.0 — first GUI handoff (Inspector 2.0 P0)
- New pure-Java SDK with Demo and Network providers, command tree model, map/objects/tasks contracts (demo only).
- Client mod: SDK compiled in, `binding/` package, channel shared with the legacy screen, protocol 2 in `Wire`.
