# Knowledge packs (INS-014) and command metadata (INS-021 level 2)

Articles, PNG images and optional command descriptions are shipped as **packs**: plain folders, no Java. The same
format is used by the Core's built-in help, by mod authors and by server admins. The client validates everything
again; nothing in a pack can run code, run a command or load anything from outside.

## Where packs come from (server)
| source | location | who |
|---|---|---|
| Core built-in help `nestworld:core` | Core jar `nestworld/knowledge/core/` (+ the Core command docs `nestworld/commanddocs/core-commands.json`, served as `commands/core-commands.json`) | Core |
| mod packs | inside a mod jar: `nestworld-knowledge/<pack>/` | mod authors |
| admin packs | `config/nestworld/knowledge/<pack>/` | server admins; `/nestworld knowledge reload` (op 4) |

`/nestworld knowledge` (op 2) lists served packs (id, version, articles, images, command files, hash) and rejected
packs with reasons. Rejected = not served at all (fail closed).

Players get only the articles with audience PLAYER: in the Core pack the category `player-help`. The technical articles
and the command documentation need ADMINISTRATOR (server-side check; an article a user may not read looks like a missing
one). The client jar contains the whole pack and hides the same articles by the profile the server reports; its content
is general help, not data of a server.

The built-in Core pack is ALSO compiled into the client mod/SDK (offline help). When the server offers the same
pack (equal hash) nothing is downloaded.

## Layout
```
<pack>/manifest.json
<pack>/articles/<prefix>.<name>.json      one article, all locales
<pack>/images/<name>.png                  PNG only
<pack>/commands/<name>.json               command metadata, schema 1 (optional)
```
Paths: lower case `[a-z0-9_.-]`, one sub-folder level, no `..`, no absolute paths, no back-slashes, no symbolic links,
only the three folders. Limits: 512 files, 16 MiB per pack, manifest 64 KiB, article 256 KiB, commands 2 MiB,
image 1 MiB, ≤ 2048×2048 px and ≤ 4 Mpx, ≤ 200 blocks per article, text block ≤ 8000 chars.

