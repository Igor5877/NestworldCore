# NestWorld Inspector — GUI handoff (SDK 0.4.0)

> **Коротко українською.** Тут лежить усе, щоб будувати GUI Inspector на ноутбуці без сервера й важкого модпака.
> Дані дає SDK: локально — `DemoProvider` (вигадані дані, позначені DEMO), у грі — `NetworkProvider` (справжній сервер
> NestWorld). Код GUI однаковий для обох: міняється лише рядок, де створюється провайдер. Нічого в ядрі, протоколі чи
> серверних обробниках редагувати не треба. Межі редагування — `docs/OWNERSHIP.md`.

> Є GUI на SDK 0.2.0? Перший розділ `docs/CHANGES.md` каже, які теки замінити; `mod/` чіпати не треба, більше нічого не потрібно.

## 1. Build and run (any OS, JDK 17+, internet for the first build)
```
./gradlew build                 # Windows: gradlew.bat build    — compiles SDK + examples, runs the tests
./gradlew :examples:run         # the tour against the DemoProvider (prints "[tour] RESULT PASS")
./gradlew :examples:snippets    # small examples: actions with confirmation, settings, article+PNG, commands, errors
./gradlew :examples:telemetryTour # server telemetry: rounds, threads, MAIN-DEPS, history, diagnostics, incidents
./gradlew :examples:knowledge   # articles, categories, images, local command history without secrets
./gradlew :examples:mapTestSet  # regenerates docs/testdata/map-testset.json (map coordinate test set)
```
Nothing else is needed for the SDK: no Minecraft, no Forge, no server. The first build downloads Gradle 8.8 and JUnit.

## 2. The client mod (Forge 1.20.1) — only when you want to see it in the game
`mod/` is the client mod source (`compat/nestworld-inspector` in the Core repo). It compiles the SDK sources in.
```
cd mod
../gradlew build                # first run downloads Forge 1.20.1-47.4.20 userdev + Minecraft (ForgeGradle 6), ~1–2 GB
../gradlew runClient            # a dev client (connect to a server that runs NestWorld Core)
```
The mod is client-only; on a dedicated server it does nothing. It joins any server; without the Core's Inspector all
server sections answer UNAVAILABLE and only the command catalog (from the game's own command sync) works.
A prebuilt jar is in `builds/` (see CHECKSUMS.txt).

## 3. Get data (the whole API in 15 lines)
```java
Inspector in = Inspector.create(new DemoProvider(), myGuiThreadExecutor);   // in game: InspectorClient.get()
in.server().getOverview().thenAccept(r -> {                                 // runs on myGuiThreadExecutor
    if (r.availability().hasValue()) show(r.value().tps(), r.value().health());
    else showReason(r.availability(), r.error());                           // UNAVAILABLE / DENIED / ERROR …
});
Subscription s = in.regions().subscribe(RegionQuery.all(), r -> redraw(r));  // ~2 s pushes
s.close();                                                                   // nothing arrives after close()
```
Read `docs/API.md` next, then `docs/MODELS.md` (availability vs health, unknown ≠ 0).

## 4. Where things are
| path | what |
|---|---|
| `sdk/src/main/java/net/nestworld/inspector/sdk/` | the SDK (SDK-owned: replaced on update) |
| `examples/` | Tour (same code for demo and network), Snippets, MapTestSet |
| `mod/` | client mod: `binding/` + `net/` SDK-owned, `client/` `gui/` `model/` GUI-owned |
| `docs/` | architecture, threads, API, protocol, models, commands, access, map/objects/tasks, compatibility, limits |
| `docs/testdata/` | map coordinate test set, sample command packet |
| `docs/contracts/` | Inspector protocol contracts v1/v2 and v3 (server side; GUI code never needs them) |
| `shared/commanddocs/` | NestWorld Core command documentation (same file the server's /nestworld help uses) |
| `shared/knowledge/core/` | the Core's built-in help pack (articles uk/en, images), bundled into the SDK and the mod |
| `testmod/` | test-only server mod with every standard argument type and an example knowledge pack |
| `VERSIONS.txt`, `CHECKSUMS.txt` | commit SHA, JDK / Forge / SDK versions, sha256 of every file |

## 5. Rules for GUI code (also in AGENTS.md)
- Never create packets, threads or sockets; never block the GUI thread (no `join()` in GUI code).
- Show the DEMO marker when `inspector.isDemo()`.
- An UNAVAILABLE/DENIED section shows its reason; a missing number is "—", never 0.
- Dangerous actions: `preview` → show risk + effects → user confirms → `execute(…, Confirmation.of(preview))`.
- Commands of UNKNOWN risk need the same explicit confirmation; nothing runs from the console.
