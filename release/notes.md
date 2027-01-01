## ModOrbit 5.6

- Fixed the “Unresolved archive” error on macOS and Windows when an older, completed settings or hotbar backup has `recovery.txt` instead of `PLAN`. You can leave those backups in place and retry the import.
- ModOrbit verifies the old backup records and saved originals without changing them. Subsequent changes to Minecraft settings are fine.
- Interrupted imports and damaged backups still stop the operation. The error now points to the relevant files and no longer suggests looking for a backup that was never started.
- Updated the Mac and Windows launcher icons to display 5.6. If your 5.6 icon says 5.5, download the refreshed build and replace the earlier copy.

### Downloads

- **Apple Silicon Mac** — Extract `Mod-Orbit-Version-5.6-macOS-arm64.zip` and open the app. It is ad-hoc signed and unnotarized.
- **Windows x64** — Run `Mod-Orbit-Version-5.6.exe`. The EXE is unsigned and requests administrator access. Check the selected instance if you use a different Windows account.

Both downloads include Java and the same built-in hotbar as 5.5. The source archives omit the hotbar. Verify downloads with `SHA256SUMS.txt` before opening them.

Close Minecraft before importing and check the destination. Changes to a shared game folder affect every instance using it.
