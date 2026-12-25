# ModOrbit

ModOrbit previews and installs client mods into existing Minecraft Java Edition Fabric instances.

## Run the portable Windows app

Extract the x64 ZIP and run `ModOrbit\ModOrbit.exe`. Keep its folder together. The app includes its own Java runtime. Windows 10 or 11 supplies SQLite for reading OneClient metadata.

1. Close Minecraft. Use **Refresh** to detect OneClient and Prism instances. Use **Browse** to select a OneClient data folder, its `clusters` folder, or an individual registered cluster. You can also browse to a Prism instance or standalone Fabric game folder.
2. Select an instance and check **Game**, **Loader**, **Build**, **Game Java** and **Mods**. For a standalone Fabric folder, enter the exact game release, Fabric Loader build and game Java version from the launcher.
3. Select **FPS**, **PvP**, **QoL** or **All**, then use **Preview & verify**. Review the destination, ready files and skips. ModOrbit stages candidate JARs in temporary storage. Only a confirmed **Install** writes JARs.
4. If the cluster, settings or files changed, refresh and preview again. Existing files are preserved. An identical verified active JAR can satisfy a dependency. Disabled JARs remain inactive.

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

The bundled inventory is a snapshot of 31 independently imported mods across FPS, PvP and QoL. It excludes OneClient bundles, including AutoText and BetterCloaks. All selects the entire snapshot. Preview resolves compatible releases from Modrinth for the chosen game version. It does not copy cached files or rescan the package cache.

Only inventory projects can be downloaded during installation, including dependencies across groups. On every launcher, dependencies outside the inventory (such as Sodium or Fabric API) must already be active and match a compatible release by SHA-512. If a requirement is missing, enable it through the launcher and preview again. The separate update checker still covers independently installed mods outside the inventory.

Preview checks Mojang release metadata and exact Modrinth game and loader tags. It verifies candidate JARs with SHA-512 and checks Fabric manifests, including nested client JARs, dependency versions, conflicts, and active files in the destination. It conservatively skips unresolved candidates. Minecraft startup remains the final compatibility check.

Mojang and Modrinth lookups require network access. Downloads are limited to 128 MiB per JAR. Installation uses create-only hard links, so the destination filesystem must support them.

### Saved hotbars

**Import hotbar** accepts an NBT file you choose. It checks DataVersion 4671 and requires Minecraft 1.21.11. OneClient targets need a dedicated game folder. If a different hotbar is already present, it stays active and ModOrbit saves a backup and a separate candidate.

## Build and test

Use a full JDK 25 with `javac`, `jar` and `jpackage`. Set `JAVA_HOME` to an existing JDK outside your PATH. The build uses only standard JDK tools.

| Host | Build the JAR and run offline tests | Also build a portable app image |
| --- | --- | --- |
| Windows cmd | `build.cmd` | `build.cmd package` |
| macOS or Linux | `sh build.sh` | `sh build.sh package` |

The JAR is written to `dist/ModOrbit.jar`. The app image goes under `packages`. An optional second argument after `package` specifies a different app-image destination. Use a fresh destination for a rebuild and build on the target OS and architecture. On Windows, zip the complete resulting `ModOrbit` directory.

```sh
java --enable-native-access=ALL-UNNAMED -jar dist/ModOrbit.jar
java --enable-native-access=ALL-UNNAMED -jar dist/ModOrbit.jar --smoke
java -cp dist/ModOrbit.jar Tests
java -cp dist/ModOrbit.jar SlugTest
```

`Tests` uses synthetic data and disposable files, including the update planner, backup and rollback. `SlugTest` and `Live` check upstream metadata. `GuiTest` and `Integration` download candidate mods to temporary directories. `GuiTest` previews a disposable Prism instance, and `Integration` tests installation and rehashing in disposable directories.

For an isolated manual test, browse to `fixtures/gui-1.20`. It contains synthetic Prism metadata and a sentinel file. Use a disposable copy of the fixture for install tests.

For the end-to-end Windows update fixture, use an existing Python 3 to create a disposable OneClient registry and then run the test against that exact directory. The feed is synthetic.

```bat
python fixtures\oneclient-update\setup.py work\oneclient-update-e2e
java --enable-native-access=ALL-UNNAMED -cp dist\ModOrbit.jar UpdateTests "work\oneclient-update-e2e\clusters\Disposable Fabric"
```
