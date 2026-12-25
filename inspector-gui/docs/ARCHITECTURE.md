# Architecture and threads

```
 Core services ← console commands (/nestworld …, /nestworld help)
       ↕
 Inspector backend in the Core (InspectorServer/Service/Settings: op-level checks per frame, rate limits, audit)
       ↕
 versioned protocol: Forge play channel nestworld:inspect, frames [ver|flags|type|schema|NBT], in-band hello v1..v2
       ↕
 NetworkProvider (game)  or  DemoProvider (laptop, invented data, marked DEMO)      ← one interface: InspectorProvider
       ↕
 Inspector facade: client-thread delivery, cache, cancellation, stale-session filter
       ↕
 typed APIs: server() regions() machines() commands() actions() settings() knowledge() diagnostics() access()
             world() tasks()
       ↕
 GUI (yours)
```
- The Core works without the client mod; the mod works on servers without the Inspector (sections UNAVAILABLE, command
  catalog still works from the vanilla command sync). The mod loads no client class on a dedicated server
  (`DistExecutor`, `@OnlyIn(CLIENT)` binding).
- The SDK has no Minecraft classes (enforced by `NoMinecraftDependencyTest`); the mod's `binding/` package adapts it:
  `ForgeTransport` (channel), `ForgeCommandTree` (the client's synced Brigadier dispatcher → `CommandTree`),
  `InspectorClient` (lifecycle: login/logout/dimension → provider session; command sender = normal signed chat path).

## Threads
| thread | owns | never |
|---|---|---|
| GUI / client thread (`Minecraft::execute`, or your executor) | receives every result and callback | blocked by the SDK |
| `NestWorld-Inspector-SDK` (NetworkProvider worker, daemon) | protocol state, decoding, pending requests, timeouts, topic re-subscribe watchdog | touches game objects |
| Forge network thread | hands raw frame bytes to the worker | decodes |
| `NestWorld-Inspector-Demo` (DemoProvider with a system clock) | demo pumps, delayed answers | — (manual clock: everything runs inside `controls().advance`) |
| client tick (game) | one reference comparison per tick to notice a new command tree | traverses the tree per tick |

## Sessions (epochs)
Every provider has a monotonic epoch (`connection().epoch()`), bumped on join, leave, world change and permission
change. A request remembers the epoch at the time it was issued; its answer is delivered only if the epoch is unchanged,
otherwise the future completes with `STALE_SESSION`. The cache is cleared on every bump.
