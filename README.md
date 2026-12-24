# ModOrbit 3.2

ModOrbit previews and installs client mods into existing Minecraft Java Edition instances with Fabric, Forge, or NeoForge, starting at Minecraft 1.16 where the loader is available.

## Run on macOS

On Apple silicon, extract `ModOrbit-3.2-macOS-arm64.zip` and open `ModOrbit.app`. The app includes its Java runtime and uses macOS SQLite. It is ad hoc signed and has no Apple notarization. macOS may require approval in System Settings → Privacy & Security. Verify the archive against the release checksum first.

OneClient can stay open during discovery, preview, installation and updates. Close Minecraft before changing files. ModOrbit checks `~/Library/Application Support/Polyfrost/OneClient` and follows the configured data directory. Prism instances are discovered under `~/Library/Application Support/PrismLauncher/instances`. Use Browse for custom locations.

## Run on Windows x64

Run `ModOrbit-3.2-Standalone-Windows-x64.exe`. The launcher extracts the app to a temporary folder and removes it when the app closes. The app includes its own Java runtime. Windows 10 or 11 supplies SQLite for reading OneClient metadata.

## Select an instance and install mods

1. Close Minecraft. Use **Refresh** to detect OneClient and Prism instances. Use **Browse** to select a OneClient data folder, its `clusters` folder, or an individual registered cluster. You can also browse to a Prism instance or standalone Fabric game folder.
2. Select an instance and check **Game**, **Loader**, **Build**, **Game Java** and **Mods**. For a standalone Fabric folder, enter the exact game release, Fabric Loader build and game Java version from the launcher.
3. Select **FPS**, **PvP**, **QoL** or **All**, then use **Preview & verify**. Review the destination, ready files and skips. ModOrbit stages candidate JARs in temporary storage. Only a confirmed **Install** writes JARs or game settings.
4. If the cluster, settings or files changed, refresh and preview again. Existing files are preserved. An identical verified active JAR can satisfy a dependency. Disabled JARs remain inactive.

## OneClient

Refresh reports separate OneClient and Prism counts. The dropdown shows verified clusters first, then incomplete and unsupported entries. If the database cannot be read, exported `.instance.json` files provide display labels only. Reopen OneClient to finish setup and refresh after it finishes saving. A displayed entry is not permission to install.

On macOS the legacy settings directory is `~/Library/Application Support/org.Polyfrost.OneClient`. On Windows the standard roaming location takes priority here, with `%LOCALAPPDATA%\Polyfrost\OneClient\data` as a legacy fallback. An absolute `data_dir` moves the registry and clusters. For custom roots use Browse.

OneClient's registry supplies the exact loader and game, independent of display names. Only a verified cached profile and initialized, pinned cluster can authorize installation. Dedicated and isolated clusters use the cluster root. Shared clusters use `.minecraft` or the named `shared/<group>` directory. A missing, linked or unsupported game directory blocks writes. A shared game folder can affect multiple clusters. A manually selected standalone Fabric game directory requires explicit confirmation.


On Windows, ModOrbit looks for `%APPDATA%\Polyfrost\OneClient` and honors the configured data directory. It reads OneClient’s SQLite database using read-only SQLite snapshots and validates the cached Fabric launch profile. The database provides the registered folder, exact game version, loader and pinned build. Cluster display names and exported `.instance.json` files may differ from active settings.

