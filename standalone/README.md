# ModOrbit 5.5 standalone Windows x64 EXE

The standalone launcher embeds every file from the current ModOrbit app image, including the native jpackage launcher, the app JAR and its Java runtime. The wrapper is a native Windows x64 executable. Its manifest requests administrator access at startup. The bundled app inherits that access for mod checks and installation, settings and hotbar imports. Cancelling the Windows prompt cancels startup. Running the JAR directly uses the permissions of the calling process. The launcher uses the standard Windows system libraries, including the Compression API and CNG. It has no installer or runtime download. The app's usual online mod lookups still run when requested in ModOrbit.

Each launch verifies the embedded package SHA-256 and the complete entry table before extracting. It creates its own randomly named `ModOrbit-…` folder under the Windows temporary directory on a volume with file permissions. The directory grants access to the current Windows account and SYSTEM. Extraction uses create-new files, rejects unsafe and conflicting paths, and never reuses an existing extraction directory. It starts the bundled launcher by absolute path, waits for it to exit, and removes the files and directories it created. It doesn't keep a persistent cache. Forced termination, reboot, or files held open by another process can leave a temporary directory behind. Remove such a directory only after its copy of ModOrbit is closed.

The wrapper is unsigned. Its embedded digest checks integrity during extraction. Use the release asset's published SHA-256 to verify the executable itself.

## Build

Run `build.cmd package` from the repository root using an x64 Visual Studio developer prompt with the Windows SDK, JDK 25 and Python 3.11 or newer. The command creates a new jpackage image, generates a payload from that image, embeds the payload and SHA-256 digest as Windows resources and compiles the wrapper with MSVC. Use a fresh output path for each build. The build does not launch the app or run tests.
