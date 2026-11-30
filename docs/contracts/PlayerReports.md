# PLAYER-REPORTS-001 — `playerReports` and `commands: 2` (SPI 1.2)

**Status: IMPLEMENTED (2026-11-30).** Used by the `integrity-server` module, which replaces the Forge mod
`nestworld_integrity_server`.

## Why Core owns the channels

Forge accepts new network channels only while mods are constructed; NestWorld modules start at
`ServerStartingEvent`, and clients negotiate channels at login. `IntegrityReportChannels.register()` is called
from `ForgeMod` on a **dedicated server only** (on a client the Integrity client mod owns the same channel names).
Do not install the old Forge mod `nestworld_integrity_server` next to this Core: both would register
`nestworld_integrity:*`.

## IntegrityReportChannels

```
Responsibility:
  Server side of nestworld_integrity:reports / :timeline / :freezes with the Integrity client 0.6.0 wire format.
Does:
  - bounded decoding (strings 24/160/4000, byte arrays 24 000), category whitelist, non-blank title
  - player UUID and name from the session, never from the packet
  - stages one timeline and one freeze attachment per connection for 20 s (at most 64 connections)
  - throttles clock probes to one per 4 s per connection
  - refuses a report with a message when no module is subscribed or the module fails
Does NOT:
  - store or interpret reports, block the server thread, or call module code off the server thread
Threading:
  packet handlers on the server thread; PlayerReportReply may be called from any thread
Failure:
  sink or clock throws -> subscription closed, module failed through requestRuntimeFailure, player refused
Lifecycle:
  register() once per JVM (ForgeMod); subscribe() per server via ModuleContext.registerPlayerReports;
  closed by the ResourceHandle (quiesce, failure, stop)
Evidence:
  scratch dedicated server 47.4.549 with only nestworld-modules/integrity-server-1.0.0.jar: the Integrity client
  0.6.0 test run got NW-<id>, a repeated send returned the same number, the report folder held
  client-freezes.json, client/server ticks, item journal, server log and server.jfr.
```

## commands: 2

`ModuleContext.registerCommandTree(LiteralArgumentBuilder)` copies the module's tree and wraps every executor
with the same guard as `registerCommand`: refused after quiesce (soft revoke), a thrown exception fails the
module. The root name is claimed exactly like a single command. Modules declaring `commands: 1` keep working.
