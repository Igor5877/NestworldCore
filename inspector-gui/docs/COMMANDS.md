# Commands (INS-021 / INS-022)

## Level 1 — the tree the game synced
The client already receives the Brigadier tree visible to the player (vanilla commands packet: vanilla, Forge, Core,
mods, datapack functions as `/function` arguments). `commands().getTree()` returns it as `CommandTree`: flattened
nodes with indices (ROOT, LITERAL, ARGUMENT), executable flags (intermediate nodes included), children, redirects
(aliases such as `/tp → /teleport`, forks such as `/execute … run → root` — cycles are explicit, never expanded),
argument parser id + properties (bounds, string mode, registry, entity flags) + suggestion provider id
(`minecraft:ask_server`). The revision bumps on every new tree (join, op change, /reload, module registration); the
mod notices it with one reference comparison per tick.

Counting methodology (`CommandPaths`): a path = root command → … → executable node; intermediate executable nodes count;
redirects are not followed for counting (listed separately); each node at most once per path; depth ≤ 32.

`describeForm(tokens)` → `CommandForm`: executable now?, next literals, next fields (`FormField`: name, kind, parser,
field hint, min/max, fixed choices, askServer, documentation). Unknown parser → `ArgumentKind.UNKNOWN` → text input.
Kinds: numbers, boolean, word/phrase/greedy strings, message, entity/player/game profile/score holder, block pos,
column pos, vec2/vec3, rotation, angle, dimension, block state/predicate, item/predicate, resource location/resource,
function, time, color, text component, NBT compound/tag/path, UUID, gamemode, Forge enum, mod id, ranges, …

Validation (`preview`) parses locally against the tree and never runs anything (`ArgumentSyntax`: numbers with bounds,
booleans, word / quotable / greedy strings, selectors incl. single / players-only rules, absolute, relative `~` and local
`^` coordinates for block pos / vec3 / vec2 / column pos / rotation, swizzle, dimension and resource ids, time with
units, colour, UUID, NBT compound / tag / path, ranges, Forge enum and mod id; unknown types accept text); the server
still decides permissions for the concrete arguments. `FormField.choices` lists fixed values (boolean, colour,
gamemode, heightmap, anchor, mirror, rotation, operation); dynamic values come from `getSuggestions`, which in the game
uses the client's own completion path — arguments with `minecraft:ask_server` are answered by the SERVER as the player
(standard suggestions packet), exactly like the chat.

Revisions (`TreeRevisions`): a new tree revision only when the visible syntax changed (op / de-op, a module registering a
command, a `/reload` that changed the set) or a new session began (join, re-login). An identical re-sent tree keeps its
revision. Detection costs one reference comparison per client tick; the tree is converted only when the game replaced
its dispatcher.

Catalog: `search(text, locale)` matches syntax, documentation (uk_ua / en_us) and bilingual synonyms
(`bundled/synonyms.json`); `CommandCatalog.category(entry)` = documentation category or the root's origin (minecraft,
forge, nestworld, other). Local library (`CommandLibrary`, never sent to a server): favourites (syntax only), history,
templates. Secrets are never recorded: everything after a password-like literal (`login`, `register`, `password`,
`2fa`, …) and arguments declared in `secretArguments` become `<redacted>`; for undocumented commands only `root <…>`
is stored unless the user turns `setStoreFullInputOfUnknownCommands(true)` on.

Results: `SENT_RESULT_UNKNOWN` for commands sent through the game (Minecraft has no command acknowledgement);
`CONFIRMED` / `FINISHED` only for typed actions (level 3), whose server answers carry the result. A documented command
with `actionId` points to the typed action that does the same through the action registry. Execution runs as the player through the game's normal (signed) path; result =
SENT_RESULT_UNKNOWN (the game shows the outcome in chat). Undocumented/third-party commands have risk UNKNOWN and need
an explicit confirmation token from `preview`.

## Level 2 — optional metadata (same schema as the Core's docs)
`CommandDocs.add(json)`, schema 1: `{schema, namespace, commands:[{id, category, paths:[canonical syntax], risk?,
permission?, since, text:{en_us:{name, short, long, whenToUse, arguments:{name: text}, examples:[{command,
explanation}], result, errors[], sideEffects, performance, synonyms[]}, uk_ua:{…}}}]}`. Missing risk → UNKNOWN.
Declarations never lower what the server enforces. No metadata → "documentation not provided by the developer"
(never invented). Shipped in knowledge packs (`commands/*.json`, see KNOWLEDGE-PACKS.md) and synced by hash without a client update;
example: the test mod's `nestworld-knowledge/nwformtest/`. The Core's docs are bundled into the mod
(`shared/commanddocs/core-commands.json`) and also served in the Core pack, so a newer server's docs reach an old client.
Report on a tree: `CommandCoverage.of(tree, docs)` (roots, executable paths, automatic forms, text fallbacks, with /
without metadata, unknown parsers).

Limits: a mod's own argument type works in the game only when the client has that mod (its serializer must exist on
the client for the commands packet to decode — without it the game itself cannot sync the tree); the SDK then shows it as
UNKNOWN (text input + game suggestions). The raw packet reader (tools) stops at an unknown parser layout and names it.

## Core commands (INS-022)
All new `/nestworld` commands must be documented (Gradle gate `:forge:checkCommandDocs`); existing ones are listed as
debt in `baseline-undocumented.txt`. Canonical syntax example: `nestworld status <dimension> full`.

## Measured on the test rig (Core 47.4.693, test mod, protocol bot; counting method above)
| tree | roots | executable paths | automatic form | text fallback | with docs |
|---|---|---|---|---|---|
| Core + test mod, op 4 | 88 | 1262 | 1262 | 0 | 281 |
| same, op 0 | 15–16 | 41 | 41 | 0 | 0 |
| vanilla 1.20.1, op 4 | 79 | 933 | 933 | 0 | 0 |
Revision rule on the live server: `/reload` that removed a command → new revision; a second identical `/reload` →
same revision; `/reload` adding a branch → new; de-op / op → new; re-login → new.
