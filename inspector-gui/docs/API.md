# API (SDK 0.4.0)

Entry: `Inspector.create(provider, executor)`; in game `InspectorClient.get()`. All methods return
`CompletableFuture<Result<T>>` (completed on the executor) or a `Subscription` (`close()` is idempotent, nothing is
delivered after it returns). `Inspector.cached(request)` gives the last AVAILABLE result without asking (STALE after 5 s).

| API | method | result | Demo | Network (Core today) |
|---|---|---|---|---|
| server | `getOverview()`, `subscribeOverview(cb)` | `ServerOverview` | ✓ | ✓ (`sub overview`) |
| server | `getPublicStatus()`, `subscribePublicStatus(cb)` | `PublicStatus`: TPS, MSPT, own ping, visible players; switches and reasons (SDK 0.4.0) | ✓ | ✓ Core with this section version, else reasons |
| server | `getHistory(tier)` | `MetricHistory` (NaN = no data) | ✓ | ✓ (`get history`) |
| server | `getPins()` | `MachinePinState` | ✓ | ✓ (`get pins`) |
| regions | `list(q)`, `subscribe(q, cb)`, `getDetails(id)` | `Page<RegionSummary>`, `RegionDetails` | ✓ | ✓ list; details with rounds, pace and debt (Core with telemetry), else summary + `unavailable` reasons |
| machines | `getTop(q)` | `Page<MachineSummary>` | ✓ individual / type / mod | TYPE / MOD (MAIN cost, ms/s); INDIVIDUAL and SELF/TEAM scopes UNAVAILABLE |
| machines | `lookAt(dim,x,y,z)` (dim null = view ray) | `BlockInspection` | ✓ | ✓ (protocol v2) |
| commands | `getTree()`, `subscribeTree(cb)` | `CommandTree` | ✓ demo tree | ✓ game's synced tree (client side) |
| commands | `search(text, locale, limit)` (uk/en + synonyms), `describeForm(tokens)`, `getSuggestions(input, cursor)`, `preview(line)` | entries / `CommandForm` / suggestions / `ActionPreview` | ✓ | ✓ client side; suggestions through the game's own path (server `ask_server` as the player) |
| commands | `execute(line, confirmation)` | `ActionResult` (SENT_RESULT_UNKNOWN in game) | ✓ (never sent anywhere) | ✓ as the player, normal signed path |
| actions | `list()`, `preview(id, params)`, `execute(id, params, confirmation[, requestId])` | descriptors / preview / result | ✓ 6 demo actions | `core.pin.mod.session` (pinSession), `core.pin.position` (pinPos) |
| settings | `list(section)`, `validate/apply/reset(scope, rev, changes)` | `SettingsSnapshot`, `SettingsResult` | ✓ | ✓ (protocol v2) |
| knowledge | `getArticle(id, locale)`, `search`, `getCategories(locale)`, `getImage(ref)` | `Article`, `ArticleSummary`, `KnowledgeCategory`, PNG bytes (validated) | ✓ demo article + built-in Core help | ✓ built-in Core help offline; server packs on v3 servers (docs/KNOWLEDGE-PACKS.md) |
| diagnostics | `getActiveIssues()`, `subscribeActiveIssues(cb)` | `List<Issue>` | ✓ per scenario | ✓ findings with reasons (Core with telemetry); else from alerts (confidence NO_DATA: symptom only) |
| access | `getProfile()`, `subscribeProfile(cb)` | `AccessProfile` | ✓ 4 profiles | ✓ derived from the server's op level |
| world | `map(q)`, `subscribeMap(q, cb)` | `MapPage` | ✓ | ✓ layers the Core measures (SDK 0.4.0) |
| world | `object(ref, maxBlocks)`, `objectsAt(dim,x,y,z)` | `WorldObject` | ✓ migration, parallel network, sleep, quarantine | ✓ machine, group, region; NETWORK UNAVAILABLE |
| tasks | `executors()`, `tasks(q)` | `ExecutorInfo`, `Page<TaskInfo>` | ✓ | `executors()` ✓ (Core with telemetry); `tasks(q)` ✓ except view NETWORKS |

SDK 0.3.0 telemetry (`server().getDetails/getRounds/getTelemetry/compare/getEvents`, `regions().rounds`,
`machines().blockContext/sleep/quarantine`, `diagnostics().explain/incidents/incident`, `tasks().threads/mainDeps/mainDepsGraph`):
methods, fields and permissions in TELEMETRY.md, HISTORY.md, DIAGNOSTICS.md, INCIDENTS.md.

Generic: `inspector.request(Request)` / `inspector.subscribe(Request, cb)` with the records in `spi.Request`.
Local (never sent anywhere): `commands.CommandLibrary` (favourites, history, templates; secrets never recorded),
`commands.CommandCoverage` (tree report), `commands.ArgumentSyntax` (local pre-check per argument type).
Compiled examples: `examples/…/Tour.java`, `Snippets.java`, `MapTestSet.java`, `CommandTreeReport.java`, `KnowledgeExample.java`.
