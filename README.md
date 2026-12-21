# ModOrbit

A local Java 21 desktop installer for Minecraft Java Edition **Fabric clients**. It installs into an existing game folder. It does not install Minecraft, Java, a loader, an instance or a modpack. No sign-in required.

## Run

Use Java 21 or newer with desktop support. Run from the project root, or use an absolute path to the JAR from any directory.

```sh
java -jar dist/ModOrbit.jar
```

1. Close the game. Select a target. The dropdown scans default Prism instances on macOS, Windows, Linux and Linux Flatpak. Multiple results leave the selection blank. Browse handles custom roots. The source instance named hacks is read-only.
2. Automatic detection requires a Prism instance folder with mmc-pack.json, instance.cfg and exactly one minecraft or .minecraft directory. The component list supplies the exact game and Fabric Loader build. Check the game Java version against the launcher setting, since the cached JavaVersion can be stale. For a standalone folder without Prism metadata, Browse selects the **game root**, and you must manually supply game, Fabric build and Java version. Verify it actually launches with Fabric. There is no automatic vanilla profile detection. Forge and NeoForge are blocked, as are unknown Prism loaders.
3. Combine FPS, PvP, QoL and Hacks freely. All requests all 79 source rows including the five disabled entries as active candidates. Review source status in Inventory. Baritone standalone is included with Hacks or All. Required dependencies can cross groups.
4. Preview & verify retrieves upstream metadata and downloads candidate JARs into temporary staging. It can take several minutes. Review the target path, exact filenames, skips and reasons. Install rechecks your selection and the target directory, then asks for confirmation. Reports are selectable text. The Inventory button replaces the visible report, so copy any results you need first.
5. Existing files stay in place. An identical active JAR with the expected name and hash can meet a requirement. Other active name or mod-ID collisions are skipped. Disabled files never supply runtime dependencies. An active copy may be added alongside a disabled file. Do not later enable both copies.

For an isolated GUI check, Browse to **fixtures/gui-1.20**. It has synthetic Prism metadata for 1.20, Fabric 0.16.14 and game Java 17.0.10 plus a sentinel text file. It has no game installation. Preview should leave mods unchanged. If testing Install, first make a disposable copy of the fixture. Never upload generated JARs from it.

## Saved hotbars

Import hotbar is separate and requires confirmation. The default source is the local Prism hacks instance. Browse for an NBT file if it is missing. This build accepts only the verified source schema, root DataVersion 4671, on 1.21.11. It checks uncompressed or gzip NBT. No version conversion. No world or player data is bundled.

If the target has no hotbar.nbt, import creates it. An identical file is skipped. A different file remains active. ModOrbit creates a unique hotbar-backup-…nbt and hotbar-import-…nbt next to it. To activate the import, close the game, rename the active file to an unused archival name and rename the candidate to hotbar.nbt. Retain the backup for restoration.

## Coverage and limits

inventory.json contains the complete source mapping, with URL, original filename, version, category and authors. Source counts are 12 FPS, 8 PvP, 41 QoL and 18 Hacks. Utility libraries default to QoL. These are editorial choices, editable before rebuilding. All means attempted coverage, not a guarantee of 79 downloads.

