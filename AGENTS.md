# AGENTS.md — rules for any coding agent (Codex, Claude, …) working on NestWorld Core

## Operator notes and project knowledge base (read first)
If operator notes exist at `$NESTWORLD_AGENT_NOTES` or `~/.nestworld/AGENTS.local.md`, read and follow them first: they hold
the environment-specific rules (servers, test machines, current state). If a project knowledge base is configured there,
search it before starting and name in your first report what you read; when finishing, record your work there (what
changed, why this approach, rejected alternatives, measurements before/after, risks, rollback, branch and commit).
Without operator notes this file is complete: nothing below depends on them. Never copy operator notes, host paths,
server addresses or private documentation into this repository.

## What this is
NestWorld Core: a region-sharded multithreaded Forge 1.20.1 Minecraft server core (a fork of Forge) plus compatibility
addons in `compat/` (nestworld-compat-ae2, nestworld-compat-mekanism, nestworld-inspector and others).

## Binding rules
1. **Servers with real players**: no deploy, restart, config/flag/jar/world change, pins or forceloads without the explicit
   approval of the server's operator for THAT change. Read-only diagnostics are fine. Back up before every change.
2. **Secrets and privacy**: never print, commit or paste `server.properties`, RCON passwords, auth files, tokens or keys;
   no player names, chat, IP or e-mail addresses in commits, docs or logs you publish. Mod lists: jar names only.
3. **Processes**: NEVER `pgrep -f` / `pkill -f` a pattern (it can match and kill your own shell). Identify JVMs by `/proc/<pid>/cwd`.
4. **GAMEPLAY_EQUIVALENCE**: internals may change freely (threads, caches, logic); external behaviour must stay identical,
   any visible difference must be fixed. Never throttle, skip, defer or rate-limit gameplay, never change tick rate, never
   fake capability results. dup 0 / loss 0. Optimizations = cheaper same work, or same work on another thread with a proof.
5. **Commits**: explicit file lists only (`git add -- <files>`), never `git add .`/`-A`. Push only when the maintainer asks.
   Commit trailer: `Co-Authored-By: <your agent name>`. Don't commit secrets, world data, jars, build/.
6. **Addons never depend on each other**; they talk only through Core. No mod-specific code in Core: a fix for one mod goes
   into that mod's addon.
7. **Evidence labels** in reports: CONFIRMED / STRONGLY INDICATED / CORRELATED / HYPOTHESIS / UNKNOWN; every number
   gets its evidence dir. Don't claim a fix works without a run that would have failed without it (negative control).
8. **Profiling**: spark (`spark profiler start --timeout 120`) and JFR (`jcmd <pid> JFR.start name=x settings=profile
   duration=120s filename=...`). Not jstack for perf.
9. Back up the world before destructive tests on test copies. On machines shared with a production server keep test JVMs
   at low priority (`nice`) and on their own CPU set (`taskset`).

## Build
- Addon: `cd compat/nestworld-compat-ae2 && ../../gradlew -q build -x test` → `build/libs/nestworld-compat-ae2-<ver>-all.jar`.
- Core installer: `./gradlew :forge:installerJar -x :forge:checkAndFixPatches` → `projects/forge/build/libs/forge-1.20.1-47.4.<N>-...-installer.jar`.
  N = commit count → take it from the build log, never hard-code; install with `java -jar <installer> --installServer <dir>`,
  then point `run.sh` at the new version and VERIFY bytecode (unzip -l / javap marker classes) — the installer can skip.
- Vanilla (net.minecraft.*) edits: edit `projects/forge/src/main/java`, then `./gradlew :forge:genPatches`, revert the
  TheEndGatewayBlockEntity patch noise; if the generated tree is stale run `:forge:extractMapped` first.
  `checkAndFixPatches` import errors are pre-existing. One gradle invocation at a time.
