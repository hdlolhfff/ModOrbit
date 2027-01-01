# ModOrbit 5.6

ModOrbit previews and installs client mods into existing Minecraft Java Edition instances using Fabric, Forge, NeoForge or Quilt.

## Choosing a loader and importing preferences

ModOrbit detects OneClient and Prism instances. Browse can also read CurseForge and Modrinth pack metadata. A game folder with a recognized `options.txt` but no loader metadata supports imports only.

**Imports** opens automatically for non-Fabric packs. Choose **Import hotbar**, **Import settings** or **Import both**. Review the destination, especially for shared game folders. ModOrbit backs up files it replaces. Importing settings sets GUI Scale to 3× where supported. You can change it later in Minecraft’s Video Settings. Imports merge compatible Minecraft options and leave mod-specific configs alone. The three import buttons use the bundled preset directly. The original Minecraft 1.21.11 hotbar is included unchanged. Earlier releases get a converted copy with the same nine rows. Newer items and effects can be omitted or simplified. Later releases get the original file for Minecraft to upgrade. The separate file import under Tools is for manual use.

Switch to **Mods** for downloads. Preview checks release tags, loader manifests, dependencies and file hashes. The catalog version is a reference, and Activity shows which releases match your pack. Forge and NeoForge use separate manifests and version ranges. NeoForge also checks its language loader version against its Maven metadata. Quilt requires an explicit Quilt release tag and may have few verified matches. Unverifiable dependencies are skipped. Close Minecraft before installing. Non-Fabric mod installs leave settings and hotbars alone.

### Settings backups in 5.6

You can leave completed ModOrbit 2.x and 3.x backups in the game folder. On macOS and Windows, ModOrbit checks the older `recovery.txt` record and any files in `originals` before importing. Minecraft can change your preferences after the original import. Those changes do not invalidate the backup.

If an import stops with **Unresolved archive**, close Minecraft and other copies of ModOrbit. Keep the live files and the entire backup. An older backup with a `pending` folder may be unfinished. Compare `recovery.txt` with `originals` and the live files. For a newer backup, review `PLAN`, `original-N`, `exchange-N` and `COMPLETE`. Resolve any missing or conflicting files before retrying. ModOrbit leaves these folders intact.

## Getting started

Choose an instance in the sidebar, select categories and click **Preview & verify**. **Inventory** searches the bundled catalog. **Activity** shows the actual selection for your instance. **Tools** contains preset, options, settings copy, hotbar and managed mod actions.

**Open logs** shows local diagnostics in `~/Library/Logs/ModOrbit/`. Logs rotate at about 2 MiB with three previous files. Logs include mod filenames, task timing, errors and stack traces. Review them before sharing. No diagnostic files are uploaded. Repeated previews in one session can reuse hash-verified downloads. A new session starts with an empty cache.

On macOS, a separate process checks mods and uses the system HTTPS client for Modrinth archives. ModOrbit verifies each archive against its expected SHA-512 hash. Cancel stops the preview process. If the process exits unexpectedly or stops signalling for 12 seconds during preview, ModOrbit retries once in slower compatibility mode. If OneClient changes its database during a check, ModOrbit briefly retries the read. Installation always requires confirmation and never retries automatically. After an interrupted install, use **Preview & verify** again to check existing files before adding missing ones.

### Parallel installs

On Apple Silicon Macs and Windows x64, Install groups independent JARs by dependency order and writes up to five at once, depending on the Java heap limit. A mod waits for its providers to pass verification. ModOrbit checks the destination, game state and OneClient ownership before and after each group. Each file has an exclusive write and a separate SHA-512 readback. If a write fails, others in the same group may finish. Review the reported files and preview again before continuing.

### Local mod reuse

Preview and update checks still need internet access for release metadata. ModOrbit first checks the selected instance, then looks for missing archives in other OneClient clusters, the OneClient mod package cache, standard Minecraft, Prism, Modrinth and CurseForge mod folders, and the top level of Downloads. macOS may ask for access to Downloads. You can deny it and continue.

A matching filename or published size locates candidates, including renamed files when a size is available. Only the exact SHA-512 for the selected release is accepted, with the same archive and dependency checks as a download. Other instances stay untouched. Local files are staged in memory until you confirm Install. Activity lists the local reuse, session cache hits and successful downloads for this preview.

## Downloads