- 73 Modrinth links. The resolver canonicalizes slugs and IDs, filters by exact game and loader, honors required version IDs and declared incompatibilities, and requires a primary or sole JAR with SHA-512. Low On Fire is a resource ZIP and is skipped as a mod.
- Disabled Baritone standalone uses official cabaletta/baritone release wording, loader-specific standalone assets and GitHub SHA-256 or legacy checksums.txt SHA-1. Exact base versions never inherit patch releases. SHA-1 is weaker than SHA-256. Checksums are retrieved over HTTPS and are not signature verification.
- Disabled Meteor Client uses exact game-labelled Meteor Maven snapshots with SHA-256. Disabled Meteor+ uses MeteorClientPlus/MeteorPlus game-labelled GitHub releases with digests and requires Meteor. Older snapshots under unrelated numbering are not guessed.
- The active Baritone Meteor fork and disabled Baritone Controller lack a configured verified CurseForge feed. Disabled Meteor Rejects has no source URL. These three remain unresolved. No local binaries are redistributed or used as download substitutes.
- The GUI checks Mojang release metadata from 1.16 forward. The first exact upstream candidate is checked against Fabric manifests, including nested client JARs, aliases, version predicates, runtime versions, breaks and conflicts. Server libraries cannot satisfy client dependencies. Fabric caret follows the same-major rule even for 0.x. See [Fabric Loader operators](https://github.com/FabricMC/fabric-loader/blob/master/src/main/java/net/fabricmc/loader/api/metadata/version/VersionComparisonOperator.java).
- The resolver bypasses candidates with unavailable required pins. For an unpinned Modrinth root with an unsatisfied outer version requirement and one known provider version, it tries up to 12 alternative exact releases. It does not perform full dependency backtracking. Unverified ranges, conflicting pins, missing providers, metadata failures and unsupported formats can cause conservative skips. All detected provider versions must satisfy a requirement. It does not emulate Fabric's entire solver, overrides, runtime mixin interactions or arbitrary embedded code. Metadata and hashes do not guarantee safe behavior or a successful launch. Review upstream projects before running them.
- Requires network access to Mojang, Modrinth, GitHub and Meteor for the relevant lookups. Rate limits and network errors are reported. No credentials. A JAR is limited to 128 MiB. Publication uses a temporary file in the destination and a create-only hard link. Filesystems without hard links will fail safely. No overwrite, deletion of existing mods, or rollback of successful independent writes. Keep the target idle and re-preview after any error.
- The macOS app image is an unsigned local build. Windows and Linux are source/JAR targets without native testing. No Minecraft game launch was performed.

## Build and test

Use an existing full JDK 21 with javac, jar and jpackage. No third-party libraries. Start from a clean copy. The scripts compile, embed inventory.json and run the offline tests. To rebuild a native app image use a fresh output location or move your previous package aside.

| Host | JAR and fixtures | Native app image |
|---|---|---|
| macOS or Linux | sh build.sh | sh build.sh package |
| Windows cmd | build.cmd | build.cmd package |

Output is dist/ModOrbit.jar and optionally packages/ModOrbit.app on macOS or packages/ModOrbit on Linux and Windows. Build on each target OS/architecture. Run the .app, bin/ModOrbit on Linux or ModOrbit.exe on Windows. Signing, notarization and platform installers are outside this build.

Run the following from the project directory. Tests uses synthetic JARs offline. SlugTest, Live, Integration, Legacy and GuiTest contact live upstream services. Integration downloads, verifies, installs and rehashes in disposable directories with declared Fabric 0.20.1 and game Java 25.0.1. The FPS case instead uses 1.20 with Fabric 0.16.14 and Java 17.0.10. Legacy does the same for specific Baritone patches. GuiTest exercises All preview on a temporary copy of the synthetic 1.20 instance. The test harness never launches Minecraft.

```sh
java -cp dist/ModOrbit.jar Tests
java -cp dist/ModOrbit.jar SlugTest
java -cp dist/ModOrbit.jar Live 1.16 1.18 1.20 26.2
java -cp dist/ModOrbit.jar Integration FPS 1.16 1.18 1.20 26.2 1.21.11 26.4.1
java -cp dist/ModOrbit.jar Legacy
java -cp dist/ModOrbit.jar GuiTest
java -jar dist/ModOrbit.jar --smoke
```

## Review payload

Only the files in PAYLOAD.txt belong in the review folder. The JAR contains classes and inventory metadata. Exclude generated work, native packages, screenshots, logs, game data, hotbars and any downloaded mods. Use a fresh synthetic fixture for distribution.
