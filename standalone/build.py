"""Build the native x64 standalone launcher from a verified ModOrbit 3.2 ZIP."""

import argparse
import ctypes
import hashlib
import io
import os
import re
from pathlib import Path
import shutil
import stat
import struct
import subprocess
import tempfile
import zipfile

APP_VERSION = "3.2"
MAGIC = b"MORBIT02"
XPRESS_HUFF = 4
ERROR_INSUFFICIENT_BUFFER = 122

MANIFEST = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
  <assemblyIdentity version="3.2.0.0" processorArchitecture="amd64" name="ModOrbit.Portable" type="win32" />
  <trustInfo xmlns="urn:schemas-microsoft-com:asm.v3">
    <security><requestedPrivileges>
      <requestedExecutionLevel level="asInvoker" uiAccess="false" />
    </requestedPrivileges></security>
  </trustInfo>
</assembly>
"""


class Compressor:
    def __init__(self):
        # LOAD_LIBRARY_SEARCH_SYSTEM32
        cabinet = ctypes.WinDLL("cabinet.dll", use_last_error=True, winmode=0x800)
        cabinet.CreateCompressor.argtypes = [ctypes.c_ulong, ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p)]
        cabinet.CreateCompressor.restype = ctypes.c_int
        cabinet.CloseCompressor.argtypes = [ctypes.c_void_p]
        cabinet.CloseCompressor.restype = ctypes.c_int
        cabinet.Compress.argtypes = [
            ctypes.c_void_p, ctypes.c_void_p, ctypes.c_size_t,
            ctypes.c_void_p, ctypes.c_size_t, ctypes.POINTER(ctypes.c_size_t),
        ]
        cabinet.Compress.restype = ctypes.c_int
        self.cabinet = cabinet
        self.handle = ctypes.c_void_p()
        if not cabinet.CreateCompressor(XPRESS_HUFF, None, ctypes.byref(self.handle)):
            raise ctypes.WinError(ctypes.get_last_error())

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.cabinet.CloseCompressor(self.handle)

    def compress(self, data):
        if not data:
            return data
        count = ctypes.c_size_t()
        result = self.cabinet.Compress(self.handle, data, len(data), None, 0, ctypes.byref(count))
        if result or ctypes.get_last_error() != ERROR_INSUFFICIENT_BUFFER:
            raise RuntimeError("Windows compression did not report an output size")
        buffer = ctypes.create_string_buffer(count.value)
        if not self.cabinet.Compress(self.handle, data, len(data), buffer, len(buffer), ctypes.byref(count)):
            raise ctypes.WinError(ctypes.get_last_error())
        return buffer.raw[: count.value] if count.value < len(data) else data


def sha256(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256")


def make_payload(source, work, expected):
    if sha256(source).hexdigest() != expected.lower():
        raise ValueError("Input ZIP does not match the reviewed SHA-256")
    with zipfile.ZipFile(source) as archive:
        cfg = archive.read("ModOrbit/app/ModOrbit.cfg").decode("utf-8-sig")
        if f"java-options=-Djpackage.app-version={APP_VERSION}" not in cfg.splitlines():
            raise ValueError("Expected a ModOrbit 3.2 app image")
        with zipfile.ZipFile(io.BytesIO(archive.read("ModOrbit/app/ModOrbit.jar"))) as app:
            for name in ("hotbar.nbt", "options.txt"):
                app.getinfo("game-defaults/" + name)
    payload = work / "payload.bin"
    with zipfile.ZipFile(source) as archive, payload.open("wb") as out, Compressor() as compressor:
        files = sorted((entry for entry in archive.infolist() if not entry.is_dir()), key=lambda entry: entry.filename)
        out.write(MAGIC)
        out.write(struct.pack("<I", len(files)))
        checks = []
        for entry in files:
            if stat.S_ISLNK(entry.external_attr >> 16):
                raise ValueError("Unexpected link in release ZIP")
            name = entry.filename.encode("ascii")
            data = archive.read(entry)
            compressed = compressor.compress(data)
            out.write(struct.pack("<III", len(name), len(data), len(compressed)))
            out.write(name)
            out.write(compressed)
            checks.append(f"{hashlib.sha256(data).hexdigest()} {entry.filename}\n")
    (work / "payload.sha256").write_bytes(sha256(payload).digest())
    (work / "zip-files.txt").write_text("".join(checks), encoding="ascii")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zip", required=True, type=Path, help="Verified 3.2 ZIP")
    parser.add_argument("--sha256", required=True, help="Reviewed SHA-256 of the input ZIP")
    parser.add_argument("--output", required=True, type=Path, help="New output EXE")
    toolchain = parser.add_mutually_exclusive_group(required=True)
    toolchain.add_argument("--toolchain", type=Path, help="Existing llvm-mingw bin directory")
    toolchain.add_argument("--msvc", action="store_true", help="Use an initialized x64 Visual Studio tools environment")
    parser.add_argument("--package-only", action="store_true", help="Build without running the native test suite")
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-fA-F]{64}", args.sha256):
        parser.error("Specify a 64-character SHA-256")
    source, output = args.zip.resolve(), args.output.resolve()
    if output.exists() or output.suffix.lower() != ".exe":
        parser.error("Specify a new .exe output file")
    if not output.parent.is_dir():
        parser.error("The output directory must already exist")
    here = Path(__file__).resolve().parent
    with tempfile.TemporaryDirectory(prefix="modorbit-native-") as tmp:
        work = Path(tmp)
        make_payload(source, work, args.sha256)
        (work / "launcher.manifest").write_text(MANIFEST, encoding="utf-8")
        (work / "launcher.rc").write_text(
            """
