## Mod-Orbit-Version-5.3.1

GitHub tag `6.0` contains ModOrbit **5.3.1** for both platforms.

- Faster Mac previews use the system HTTPS client for Modrinth downloads and verify each archive by SHA-512. A stalled preview can retry once in compatibility mode.
- ModOrbit retries a database read when OneClient changes its records during verification. It never automatically repeats an installation.
- Fixed a dependency check that could reject a compatible release when another mod required an exact version.
- Install up to five independent mods at once. ModOrbit verifies each group before installing dependent mods.

### Downloads

- **Apple Silicon Mac** — Extract `Mod-Orbit-Version-5.3.1-macOS-arm64.zip` and open the app. It is ad-hoc signed and unnotarized.
- **Windows x64** — Run `Mod-Orbit-Version-5.3.1.exe`. It is unsigned.

Both downloads include Java, the personal settings preset and the Minecraft 1.21.11 saved hotbar. The source archives omit the personal hotbar. Keep the personalized builds private.

Close Minecraft before installing. Check the destination in **Preview & verify**. Every selection applies compatible settings and a matching hotbar to supported OneClient instances on confirmation. Shared folders affect every instance using them. ModOrbit backs up replaced settings and hotbars.

Review the preview for skipped mods. Minecraft gameplay compatibility has not been verified for every combination.
