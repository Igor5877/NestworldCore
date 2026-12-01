# NestWorld external modules

NestWorldCore creates `nestworld-modules/` beside the server's `mods/` directory on first start.
It scans regular `*.jar` files directly inside that directory at every server start. Subdirectories
are not module dependency directories, and installation or replacement always requires a full JVM
restart.

Every module JAR contains `META-INF/nestworld/module.json` and an entrypoint implementing
`net.nestworld.module.NestWorldModule`. Compile against the `:module-spi` artifact with
`compileOnly`; never package `net/nestworld/**` classes inside the module JAR. Module code is trusted
server code, but it receives Core resources through declared, versioned `ModuleContext` capabilities.
Publish the API for an external build with
`./gradlew :module-spi:publishModuleSpiPublicationToMavenLocal`; its Maven coordinates are
`net.nestworld:nestworld-module-spi:1.0.0-SNAPSHOT`.

The loader refuses duplicate ids, incompatible SPI/capability or mappings versions, missing required
dependencies, dependency cycles, parent class shadowing, reserved packages, Forge mods, Mixins,
access transformers, nested jars, non-SPI NestWorld references and absent SPI members. One invalid
non-critical module does not stop independent modules or the server. Command names cannot replace an
existing dispatcher root. Listener registration uses the typed lambda API so callbacks work from the
module classloader.

## Fast Transition

Build the deployable SRG JAR:

```bash
./gradlew :forge:fastTransitionModuleJar
```

Copy `projects/forge/build/fastTransitionModule/fast-transition-1.0.0.jar` to
`<server>/nestworld-modules/fast-transition-1.0.0.jar`, then restart the server. The module is absent
when the JAR is absent. Use `-Dnestworld.modules.external=false` to disable all external module
discovery for one server lifetime, or `-Dnestworld.modules.dir=/absolute/path` to override the folder.

## Integrity Server

Build the SRG module JAR (server JFR and tick statistics, player reports, `/nwdiag`, item journal):

```bash
./gradlew :forge:integrityServerModuleJar
```

Copy `projects/forge/build/integrityServerModule/integrity-server-1.1.0.jar` to `<server>/nestworld-modules/`
(remove an older `integrity-server-1.0.0.jar`: two copies of one module id must not be installed) and restart.
Since 1.1.0 the journal rows carry `source`/`detail` (MENU_OPEN/MENU_CLOSE, external `<source>:<KIND>` events) and
player reports add Core's read-only report sections as `report-<id>.json`. It replaces the Forge mod `nestworld_integrity_server` (remove it from `mods/`: Core now owns the
`nestworld_integrity:*` channels on dedicated servers) and the former `integrity-journal` module. Capabilities:
`commands: 2`, `listeners`, `itemJournal`, `playerReports`. Contracts: `docs/contracts/ItemJournal.md`,
`docs/contracts/PlayerReports.md`.
