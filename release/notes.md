## ModOrbit 5.5

- Windows now asks for administrator access when you open the standalone EXE. Approve the prompt to run mod checks, installs and imports. Check the selected instance if you enter credentials for a different Windows account.
- Fixed a Windows issue that could leave an existing settings or hotbar file unreadable after replacement. ModOrbit now stages the replacement beside the live file so Windows applies the correct folder permissions. Backups remain private.
- If a previous import stopped with a permissions error, preserve its backup folder and review the original and live files before retrying. This update prevents new failures and leaves earlier backups intact.

### Downloads

- **Apple Silicon Mac** — Extract `Mod-Orbit-Version-5.5-macOS-arm64.zip` and open the app. It is ad-hoc signed and unnotarized.
- **Windows x64** — Run `Mod-Orbit-Version-5.5.exe`. It is unsigned.

Both downloads include Java, the personal settings preset and the saved hotbar. The source archives omit the personal hotbar. Keep these personalized builds private. Use `SHA256SUMS.txt` to verify the downloads.

Close Minecraft first and review the destination before confirming. ModOrbit backs up settings and hotbars it replaces. Shared folders affect every instance using them. Mod previews cannot guarantee in-game compatibility.