Choose a build from [GitHub Releases](https://github.com/hdlolhfff/ModOrbit/releases). On Apple Silicon, extract the ZIP and open the .app. On Windows x64, run the standalone EXE. Starting with 5.5, Windows requests administrator access at launch for mod, settings and hotbar operations. Confirm the publisher warning only after verifying the download. If you enter credentials for a different account, check the selected game folder before importing. Both include Java. The Mac app uses an ad-hoc signature and has no notarization. The EXE is unsigned. Compare your download with `SHA256SUMS.txt` before opening it.

1. Close Minecraft. Use **Refresh** to detect OneClient and Prism instances. Use **Browse** to select a OneClient data folder, its `clusters` folder, or an individual registered cluster. You can also browse to a Prism instance or supported modpack folder.
2. Select an instance and check **Game**, **Loader**, **Build**, **Game Java** and **Mods**. Confirm the Java version against your launcher.
3. Select **FPS**, **PvP**, **QoL** or **All**, then use **Preview & verify**. Review the destination, ready files and skips. ModOrbit stages candidate JARs in temporary storage. Only a confirmed **Install** writes JARs.
4. If the cluster, settings or files changed, refresh and preview again. Existing JARs are preserved. An identical verified active JAR can satisfy a dependency. Disabled JARs remain inactive.

## Automatic personal preset

The personal preset sets Minecraft GUI Scale to **3×**. You can change it in Video Settings after importing.

For supported, registered OneClient Fabric instances, **Install** applies the same saved preferences with **FPS**, **PvP**, **QoL**, combinations and **All**, even when all the mods are already installed. Check the destination in the confirmation. **A shared game folder affects every instance using it.** ModOrbit checks current settings after mod installation and backs up files before replacement. An incomplete preset does not undo installed mods.

In a fresh dedicated OneClient folder, Install can create a versioned `options.txt` using the built-in personal preset. Shared folders require an existing options file. Existing files get compatible changes with backups. For newly installed mods, repeat the preview and install after the game generates their config files. **Apply preset…** separately lets you review individual preferences for dedicated instances. Prism and standalone folders do not use the automatic OneClient preset.

Mod Loading Screen is excluded from all selections and new dependencies. If an older installation still has it, disable it in OneClient.

## Main options

Close Minecraft and choose **Main options…**. Without a selection this opens OneClient’s main `.minecraft/options.txt`. With a target selected, choose the main file or the instance’s settings. Shared OneClient clusters use the default or named shared game folder. Dedicated clusters, Prism and standalone targets use their own game folder. Launch the game once if its options file does not exist yet.

Search and edit values after the first colon or use **Import options…** to merge matching keys from another options file. Imports preserve the local version, display overrides, graphics backend, audio device and platform-specific preferences. Review the destination and changes before saving. ModOrbit saves the original in `modorbit-settings-backup-<id>/original-0` beside the options file. It refuses to replace a changed or redirected file. Values are plain Minecraft text and are not validated against each game version.

## OneClient

ModOrbit uses system SQLite and automatically detects `~/Library/Application Support/Polyfrost/OneClient` on macOS or `%APPDATA%\Polyfrost\OneClient` on Windows. It honors the configured data directory. It reads OneClient’s SQLite database in immutable mode and validates the cached Fabric launch profile. The database provides the registered folder, exact game version, loader and pinned build. Cluster display names and exported `.instance.json` files may differ from active settings.

Fabric Loader 0.15 or newer lets OneClient use `clusters\<registered folder>\mods`, including clusters with shared game directories. The Mods field shows that destination before preview. ModOrbit blocks overridden or redirected mods locations and older managed layouts. If the database has pending journal data, close OneClient before refreshing. [OneClient launch logic](https://github.com/Polyfrost/OneLauncher/blob/main/packages/oneclient_core/src/game/launch.rs) · [Fabric mods folder rules](https://github.com/Polyfrost/OneLauncher/blob/main/packages/oneclient_core/src/game/fabric.rs)

- Ornithe, vanilla and unrecognized loaders support imports only for recognized game versions.
- A cluster with incomplete setup or no pinned build can be previewed when there is exactly one verifiable cached launch profile. Complete setup and confirm the build in OneClient before installing.
- Game Java comes from the configured runtime when available. For automatic selection, ModOrbit uses the cached launch profile or OneClient’s bundle Java major.

## Update installed mods

Select an initialized OneClient Fabric cluster and click **Check for updates**. ModOrbit scans its active JARs, including mods outside the catalog. It identifies releases by their exact SHA-512 hash on Modrinth and checks the game version, loader, mod ID, and dependency requirements in both directions. Newer candidates must be stable releases with a strictly higher comparable Fabric manifest version. The report shows the original filename, old and new versions, verified upstream file and any reason for skipping. [Modrinth hash lookup](https://docs.modrinth.com/api/operations/versionsfromhashes/)

**Check for updates** currently produces a report only. Use OneClient to manage existing files.

- Disabled files, ambiguous or unknown releases, excluded projects, and OneClient-owned bundle or linked modpack entries stay in place. Use OneClient to update entries it manages as part of a pack or bundle. Independently identifiable mods in the same cluster can still update.
- Existing mods must satisfy the planned dependencies. The updater does not add dependencies, select prereleases, or search every combination of candidate versions. An uninspectable active JAR blocks the update because it may conflict.
- To recover manually after an interruption or a reported rollback failure, keep Minecraft and OneClient closed. `recovery.txt` lists the original hash, replacement hash and filename. Restore the matching file from `originals` to the same filename in `mods`. Restore only files still matching the recorded replacement hash so that newer changes are preserved. If an interrupted process left `.modorbit-update.lock`, remove it only after verifying no ModOrbit update is running and restoring any interrupted replacements.

### OneClient-managed bundles and packs

Use **Review OneClient-managed mods** to see the selected cluster ID, registered bundle and pack owners, override-lock claims, and known added-pack requirements. It reads the local ownership records and describes the OneClient route. Versions and available updates must be checked in OneClient. This review runs without starting the launcher or writing cluster files.

- For a published linked modpack, use the cluster’s **Settings → Modpack update** in OneClient. The separate OneClient CLI also offers `oneclient cluster <ID> modpack check` and `oneclient cluster <ID> modpack update`. The check reports an available pack release. Installing that release can change the pinned loader build, pack links, overrides, and files. Content errors can be reported after other files have changed. [OneClient linked-pack update](https://github.com/Polyfrost/OneLauncher/blob/de2305e/packages/oneclient_core/src/clusters/modpack.rs#L394-L476)
- For launcher-managed bundles, OneClient applies pending changes at launch. Its separate CLI provides `oneclient cluster <ID> bundle outdated` to list waiting changes and `oneclient cluster <ID> bundle update` to apply them. Apply can add, replace, or remove files and reports partial failures. It does not accept the preview as a fixed transaction. [OneClient bundle commands](https://github.com/Polyfrost/OneLauncher/blob/de2305e/packages/oneclient_cli/src/run/bundle.rs#L315-L365)
- Added packs have their own ownership and are listed separately in OneClient. Their recorded requirements may also protect JARs that another pack or the user originally installed. [OneClient added-pack ownership](https://github.com/Polyfrost/OneLauncher/blob/de2305e/packages/oneclient_content/src/modpacks/remove.rs#L141-L194)

ModOrbit keeps imported, linked, and bundled ownership with OneClient. The native commands do not expose a transaction or per-cluster rollback restoring both files and database ownership. A ModOrbit JAR backup cannot reverse those changes, and a OneClient export is an importable copy rather than a transactional restore. The Windows GUI installation does not include the separately distributed CLI. ModOrbit’s existing preview, backups, and rollback apply to independently verifiable JAR replacements.

## Catalog and validation

The inventory is a snapshot of all 168 JARs in the OneClient package cache, with 33 from `local` and 135 from `modrinth`. **All** checks all three categories regardless of OneClient ownership. Required dependencies can cross categories. The installer preserves existing files. The separate update tool still leaves replacement of launcher-owned JARs to OneClient.

Preview checks Mojang release metadata and resolves 166 projects on Modrinth. For Fabric 26.4.1, a release without the exact game tag can also be evaluated if its Modrinth version ID and SHA-512 match the OneClient 26.4.1 bundle. Auto Text and Better Cloaks use the exact GitHub releases and SHA-512 hashes from the matching Fabric bundles for 1.21.1, 1.21.11, 26.1.2, 26.2, 26.3 and 26.4.1. It verifies candidate JARs with SHA-512 and checks Fabric manifests, including nested client JARs, dependency versions, conflicts, and active files in the destination. It conservatively skips unresolved candidates. Minecraft startup remains the final compatibility check.

Mojang and Modrinth lookups require network access. Downloads are limited to 128 MiB per JAR. Installation uses create-only hard links, so the destination filesystem must support them.

### Saved hotbars

Personal builds include the 1.21.11 hotbar directly in the app. The build scripts include `presets/1.21.11/hotbar.nbt` when present. This file is intentionally ignored by Git. The [release workflow](.github/workflows/version-5.yml) takes the asset ID and SHA-256 of a previous Mac release ZIP. It checks the ZIP, then uses the same bundled 1.21.11 hotbar for both macOS and Windows. For 5.6 the source was the published 5.5 ZIP. Keep any custom builds private if your saved items include personal text, profiles or commands. Options are built from the reviewed `PersonalPreset` values. Raw launcher files and server history are excluded. A local `modorbit-hotbars/<game>/hotbar.nbt` overrides the bundled hotbar. For releases without a bundled hotbar the app falls back to OneClient’s main `.minecraft/hotbar.nbt` if compatible.

The hotbar must have the target release’s DataVersion. ModOrbit skips an unavailable or incompatible source, keeps an identical copy and backs up a different destination before replacing it. The separate **Import hotbar** action for dedicated folders keeps a different existing hotbar active and saves the candidate separately.

## Build

The `VERSION` file supplies the app version, native package metadata and the number displayed on both launcher icons. The release workflow checks the packaged icons against that version.

Use JDK 25 and Python 3.11 or newer on the target OS. The first build fetches checksum-pinned dependencies from Maven Central. Build outputs are platform-specific. Run these commands from the repository root.

- Apple Silicon macOS — `bash build.sh package` produces `packages/ModOrbit.app`. Specify a fresh destination after `package` for a rebuild.
- Windows x64 — `build.cmd package` from an x64 Visual Studio developer prompt produces `dist/Mod-Orbit-Version-5.6.exe`. Requires Visual C++ tools, Windows SDK and Python 3.11 or newer. See the [release workflow](.github/workflows/version-5.yml).

Omit `package` for just `dist/ModOrbit.jar`. Include `--enable-native-access=ALL-UNNAMED` when running a JAR directly. The packaging commands do not run runtime or Minecraft compatibility tests.
