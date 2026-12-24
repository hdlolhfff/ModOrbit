# ModOrbit 3.2 standalone Windows x64 EXE

The standalone launcher embeds every file from the reviewed `ModOrbit-3.2-Windows-x64.zip`, including the native jpackage launcher, the app JAR and its Java runtime. The wrapper is a native Windows x64 executable. It requests the caller's privileges and uses the standard Windows system libraries, including the Compression API and CNG. It has no installer or runtime download. The app's usual online mod lookups still run when requested in ModOrbit.

Each launch verifies the embedded package SHA-256 and the complete entry table before extracting. It creates its own randomly named `ModOrbit-…` folder under the Windows temporary directory on a volume with file permissions. The directory grants access to the current Windows account and SYSTEM. Extraction uses create-new files, rejects unsafe and conflicting paths, and never reuses an existing extraction directory. It starts the bundled launcher by absolute path, waits for it to exit, and removes the files and directories it created. It doesn't keep a persistent cache. Forced termination, reboot, or files held open by another process can leave a temporary directory behind. Remove such a directory only after its copy of ModOrbit is closed.

The wrapper is unsigned. Its embedded digest checks integrity during extraction. Use the release asset's published SHA-256 to verify the executable itself.

## Build offline

Use Python 3.11 or later and the verified 3.2 Windows ZIP. Supply an existing x86-64 llvm-mingw directory with Clang and windres, or pass `--msvc` in an initialized x64 Visual Studio tools environment. Supply a new output path and an existing toolchain directory.

```powershell
python standalone/build.py --zip <ModOrbit-3.2-Windows-x64.zip> --sha256 <verified-zip-sha256> --output <ModOrbit-3.2-Standalone-Windows-x64.exe> --toolchain <llvm-mingw-bin>
```

The build checks the input ZIP against its supplied SHA-256 and verifies the 3.2 image and both bundled defaults. It then runs native tests for damaged payloads, unsafe paths, case collisions, junctions, extraction isolation and cleanup. It extracts the embedded package and compares every entry against the ZIP before writing the final EXE. The build requires Windows and a temporary volume supporting Windows file permissions and directory junctions. Rebuilds with the same compiler and compatible Windows Compression API can be compared using SHA-256.

For a launch check, copy just the EXE into a fresh folder. Point `APPDATA` to disposable test data and use a `PATH` without Java. Run the EXE with `--smoke <absolute screenshot path>` and check that the child creates the screenshot and the wrapper clears its temporary folder.
