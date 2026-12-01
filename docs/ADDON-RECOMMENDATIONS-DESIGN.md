# ADDON-RECOMMEND-001 — Core recommends existing compat addons (design draft, 2026-11-17)

Status: idea / design only, not implemented. Owner: "ядро бачить мод A і рекомендує встановити до нього адон, який уже існує;
безпечно і за правилами Modrinth і CurseForge".

## Goal
When the server has mod A (e.g. `ae2`, `mm`, `mekanism`) loaded but not its NestWorld compat addon, the Core tells the admin:
which addon fits, why (what it fixes / speeds up), where to get it. Nothing is installed or downloaded automatically.

## Platform rules that shape the design (read 2026-11-17)
- Modrinth Content Rules (modrinth.com/legal/rules): no data upload to a remote server "without clear disclosure" (1.11);
  must not "cause annoyance, inconvenience, or needless anxiety" (1.6); must not imply endorsement by others (1.9);
  real dependencies must be declared in the version's Dependencies section (5.6); different functionality = separate projects (5.8);
  no re-upload/bundling of others' content without permission (4).
- CurseForge Moderation Policies: "External download links for files are not allowed"; ads/promotion must not interfere with
  the in-game experience; content that negatively impacts players in-game is not allowed.
- Neither platform has an explicit rule for runtime downloads or in-game recommendations ⇒ take the conservative reading:
  **no runtime download, no network calls, no player-facing promotion, admin-only, quiet, can be switched off.**

## Design
1. **Offline manifest inside the Core jar** (`nestworld/addon-recommendations.json`), updated only with Core releases:
   `{ addonModId, addonName, forMods:[{modId, versionRange}], minCore, kind: SAFETY|PERFORMANCE|FEATURE,
     reason_uk/reason_en, links:{modrinth, curseforge} (project pages only, never file URLs) }`.
   Only our own published addons (nestworld-compat-ae2/-mm/-mekanism, inspector). No third-party jars, no bundling.
2. **Detection at server start** from FML's loaded-mod list (ModList): for each entry, state =
   `INSTALLED_OK` / `MISSING` / `INSTALLED_INCOMPATIBLE` (addon present but its mod/Core version outside the declared range).
   Pure local check, no class loading of the target mod, no network.
3. **Output — quiet and admin-only:**
   - one compact block in the server log at startup (one line per recommendation);
   - `/nestworld addons` (op level ≥ 2): table of mod → addon → status → reason → links (clickable text links in chat are fine
     because the admin asked for them);
   - optional one-time chat hint to ops on join, max once per server start, `/nestworld addons mute <id>` persists in
     `core.toml`; regular players never see anything.
4. **Config in core.toml**: `addons.recommend = true`, `addons.notifyOpsOnJoin = false` (default off), `addons.muted = []`.
5. **Safety semantics**: a recommendation never changes behaviour. The Core's existing fallbacks stay authoritative
   (e.g. without the AE2 addon AE2 stays pinned to MAIN / auto-pin protects). `SAFETY` entries explain the risk that the
   Core is already mitigating ("працює безпечно, але повільніше без адона"). `INSTALLED_INCOMPATIBLE` = warning + the addon's own
   fail-closed gate still decides (addons already refuse unknown versions).
6. **Integrity hint (optional)**: manifest may carry the published addon jar SHA-256 per version; if an installed addon's
   hash is unknown, `/nestworld addons` says "невідома збірка" (no blocking — custom builds are legitimate).
7. **Publishing side** (Modrinth/CurseForge pages of each addon): declare the real dependency on mod A and on the Core
   in the platform Dependencies section (Modrinth 5.6); Core page lists the addons as "optional/recommended" companions in
   its description — not as a hard dependency.
8. **What we deliberately do not do**: auto-download/install, update checks or telemetry by default (if ever added: opt-in,
   disclosed, to the platform API only), any message to non-op players, repeated nags.

## GitHub links (owner question 2026-11-17)
- Allowed as **source / issues / docs** links: `links.github` = repository or README page. Both platforms accept source links
  (CurseForge has its own "Source" field; Modrinth has "Source code"/"Issues" links).
- Not as a **download**: no direct links to `releases/download/*.jar` or a GitHub release page as the install route in a build
  distributed via CurseForge ("External download links for files are not allowed"). Install route = Modrinth/CurseForge page.
- Self-hosted / GitHub-only builds (not on the platforms) may set `installSource=github` in their own manifest — that build is
  not uploaded to CurseForge, so the CurseForge rule doesn't apply; Modrinth has no explicit ban but keep it a page link.
- Only link a repository that is public; private-repo links are dropped from the manifest at build time.
  Owner 2026-11-17: the Core repo (github.com/Igor5877/NestworldCore) is public open source like Forge ⇒ `links.github`
  for the Core and the in-repo addons (`compat/*`) points to their directory/README in that repo.

