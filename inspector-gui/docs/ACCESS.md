# Access, profiles and ownership (INS-023)

- Profiles PLAYER, MODERATOR, ADMINISTRATOR, DEVELOPER are LABELS the SERVER derives from granular permissions. The GUI
  mode grants nothing: `access().getProfile()` reflects the server (network) or the demo controls (demo).
- Core with protocol v3 (Inspector 2.1): permissions are Forge PermissionAPI nodes `nestworld.inspector.*`
  (LuckPerms-compatible). Defaults reproduce the old op rule, so op 2 / op 4 users keep exactly their rights:
  everyone — `view.self`, `view.public`, `view.own`, `view.team`; op ≥ 2 — `view.server`, `view.players`,
  `view.machines`, `view.settings`; op 4 — `settings.change`, `pin.session`, `pin.position`, `quarantine.manage`, `view.executors`,
  `view.networks`, `view.audit`; nobody — `developer`. The permission name in the SDK (`Permission`) equals the enum
  name on the wire. Checked by the server at the catalog, every request, every stream push, every action (re-read at
  execution) — a modified client gets `permission` errors, never data.
- What a PLAYER gets from a v3 Core: own profile (`core.access`), four public values (`core.public`: TPS, MSPT, the
  player's OWN ping, the number of players VISIBLE to this player — see below; the typed `Overview` then has empty
  players/dimensions), the metrics TPS and MSPT, the player articles,
  actions it can run (none of the Core's admin actions), `core.lookat` / `core.own.blocks` for blocks it owns or
  co-owns. Without an ownership adapter on the server: `ownership_unknown` (DENIED) — never guessed.
- Ownership (server SPI `net.nestworld.modapi.inspector.OwnershipProvider`, adapters for islands / claims / teams;
  SDK mirror `spi.OwnershipProvider` + `OwnershipPolicy`, same rule): staff (VIEW_ALL_MACHINES) see all; undefined
  owner → hidden; own → visible; team member → shared; else hidden — also in the same simulation region. Several
  adapters: visible only if every defined owner allows it. Hidden blocks are never listed; how many there are
  (`hidden`) is told only to holders of VIEW_ALL_MACHINES.
- Changes while connected: permission change → `v3.access` + streams of now-forbidden sections end `revoked` (DENIED to
  the subscriber) + new epoch (cache dropped) + outstanding confirmation tokens invalid. Ownership change (claim, team
  join/leave) → `v3.access{ownershipChanged}` + personal streams end `ownership_changed` (the SDK re-opens them; the
  server answers with the new visibility).
- Older Cores (protocol v1/v2): op levels only (op < 2 nothing, op 2–3 view, op 4 change), no ownership.
- Demo: user Alex_Demo; claims of Alex_Demo and Sam_Demo inside the same region #7; team "builders"; every 17th
  machine has no owner; `controls().team(...)`, `controls().revoke()`, scenario PERMISSION_REVOKED. Like the server,
  demo confirmation tokens are bound to the access revision (a permission change makes them `revoked`) and single use
  (`used`).

## The four public values and their switches
| value | switch (server setting, live, session or persistent) | meaning |
|---|---|---|
| `tps`, `mspt` | `inspector.public.tps`, `inspector.public.mspt` | server TPS and MSPT, the same numbers staff see |
| `ping` | `inspector.public.ping` | the asking player's own latency (the number of the player list); no value before the first measurement |
| `players` | `inspector.public.players` | players visible to the asking player, this player included |

- All four are on by default. Off = the server does not send the value to anybody without VIEW_SERVER; a direct question
  for it is answered `permission`. A change reaches open subscriptions with the next update.
- The permission node `nestworld.inspector.view.public` takes away all four for one player or a group.
- `players` counts another player only if the server would show that player to the asking one: Forge has no
  `Player.canSee`; the Core asks `broadcastToPlayer(viewer)`, the question the entity tracker asks (spectators are not
  shown; vanish mods that answer there are respected). A player made invisible by something other than the invisibility
  potion is not counted either. The total and the number of hidden players are never sent.
- If a mod changes the entity tracker or the player-list packets themselves, the Core cannot know whom it hides: no
  number, `unavailable` "cannot be determined on this server". `/nestworld inspector` names the mod's class to staff. If no
  mod hides players that way, the owner sets `inspector.public.playersRule = tracker`.
- Limit: a mod that hides players only by filtering packets in the network connection, without "vanish" in its class
  names, is not recognised. On such a server switch `players` off.