### manifest.json
```json
{"format": 1, "id": "examplemod:docs", "version": "1.2.0", "namespace": "examplemod",
 "articlePrefix": "examplemod", "audience": "PLAYER",
 "title": {"en_us": "Example mod help", "uk_ua": "Довідка Example mod"},
 "commandRoots": ["examplemod", "em"],
 "categories": [{"id": "machines", "title": {"en_us": "Machines", "uk_ua": "Машини"}}],
 "files": ["articles/examplemod.intro.json", "images/flow.png"]}
```
- `id` = `namespace:name`; `namespace` `nestworld` is reserved for the Core.
- `audience` (default for articles): `PLAYER`, `MODERATOR`, `ADMINISTRATOR`, `DEVELOPER` — the server sends an
  article only to users whose profile is at least that (the profile comes from the SERVER's permission check).
- `commandRoots`: the only root commands this pack may document. Vanilla, Forge and `nestworld` roots are reserved.
- `files` (optional for folders, required for packs read from the classpath): when present it must list exactly the
  files of the pack.

### Article
```json
{"id": "examplemod.intro", "version": 3, "category": "machines", "audience": "PLAYER", "related": ["core.pins"],
 "text": {
   "en_us": {"title": "…", "summary": "…", "synonyms": ["…"], "blocks": [ … ]},
   "uk_ua": {"title": "…", "summary": "…", "synonyms": ["…"], "blocks": [ … ]}}}
```
`version` (integer, bump on change) and the content hash drive the sync. en_us is required (the Core pack also needs
uk_ua). Blocks — any other `type` is refused:

| type | fields | SDK record |
|---|---|---|
| `text` | `markdown` (paragraphs, **bold**, *italic*, lists, `code`) | `Article.Text` |
| `image` | `path` (`images/…png` of this pack), `caption`, `alt` | `Article.Image` (bytes on demand) |
| `metric` | `metricId`, `normal`, `explanation` | `Article.Metric` |
| `steps` | `steps` (1..50) | `Article.Steps` |
| `link` | `article` (id, may be in another pack), `title` | `Article.Link` |
| `action` | `actionId`, `label` — a reference only; no parameters, never started automatically | `Article.ActionRef` |
| `command` | `syntax` (one line starting with `/`), `explanation` — shown, never run | `Article.Command` |
| `table` | `columns` (1..12), `rows` (≤ 100, same width), `caption` | `Article.Table` |
| `comparison` | `title`, `normal{text, image?}`, `problem{text, image?}` | `Article.Comparison` |
| `telemetry` | `metricId`, `unit`, `samples` [[seconds, value], …] (example numbers, not live), `caption` | `Article.Telemetry` |

Refused anywhere in a pack: HTML tags that load or run something (`<script>`, `<img>`, `<iframe>`, …, `<a href`),
URL schemes `http(s)://`, `ftp://`, `file://`, `javascript:`, `data:<type>/`, markdown images `![…](…)`, NUL. Unknown
fields in a block are refused. Links to missing articles of the same pack, missing images and images used by no
article are refused; links to other packs are checked when the packs are served together.

### Images (decompression-bomb guard)
PNG signature, IHDR first, legal colour type / depth, no interlace, every chunk inside the file with a correct CRC,
IDAT consecutive, IEND last; the image data is inflated with a hard cap equal to the exact raw size the header
promises — more (bomb) or less (truncated) is refused. Pixels are never decoded into memory by the validator.

### commands/*.json (INS-021 level 2)
Schema 1, the same as the Core's `core-commands.json`: `{schema:1, namespace, commands:[{id, category, paths[],
risk?, permission?, since?, secretArguments?, actionId?, text:{en_us:{name, short, long, whenToUse, arguments{},
examples[{command, explanation}], result, errors[], sideEffects, performance, synonyms[]}, uk_ua:{…}}}]}`.
- `id` starts with `namespace.`; every path's root must be in the manifest's `commandRoots`.
- `risk` missing → UNKNOWN (the Inspector asks for review and an explicit confirmation).
- `permission` is informational text: the server's own check is the only authority — a description can never grant or
  widen rights.
- `secretArguments`: argument names whose values the client never records (history, templates).
- Commands without metadata still get syntax, argument forms and the game's suggestions, marked "documentation not
  provided by the developer".

## Validate a pack before shipping
`./gradlew :examples:knowledge -PpackDir=/path/to/pack` prints `PACK OK …` or every error. On a server:
`/nestworld knowledge reload` then `/nestworld knowledge`.

## Sync (server → client), by version and hash
1. The server publishes an index per user: `{packId: {id, version, hash, namespace, title, entries[{path, kind, sha256,
   bytes, id, version, audience}]}}` — already filtered by the user's profile (`PackIndex`).
2. The client keeps a content-addressed cache (sha256 → bytes; in the mod: `<game dir>/nestworld-inspector/knowledge-cache`).
   For every pack whose hash differs it fetches only the non-image files it does not have (≤ 256 KiB per request),
   checks every sha256, validates the pack again (`Policy.RECEIVED`) and replaces it; a pack that fails is dropped
   as a whole. Images are fetched when `getImage` asks and checked with `PngGuard`.
3. Packs no longer offered are dropped; on logout / server change / permission change all server packs are dropped
   (built-in help stays).

Transport seam: `spi.KnowledgeSync` (`index()`, `file(pack, path, sha256, offset, maxBytes)`, `onIndexChange`).
Server side: `net.nestworld.knowledge.KnowledgeEndpoint` (`index(snapshot, profile)`, `file(...)` → `Refused(code)`).

### Inspector protocol v3 (wired)
- Core: `net.nestworld.knowledge.KnowledgeSectionsV3` registers `knowledge.index` (VIEW_SELF = everyone; content
  filtered by the viewer's server-side grant profile; COLLECTOR thread; one top-level key per pack = the delta unit)
  and `knowledge.file` (VIEW_SELF, not subscribable, cost 2; args `pack, path, sha256, offset, max`; answer
  `{pack, path, sha256, offset, total, data}`; a file the viewer may not see answers `not_found`, like a missing one).
- SDK: `NetworkProvider` uses these sections automatically when the server's v3 catalog offers them
  (`Options.knowledgeSync` still wins). It syncs at the v3 welcome and again after every `v3.access` change (server
  packs are dropped first, so revoked articles disappear). Files already present in any loaded pack (e.g. the
  built-in help) are never downloaded again.
