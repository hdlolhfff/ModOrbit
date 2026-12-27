## Mod-Orbit-Version-5.3

- Install up to five independent mods at once, depending on available Java memory. ModOrbit verifies each group before installing mods that depend on it.
- Reuse matching local JARs from launcher folders, caches and Downloads after verifying the selected release and SHA-512 hash.
- Browse the redesigned inventory and activity views, and open local diagnostic logs from the toolbar.
- On Mac, preview runs in a separate process in compatibility mode. A stalled preview can retry once. Installations never restart automatically.

### Downloads

- **Apple Silicon Mac** — Extract `Mod-Orbit-Version-5.3-macOS-arm64.zip` and open the app. It is ad-hoc signed and unnotarized.
- **Windows x64** — Run `Mod-Orbit-Version-5.3.exe`. It is unsigned.

Both downloads include Java, the personal settings preset and the Minecraft 1.21.11 saved hotbar. The source archives omit the personal hotbar. Keep the personalized builds private.

Close Minecraft before installing. Check the destination in **Preview & verify**. Every selection applies compatible settings and a matching hotbar to supported OneClient instances on confirmation. Shared folders affect every instance using them. ModOrbit backs up replaced settings and hotbars.

An existing preview regression test for a late version pin still fails when a blocked release is rejected. Check the preview for skipped mods. Minecraft gameplay compatibility has not been verified for every combination.
