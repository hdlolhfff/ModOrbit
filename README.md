# ModOrbit 5.0

ModOrbit previews and installs client mods into existing Minecraft Java Edition Fabric instances.

## Run ModOrbit

Download the [5.0 release](https://github.com/hdlolhfff/ModOrbit/releases/tag/5.0). On Apple Silicon, extract the ZIP and open the .app. On Windows x64, run the standalone EXE. Both include Java. The Mac app uses an ad-hoc signature and has no notarization. The EXE is unsigned. Compare your download with `SHA256SUMS.txt` before opening it.

1. Close Minecraft. Use **Refresh** to detect OneClient and Prism instances. Use **Browse** to select a OneClient data folder, its `clusters` folder, or an individual registered cluster. You can also browse to a Prism instance or standalone Fabric game folder.
2. Select an instance and check **Game**, **Loader**, **Build**, **Game Java** and **Mods**. For a standalone Fabric folder, enter the exact game release, Fabric Loader build and game Java version from the launcher.
3. Select **FPS**, **PvP**, **QoL** or **All**, then use **Preview & verify**. Review the destination, ready files and skips. ModOrbit stages candidate JARs in temporary storage. Only a confirmed **Install** writes JARs.
4. If the cluster, settings or files changed, refresh and preview again. Existing JARs are preserved. An identical verified active JAR can satisfy a dependency. Disabled JARs remain inactive.

## Automatic personal preset

For supported, registered OneClient Fabric instances, **Install** applies the same saved preferences with **FPS**, **PvP**, **QoL**, combinations and **All**, even when all the mods are already installed. Check the destination in the confirmation. **A shared game folder affects every instance using it.** ModOrbit checks current settings after mod installation and backs up files before replacement. An incomplete preset does not undo installed mods.

Launch Minecraft once and close it to generate options and mod configuration files. ModOrbit changes recognized, compatible entries in existing files. Missing keys, unsupported formats and protected pack settings stay untouched. For newly installed mods, repeat the preview and install after they generate their files. **Apply preset…** separately lets you review individual preferences for dedicated instances. Prism and standalone folders do not use the automatic OneClient preset.

Mod Loading Screen is excluded from all selections and new dependencies. If an older installation still has it, disable it in OneClient.

## Main options

Close Minecraft and choose **Main options…**. Without a selection this opens OneClient’s main `.minecraft/options.txt`. With a target selected, choose the main file or the instance’s settings. Shared OneClient clusters use the default or named shared game folder. Dedicated clusters, Prism and standalone targets use their own game folder. Launch the game once if its options file does not exist yet.

Search and edit values after the first colon or use **Import options…** to merge matching keys from another options file. Imports preserve the local version, display overrides, graphics backend, audio device and platform-specific preferences. Review the destination and changes before saving. ModOrbit keeps a sibling `options-<id>.bak` and refuses to replace a changed or redirected file. Values are plain Minecraft text and are not validated against each game version.

## OneClient

ModOrbit uses system SQLite and automatically detects `~/Library/Application Support/Polyfrost/OneClient` on macOS or `%APPDATA%\Polyfrost\OneClient` on Windows. It honors the configured data directory. It reads OneClient’s SQLite database in immutable mode and validates the cached Fabric launch profile. The database provides the registered folder, exact game version, loader and pinned build. Cluster display names and exported `.instance.json` files may differ from active settings.

Fabric Loader 0.15 or newer lets OneClient use `clusters\<registered folder>\mods`, including clusters with shared game directories. The Mods field shows that destination before preview. ModOrbit blocks overridden or redirected mods locations and older managed layouts. If the database has pending journal data, close OneClient before refreshing. [OneClient launch logic](https://github.com/Polyfrost/OneLauncher/blob/main/packages/oneclient_core/src/game/launch.rs) · [Fabric mods folder rules](https://github.com/Polyfrost/OneLauncher/blob/main/packages/oneclient_core/src/game/fabric.rs)

- Ornithe and other non-Fabric loaders are visible with an availability message.
- A cluster with incomplete setup or no pinned build can be previewed when there is exactly one verifiable cached launch profile. Complete setup and confirm the build in OneClient before installing.
- Game Java comes from the configured runtime when available. For automatic selection, ModOrbit uses the cached launch profile or OneClient’s bundle Java major.

## Update installed mods

Select an initialized OneClient Fabric cluster and click **Check for updates**. ModOrbit scans its active JARs, including mods outside the catalog. It identifies releases by their exact SHA-512 hash on Modrinth and checks the game version, loader, mod ID, and dependency requirements in both directions. Newer candidates must be stable releases with a strictly higher comparable Fabric manifest version. The report shows the original filename, old and new versions, verified upstream file and any reason for skipping. [Modrinth hash lookup](https://docs.modrinth.com/api/operations/versionsfromhashes/)

Use **Apply updates** after reviewing the report. Close Minecraft and OneClient first. ModOrbit rechecks the cluster, backs up the originals under `<cluster>\modorbit-backup-<id>\originals`, and replaces each approved JAR atomically under the same filename. Keeping the filename lets OneClient recognize the replacement when it resyncs. A failed batch rolls back completed replacements. The backup remains available after success or failure. [OneClient replacement handling](https://github.com/Polyfrost/OneLauncher/blob/main/packages/oneclient_core/src/game/shared_dir.rs#L1373-L1440)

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

The automatic preset looks under the OneClient data directory for `modorbit-hotbars/<game>/hotbar.nbt` first, then uses `.minecraft/hotbar.nbt` if there is no version-specific file. For example, place a local 1.21.1 save in `modorbit-hotbars/1.21.1/hotbar.nbt`. Only use saves you trust. No personal NBT files are distributed.

The hotbar must have the target release’s DataVersion. ModOrbit skips an unavailable or incompatible source, keeps an identical copy and backs up a different destination before replacing it. The separate **Import hotbar** action for dedicated folders keeps a different existing hotbar active and saves the candidate separately.

## Build

Use JDK 25 on the target OS. Build outputs are platform-specific. Run these commands from the repository root.

- Apple Silicon macOS — `bash build.sh package` produces `packages/ModOrbit.app`. Specify a fresh destination after `package` for a rebuild.
- Windows x64 — `build.cmd package` from an x64 Visual Studio developer prompt produces `dist/Mod-Orbit-Version-5.0.exe`. Requires Visual C++ tools, Windows SDK and Python 3.11 or newer. See the [Windows workflow](.github/workflows/version-5.yml).

Omit `package` for just `dist/ModOrbit.jar`. Include `--enable-native-access=ALL-UNNAMED` when running a JAR directly. The packaging commands do not run runtime or Minecraft compatibility tests.
