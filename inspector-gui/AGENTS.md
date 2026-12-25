# AGENTS.md — for the AI that builds the Inspector GUI

You build screens, widgets, layout, rendering, styles, animations. You do NOT edit the SDK, the protocol, the Core or
any server handler: when data is missing, write the request into `GUI-REQUESTS.md` (what, why, which screen) and use
the DemoProvider until the SDK serves it.

## Build / run
- `./gradlew build` (tests), `./gradlew :examples:run` (demo tour). JDK 17+. Windows: `gradlew.bat`.
- In-game: `mod/` with ForgeGradle (`../gradlew runClient`), Forge 1.20.1-47.4.20.

## Edit boundaries (docs/OWNERSHIP.md is authoritative)
- SDK-owned — replaced on every SDK update, never edit: `sdk/**`, `examples/**`, `docs/**` (except your own notes),
  `mod/src/main/java/net/nestworld/inspector/binding/**`, `mod/src/main/java/net/nestworld/inspector/net/**`.
- GUI-owned — yours, never overwritten by an update: `mod/src/main/java/net/nestworld/inspector/gui/**` (put new code
  here), `mod/src/main/java/net/nestworld/inspector/client/**` (existing screens), `.../model/**` (legacy screen model),
  `mod/src/main/resources/assets/**`, `mod/src/test/**`, `GUI-REQUESTS.md`.
- `mod/build.gradle`, `mod/src/main/resources/META-INF/mods.toml`: shared — change only versions/your own entries.

## How GUI code gets data
- Game: `net.nestworld.inspector.binding.InspectorClient.get()` → `Inspector`. Demo: `Inspector.create(new DemoProvider(), executor)`.
- Every call returns `CompletableFuture<Result<T>>` completed on the GUI thread; subscriptions return `Subscription`.
- `Result.availability()`: LOADING, AVAILABLE, STALE, UNAVAILABLE, DISABLED, DENIED, ERROR. Health (NORMAL/WARNING/
  CRITICAL/UNKNOWN) is a separate field of the snapshots. `Measure.isKnown()` false → show "—".
- Session changes (logout, other server/world, de-op): `inspector.onSessionChange(…)`; drop what you show, re-request.
- Demo controls (only for development screens): `demo.controls().scenario(DemoScenario.LOW_TPS)`, `.profile(Profile.PLAYER)`,
  `.revoke()`, `.latency(ms)`, `.failNext(n, code)`, `.disconnect()`, `.team(…)`, `.splitRegion(true)`, `.advance(ms)`.

## Do not
- No packets, threads, sockets, file access, reflection into the SDK internals (`sdk.internal` is private API).
- No invented numbers or reasons: show the SDK's reason text / "cause unknown".
- No automatic command execution, no console commands, no screenshots or telemetry sent anywhere.
- Never present demo data as real (keep the DEMO marker visible whenever `isDemo()`).
