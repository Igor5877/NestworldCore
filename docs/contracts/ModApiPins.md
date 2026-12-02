# Mod pins — `net.nestworld.modapi.pins.NestWorldPins` (MODAPI-FACADES-001)

Status: INTERNAL-FIRST DRAFT (implemented 2026-12-02). Facade over CORE-PINS-SESSION-001
(`net.nestworld.api.NestworldApi.pinModForSession / isModPinned / sessionPinnedMods`, which stay for existing
reflective callers). Provider SPI: `PinBackend`, `PinBackendRegistry` (Core: `ModApiFacadeBackends.Pins`).

## What a pin is
On NestWorld Core, entities and block entities may tick on region threads in parallel. A *pinned* mod namespace has
all of its entities and block entities ticked on the server MAIN thread (the same path as `/nestworld pinmod`). Pins
come from the world file, `config/nestworld`, or a *session* request (this JVM only, never written to a file).

## Facade
```java
boolean  NestWorldPins.requestSessionPin(String callerModId, String namespace, String reason);
PinState NestWorldPins.state(String namespace);        // SINGLE_THREADED_PLATFORM | PINNED | NOT_PINNED
boolean  NestWorldPins.ticksOnMain(String namespace);  // state != NOT_PINNED
boolean  NestWorldPins.isPinned(String namespace);     // state == PINNED
String   NestWorldPins.origins(String namespace);      // "world", "config", "session", joined by '+'; "" otherwise
Map<String,String> NestWorldPins.sessionPins();        // namespace -> "callerModId: reason"
```

## Contracts
| | rule |
|---|---|
| Ownership / authority | **Any namespace** may be pinned by any caller (a compat addon pins the mod it adapts — e.g. the AE2 addon pins `ae2` and its ecosystem namespaces). `callerModId` and `reason` are mandatory; Core logs `Session pin: mod '<ns>' ticks on main for this run (<callerModId>: <reason>)` and `/nestworld pins` shows the reason. The caller id is self-declared (audit trail, not a security boundary). There is no unpin API; `/nestworld unpinmod` refuses session pins; the pin ends with the JVM. |
| Delivery | Guaranteed for valid namespaces: a request returns true and the pin holds from the next tick after the pins are loaded; requests before the server loads its pins are queued by Core, requests before the Core mod is constructed are queued by the facade and replayed at install. |
| Temporal | Effective from the next server tick after it is applied; idempotent; a namespace already pinned keeps its origin. |
| Visibility | `state/isPinned` see a request immediately (a queued request counts as pinned); `origins` shows "session" once requested. |
| Threading | Every method: any thread, non-blocking. |

## Failure
- null/blank `callerModId` (must match `[a-z][a-z0-9_]{1,63}`) or `reason` → `IllegalArgumentException` on every platform.
- Invalid namespace → `false`. Backend exception → `false` + WARN (request) / `NOT_PINNED` (state) / `""`, never thrown.

## Stock Forge (no NestWorld Core)
`requestSessionPin` → **true** (the goal "the mod ticks on the server thread" already holds: one thread ticks everything;
nothing is recorded except the facade's bounded replay queue), `state` → `SINGLE_THREADED_PLATFORM`, `ticksOnMain` →
true, `isPinned` → false (nothing is pinned), `origins` → "", `sessionPins` → empty. A caller that needs "my mod's code
runs on the server thread" uses `ticksOnMain` and gets the right answer on both platforms.

## Tests
`ModApiFacadeStandaloneTests` (stock behaviour, replay at install, validation, token discipline);
`ModApiFacadeTests.runServer` (real backend: pin visible through the facade and through the Core API, origin
"session", reason carries the caller id).

## Migration note — AE2 addon (`glue/MainThreadSelfPin`, frozen; for a later addon release)
| today (reflection) | facade |
|---|---|
| `NestworldApi.pinModForSession(ns, reason)` via `MethodHandles.findStatic` | `NestWorldPins.requestSessionPin("nestworld_compat_ae2", ns, reason)` |
| `NestworldRegionSystem.get().getPins().modList()` to see whether `ae2` is pinned by world/config | `NestWorldPins.origins("ae2")` contains `world` or `config` |
| legacy fallbacks (`NestworldPins.pinnedMods` / `pinMod` + removal at stop) | not needed with the facade (session pins are never persisted) |
Other addons: none use pins today.

## Open points
- **P1 caller identity.** Self-declared `callerModId`. Option: resolve the caller's mod from the calling class's module /
  mod file (StackWalker + FML ModList) and log both; rejected for K1 of this facade because FML's lookup is not cheap
  and not reliable for jar-in-jar classes. Recommendation: keep self-declared, add the resolved id to the log later.
- **P2 foreign namespaces.** Allowed (needed by compat addons). Option: restrict to own namespace + declared targets
  (a manifest list). Recommendation: allow, keep the audit line; revisit if a third-party mod abuses it.
- **P3 stock-Forge `isPinned`.** `false` (literal) vs `true` (semantic). Decided by the split into `isPinned` /
  `ticksOnMain` / `state`; callers should use `ticksOnMain` or `state`.