## Owner decisions 2026-11-17
1. Op join hint: OFF by default; the admin enables it in core.toml (`addons.notifyOpsOnJoin=true`) or by command
   (`/nestworld addons notify on|off`, op level 4, persisted to core.toml).
2. Opt-in update check: YES, as an admin-enabled option (`addons.updateCheck=false` default; `/nestworld addons check`
   runs it once on demand). Disclosure in core.toml comment + platform pages. Only the Modrinth/CurseForge public APIs,
   only addon project ids + versions sent, no player/server data; async, never on the tick thread; failure = silent log line.
3. Languages: Ukrainian + English; language = core.toml `addons.language = auto|uk|en` (auto = server locale; chat uses the
   op's client language when the message is sent).

## Online catalog (owner 2026-11-17: "інтернет є, тож чого його не взяти для перевірки, які адони є")
- Source of truth = an **online catalog** `addon-catalog.json` in the public repo (raw.githubusercontent.com/Igor5877/
  NestworldCore/<branch>/catalog/addon-catalog.json) — new addons appear for every server without a Core update. The jar-bundled
  manifest stays as the offline fallback (no internet / fetch failed / signature bad).
- Request: one plain HTTPS GET of a public file at startup (async, off the tick thread, 5 s timeout) + on `/nestworld addons
  refresh`; cached in `config/nestworld/addon-catalog.cache.json` for 24 h. Nothing is sent except the request itself
  (no mod list, no server/player ids, no telemetry). Version check of installed addons is then done **locally** against the
  catalog — no per-addon API calls needed.
- **Integrity**: the catalog is signed (Ed25519); the public key is compiled into the Core. Unsigned / wrongly signed /
  expired catalog ⇒ ignored, bundled manifest used, one WARN line. Link hosts are allowlisted (modrinth.com, curseforge.com,
  github.com/Igor5877/…); any other host in an entry ⇒ entry dropped. So a hijacked file or network MITM cannot push
  arbitrary links.
- **Disclosure** (Modrinth 1.11 / CurseForge): stated in core.toml comment, startup log line ("NestWorld: перевіряю каталог
  аддонів на github.com — вимкнути: addons.onlineCatalog=false"), and the Core's Modrinth/CurseForge description.
- Config: `addons.onlineCatalog = true|false` (default proposed TRUE because it is a read-only public GET with disclosure —
  owner to confirm), `addons.catalogUrl` (override for self-hosted forks).
- Still never downloads or installs a jar.

## Core-version compatibility (owner 2026-11-17: "адон може бути ще не сумісний зі старими версіями ядра")
- Compatibility key = a **Core API level** integer (e.g. `nestworld.coreApiLevel=7`, exposed by the Core in a constant + system
  property), NOT the build number 47.4.N (N changes with every commit and says nothing about API). The API level is bumped
  only when the Core API that addons use changes (new primitive, changed contract).
- Catalog lists **every addon version** with its requirements:
  `{ version, minCoreApi, maxCoreApi?, mc:"1.20.1", loader:"forge", forMod:{modId, versionRange}, sha256 }`.
- Recommendation logic: pick the **newest addon version whose minCoreApi ≤ installed Core API ≤ maxCoreApi and whose mod range
  matches the installed mod**. Cases shown to the admin:
  - compatible version exists → recommend it (link to that exact version page);
  - only newer addon versions exist that need a newer Core → "аддон X потребує ядра з API ≥ N, у вас M — спершу оновіть ядро";
  - installed addon too new/old for this Core → warning "встановлена версія несумісна з ядром; сумісна — vY".
- Runtime safety stays in the addon itself (already fail-closed: missing Core methods ⇒ feature off, startup gate). Addon
  mods.toml declares the API requirement too, so Forge/launcher shows a clear error instead of a crash where possible.
- Same data also drives the opt-in "newer version available" check: only versions compatible with the installed Core are offered.

## Server-only (owner 2026-11-17: "адон тільки для сервера, для клієнта не треба і не буде")
- Compat addons are **server-side only**: catalog field `side: "server"`; recommendations, checks and the online catalog run
  only on a dedicated/integrated SERVER, never in a client-only context; players never need to install anything.
- Addon `mods.toml`: `displayTest = "IGNORE_ALL_VERSION"` (clients without the addon can join; clients with it don't care),
  dependency `side = "SERVER"`; no client classes. Platform metadata: Modrinth `client_side = unsupported`,
  `server_side = required`; CurseForge environment = Server.
- Exception, kept separate from the compat-addon catalog: `nestworld-inspector` has an optional admin client overlay; it is
  listed as a tool, not as a compat addon, and is never recommended to players.

## Open questions for the owner
- Default for the one-time op chat hint (off proposed).
- Do we want an opt-in "check for newer addon version" via Modrinth/CurseForge API later (needs disclosure)?
- Languages: Ukrainian + English in the manifest?