Fabric Loader 0.15 or newer lets OneClient use `clusters\<registered folder>\mods`, including clusters with shared game directories. The Mods field shows that destination before preview. ModOrbit blocks overridden or redirected mods locations and older managed layouts. ModOrbit reads committed changes from the write-ahead log. If OneClient holds an exclusive lock, wait for it to finish saving and refresh. Avoid launching or editing the selected instance while ModOrbit writes files. [OneClient launch logic](https://github.com/Polyfrost/OneLauncher/blob/main/packages/oneclient_core/src/game/launch.rs) · [Fabric mods folder rules](https://github.com/Polyfrost/OneLauncher/blob/main/packages/oneclient_core/src/game/fabric.rs)

- Forge and NeoForge use the verified dedicated or isolated game directory for mods. OneClient Forge-family clusters that swap a shared mods directory, unavailable loader builds, and loaders such as Ornithe show an availability message.
- A cluster with incomplete setup or no pinned build can be previewed when there is exactly one verifiable cached launch profile. Complete setup and confirm the build in OneClient before installing.
- Game Java comes from the configured runtime when available. For automatic selection, ModOrbit uses the cached launch profile or OneClient’s bundle Java major.

## Linked mods

ModOrbit reads direct symbolic links in a registered OneClient cluster when they point to regular JARs under that installation's `metadata/packages/mods` directory. It inspects independent temporary copies, including declared nested mods. Linked files still count for filename, mod ID, dependency and conflict checks. Preview records the link destination and SHA-512 hash and checks again before installation or updates.

Use OneClient to update linked files. Symbolic links, hard links and files with unknown link counts are read-only to the updater. An active broken, redirected, external or uninspectable link blocks changes. Repair it in OneClient and refresh. Disabled JARs remain inactive. The installed file inspection limit is 512 MiB per JAR. The download limit remains 128 MiB.

When a preset finds protected active mods, it preserves existing hotbars and options. It can still offer missing compatible defaults. Review the file list before confirming.

## Bundled game settings

FPS, PvP, QoL and All automatically include the bundled `hotbar.nbt` and include `options.txt` when compatible. Preview lists both files under the game folder, which can differ from the mods folder in OneClient. If a OneClient folder is shared, review that destination before confirming. ModOrbit backs up any file it replaces under `<game folder>/modorbit-settings-backup-*/originals`. An interrupted or failed settings batch can be recovered using its `recovery.txt`. Identical files stay in place.

The Desktop files are from Minecraft 1.21.11 (DataVersion 4671). On older releases, preview warns that the bundled hotbar uses newer item data that may fail to load or display correctly. ModOrbit installs the exact hotbar bytes and skips `options.txt`, preserving the instance's options. Minecraft can upgrade the bundled formats on newer supported releases. [Minecraft item-stack format change](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-20-5)

## Update installed mods

Select an initialized OneClient Fabric cluster and click **Check for updates**. ModOrbit scans its active JARs, including mods outside the catalog. It identifies releases by their exact SHA-512 hash on Modrinth and checks the game version, loader, mod ID, and dependency requirements in both directions. Newer candidates must be stable releases with a strictly higher comparable Fabric manifest version. The report shows the original filename, old and new versions, verified upstream file and any reason for skipping. [Modrinth hash lookup](https://docs.modrinth.com/api/operations/versionsfromhashes/)

Use **Apply updates** after reviewing the report. Close Minecraft first. OneClient can stay open. Keep the selected instance idle. ModOrbit rechecks the cluster, backs up the originals under `<cluster>\modorbit-backup-<id>\originals`, and replaces each approved JAR atomically under the same filename. Keeping the filename lets OneClient recognize the replacement when it resyncs. A failed batch rolls back completed replacements. The backup remains available after success or failure. [OneClient replacement handling](https://github.com/Polyfrost/OneLauncher/blob/main/packages/oneclient_core/src/game/shared_dir.rs#L1373-L1440)

- Disabled files, ambiguous or unknown releases, excluded projects, and OneClient-owned bundle or linked modpack entries stay in place. Use OneClient to update entries it manages as part of a pack or bundle. Independently identifiable mods in the same cluster can still update.
- Existing mods must satisfy the planned dependencies. The updater does not add dependencies, select prereleases, or search every combination of candidate versions. An uninspectable active JAR blocks the update because it may conflict.
- To recover manually after an interruption or a reported rollback failure, keep Minecraft and OneClient closed. `recovery.txt` lists the original hash, replacement hash and filename. Restore the matching file from `originals` to the same filename in `mods`. Restore only files still matching the recorded replacement hash so that newer changes are preserved. If an interrupted process left `.modorbit-update.lock`, remove it only after verifying no ModOrbit update is running and restoring any interrupted replacements.

### OneClient-managed bundles and packs

Use **Review OneClient-managed mods** to see the selected cluster ID, registered bundle and pack owners, override-lock claims, and known added-pack requirements. It reads the local ownership records and describes the OneClient route. Versions and available updates must be checked in OneClient. This review runs without starting the launcher or writing cluster files.

- For a published linked modpack, use the cluster’s **Settings → Modpack update** in OneClient. The separate OneClient CLI also offers `oneclient cluster <ID> modpack check` and `oneclient cluster <ID> modpack update`. The check reports an available pack release. Installing that release can change the pinned loader build, pack links, overrides, and files. Content errors can be reported after other files have changed. [OneClient linked-pack update](https://github.com/Polyfrost/OneLauncher/blob/de2305e/packages/oneclient_core/src/clusters/modpack.rs#L394-L476)
- For launcher-managed bundles, OneClient applies pending changes at launch. Its separate CLI provides `oneclient cluster <ID> bundle outdated` to list waiting changes and `oneclient cluster <ID> bundle update` to apply them. Apply can add, replace, or remove files and reports partial failures. It does not accept the preview as a fixed transaction. [OneClient bundle commands](https://github.com/Polyfrost/OneLauncher/blob/de2305e/packages/oneclient_cli/src/run/bundle.rs#L315-L365)
- Added packs have their own ownership and are listed separately in OneClient. Their recorded requirements may also protect JARs that another pack or the user originally installed. [OneClient added-pack ownership](https://github.com/Polyfrost/OneLauncher/blob/de2305e/packages/oneclient_content/src/modpacks/remove.rs#L141-L194)

ModOrbit keeps imported, linked, and bundled ownership with OneClient. The native commands do not expose a transaction or per-cluster rollback restoring both files and database ownership. A ModOrbit JAR backup cannot reverse those changes, and a OneClient export is an importable copy rather than a transactional restore. The Windows GUI installation does not include the separately distributed CLI. ModOrbit’s existing preview, backups, and rollback apply to independently verifiable JAR replacements.

## Forge and NeoForge

Launch metadata must agree with the selected loader and exact game release. NeoForge is unavailable before 1.20.1. Older NeoForge JARs can use legacy `mods.toml`; modern NeoForge requires `neoforge.mods.toml`. ModOrbit matches both the Modrinth tags and the JAR descriptor, then checks client dependencies and Maven ranges against the selected game, provider mods and the loader. The Forge-family verifier supports JavaFML and low-code metadata and skips unrecognized language loaders, feature constraints, and Maven version expressions it cannot safely compare. Where a cached language-loader version is unavailable, the JAR is skipped if that version is required. Minecraft's loader remains responsible for loading the mods. [Forge mod metadata](https://docs.minecraftforge.net/en/1.20.x/gettingstarted/modfiles/) · [NeoForge mod metadata](https://docs.neoforged.net/docs/gettingstarted/modfiles/)

## Catalog and validation

Inventory contains 61 entries across FPS, PvP and QoL. All requests those entries. Required dependencies can cross groups. Low On Fire is a resource pack and is skipped by the mod installer.

Preview checks Mojang release metadata and exact Modrinth game and loader tags. It verifies candidate JARs with SHA-512 and checks the selected loader's manifests, including supported nested JARs, dependency versions, conflicts, and active files in the destination. It conservatively skips unresolved candidates. Minecraft startup remains the final compatibility check.

Mojang and Modrinth lookups require network access. Downloads are limited to 128 MiB per JAR. Installation uses create-only hard links, so the destination filesystem must support them.

### Saved hotbars

**Import hotbar** accepts an NBT file you choose. It checks DataVersion 4671 and requires Minecraft 1.21.11. OneClient targets need a dedicated game folder. If a different hotbar is already present, it stays active and ModOrbit saves a backup and a separate candidate.

## Build and test

Use a full JDK 25 with `javac`, `jar` and `jpackage`. To package, set `MODORBIT_DEFAULTS_DIR` to a private folder containing the reviewed game files. Set `JAVA_HOME` to an existing JDK outside your PATH. The build uses only standard JDK tools.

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

On macOS, run `sh ci/test-macos.sh` with JDK 25 and Python 3 to exercise OneClient updates and all three loaders in an isolated home. The script uses generated game settings. For distribution, verify the private settings archive with `python3 ci/prepare-defaults.py work/defaults --reviewed-zip /path/to/defaults.zip`, then run `MODORBIT_DEFAULTS_DIR=work/defaults sh build.sh package`. Keep those files out of source control. Archive the native app with `ditto -c -k --keepParent packages/ModOrbit.app ModOrbit-3.2-macOS-arm64.zip` on Apple silicon.

For the end-to-end Windows update fixture, use an existing Python 3 to create a disposable OneClient registry and then run the test against that exact directory. The feed is synthetic.

```bat
python fixtures\oneclient-update\setup.py work\oneclient-update-e2e
java --enable-native-access=ALL-UNNAMED -cp dist\ModOrbit.jar UpdateTests "work\oneclient-update-e2e\clusters\Disposable Fabric"
```


BadOptimizations is excluded from the catalog, dependency resolution, and the OneClient updater. Preview reports when a required dependency is excluded. Existing user-installed copies stay in place.

## Historical Windows 2.2 Actions review build

These instructions apply to the 2.2 tag.

**Build and verify ModOrbit 2.2 Windows x64** runs unit and GUI tests on disposable instances, builds the ZIP and standalone EXE, and smoke-tests both without Java on `PATH`. It uses the hosted Windows image's JDK 25, Python, and Visual Studio x64 tools. The workflow has read-only repository contents access and uploads packages to Actions artifacts with seven-day retention.

- A push to `release/2.2` automatically builds with synthetic settings. A manual run with both personal input fields left at their defaults does the same. The artifact is `ModOrbit-2.2-Windows-x64-fixture` and its two packages carry the `-fixture` suffix.
- GitHub requires this workflow file on the repository's default branch before a manual run can target the review branch. The separate personal branch workflow below works while the default branch lacks this file. [GitHub manual workflow requirements](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)
- For a manual build with the exact Desktop defaults, review who has access to the private repository before uploading the input. Supply the numeric ID of a release asset that the workflow can read in `hdlolhfff/ModOrbit`. The asset must be a ZIP containing only `hotbar.nbt` and `options.txt` at its root. Enable personal-data approval in the manual run. The runner checks both files against the reviewed hashes and creates `ModOrbit-2.2-Windows-x64.zip`, `ModOrbit-2.2-Standalone-Windows-x64.exe`, and `SHA256SUMS.txt` in the `ModOrbit-2.2-Windows-x64` Actions artifact. Signed-in users with repository read access can download the resulting packages while the artifact is retained. [GitHub artifact access](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts)

### Branch-only personal build

1. Push the reviewed commit to `release/2.2` and wait for its fixture push run to succeed.
2. In the original private repository, create the `modorbit-personal-2-2` Actions environment. Set its deployment branch policy to **Selected branches and tags** and allow only the branch `release/2.2-personal`. Private repository environments require a supported GitHub plan. [GitHub environment requirements](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments)
3. Place the reviewed two-file ZIP on a readable release in the same private repository. Set the environment secret `MODORBIT_PERSONAL_DEFAULTS_ASSET_ID` to the asset's numeric ID. Repository readers can access a published private release's assets for as long as the assets remain attached. The environment secret contains only the ID.
4. Push the **same commit** to `release/2.2-personal`. The personal workflow verifies the successful fixture run for that commit before the environment job starts. Missing inputs, a private-repository check failure, or a digest mismatch stop the workflow. The package build verifies both embedded files match its inputs byte for byte by SHA-256.
5. Download `ModOrbit-2.2-Windows-x64` from the personal run. It contains the portable ZIP, the standalone EXE and `SHA256SUMS.txt`. The artifact is available to signed-in repository readers for one day. The input release asset has its own lifetime and the workflow leaves it in place. Both packages contain the reviewed settings. The older-version options skip applies at install time.
- The exact Desktop inputs are excluded from Git. Their options include a last-server preference, and the hotbar includes custom item names and component data. Anyone who can download the personal build can extract these bytes. Use the fixture-only build until the intended recipients and input asset are approved.
