# Ownership of files: SDK vs GUI (how updates keep your GUI)

| path (archive layout) | repo path | owner | on SDK update |
|---|---|---|---|
| `sdk/**`, `examples/**`, `docs/**`, `gradle*`, `settings.gradle`, `build.gradle` | `compat/nestworld-inspector-sdk/**` | SDK | replaced |
| `shared/**`, `testmod/**`, `builds/**`, `VERSIONS.txt`, `CHECKSUMS.txt` | made when the archive is built | SDK | replaced |
| `mod/src/main/java/net/nestworld/inspector/binding/**` | `compat/nestworld-inspector/src/main/java/.../binding/**` | SDK | replaced |
| `mod/src/main/java/net/nestworld/inspector/net/**` | `.../inspector/net/**` | SDK | replaced |
| `mod/src/main/java/net/nestworld/inspector/NestworldInspector.java` | same | SDK (mod entry) | replaced |
| `mod/src/main/java/net/nestworld/inspector/gui/**` | same | GUI | never touched |
| `mod/src/main/java/net/nestworld/inspector/client/**` | same | GUI (existing screens) | never touched |
| `mod/src/main/java/net/nestworld/inspector/model/**` | same | GUI (legacy screen model) | never touched |
| `mod/src/main/resources/assets/**`, `mod/src/test/**` | same | GUI | never touched |
| `mod/build.gradle`, `mods.toml` | same | shared | merged by hand (keep your additions) |

## Updating the SDK while keeping the GUI
1. Unpack the new archive next to your working copy.
2. Copy ONLY the SDK-owned paths of the table over your copy (delete the old SDK-owned directories first, so removed
   files disappear). Do not copy `gui/`, `client/`, `model/`, `assets/`, `src/test/`.
3. Merge `mod/build.gradle` / `mods.toml` by hand if the new archive changed them (CHANGES.md says so).
4. `./gradlew build` in the root and `../gradlew build` in `mod/`. API changes are listed in `docs/CHANGES.md`;
   a MAJOR SDK version bump means GUI code may need edits, MINOR never.

## The existing GUI (legacy screens)
The committed client mod contains the older screen (`client/InspectorScreen`, `client/ClientInspector`) with its own
model (`model/InspectorModel`, speaks protocol v1/v2 directly). It keeps working unchanged. It shares the Forge channel
with the SDK (`net/ClientChannel` fans frames out to both). New GUI code should use the SDK only; the legacy model is
kept for compatibility and can be retired by the GUI developer.

A newer, uncommitted version of the legacy screens exists in another workspace (`client/InkButton`, `Machines`,
`MarkerRange`, `OverlayPass`, changes to `InspectorScreen`/`ClientInspector`/`model/*`/lang files). Those files are all
GUI-owned paths: dropping them into `mod/` works without touching SDK-owned files, except that their `net/Wire.java`
change (protocol 2) is already contained in this SDK version.