1 24 "launcher.manifest"
101 RCDATA "payload.bin"
102 RCDATA "payload.sha256"
1 VERSIONINFO
FILEVERSION 3,2,0,0
PRODUCTVERSION 3,2,0,0
FILEOS 0x40004L
FILETYPE 0x1L
BEGIN
  BLOCK "StringFileInfo"
  BEGIN
    BLOCK "040904B0"
    BEGIN
      VALUE "FileDescription", "ModOrbit Standalone"
      VALUE "FileVersion", "3.2.0.0"
      VALUE "ProductName", "ModOrbit"
      VALUE "ProductVersion", "3.2"
    END
  END
  BLOCK "VarFileInfo"
  BEGIN
    VALUE "Translation", 0x0409, 1200
  END
END
""", encoding="ascii"
        )
        if args.msvc:
            if os.environ.get("VSCMD_ARG_TGT_ARCH") != "x64":
                parser.error("Initialize the x64 Visual Studio developer environment first")
            subprocess.run(["rc.exe", "/nologo", "/fo", "launcher.res", "launcher.rc"], cwd=work, check=True)

            def compile_binary(source_name, output_name, gui):
                subsystem = "WINDOWS" if gui else "CONSOLE"
                subprocess.run([
                    "cl.exe", "/nologo", "/std:c++20", "/EHsc", "/O2", "/MT", "/utf-8", "/D_WIN32_WINNT=0x0A00",
                    "/DUNICODE", "/D_UNICODE", str(here / source_name), "launcher.res", "advapi32.lib", "shell32.lib",
                    "user32.lib", "/link", "/MACHINE:X64", f"/SUBSYSTEM:{subsystem}", "/MANIFEST:NO", "/Brepro", f"/OUT:{output_name}",
                ], cwd=work, check=True)
        else:
            tools = args.toolchain.resolve()
            compiler = tools / "x86_64-w64-mingw32-clang++.exe"
            resources = tools / "x86_64-w64-mingw32-windres.exe"
            subprocess.run([str(resources), "launcher.rc", "launcher.res.o"], cwd=work, check=True)

            def compile_binary(source_name, output_name, gui):
                flags = ["-std=c++20", "-O2", "-Wall", "-Wextra", "-Werror", "-static", "-D_WIN32_WINNT=0x0A00",
                         "-DUNICODE", "-D_UNICODE", "-Wl,--no-insert-timestamp"]
                if gui:
                    flags += ["-municode", "-mwindows"]
                subprocess.run([
                    str(compiler), *flags, str(here / source_name), "launcher.res.o", "-ladvapi32", "-lshell32",
                    "-luser32", "-o", output_name,
                ], cwd=work, check=True)

        if not args.package_only:
            compile_binary("tests.cpp", "tests.exe", False)
            junction = work / "existing-junction"
            (work / "junction-target").mkdir()
            cmd = Path(os.environ["SystemRoot"]) / "System32" / "cmd.exe"
            subprocess.run([str(cmd), "/d", "/c", "mklink", "/J", junction.name, "junction-target"],
                           cwd=work, check=True, stdout=subprocess.DEVNULL)
            try:
                subprocess.run([str(work / "tests.exe"), "zip-files.txt", junction.name], cwd=work, check=True)
            finally:
                junction.rmdir()
        compile_binary("launcher.cpp", "launcher.exe", True)
        with (work / "launcher.exe").open("rb") as built, output.open("xb") as destination:
            shutil.copyfileobj(built, destination)
    print(f"{sha256(output).hexdigest()}  {output}")


if __name__ == "__main__":
    main()
