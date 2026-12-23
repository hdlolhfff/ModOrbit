"""Build the native x64 standalone launcher from the verified ModOrbit 1.0 ZIP."""

import argparse
import ctypes
import hashlib
import os
from pathlib import Path
import shutil
import stat
import struct
import subprocess
import tempfile
import zipfile

ZIP_SHA256 = "7674aa9f08d5c1c76abd9945231147d3a4d41df92fb2dbbce58a9575ee644250"
MAGIC = b"MORBIT01"
XPRESS_HUFF = 4
ERROR_INSUFFICIENT_BUFFER = 122

MANIFEST = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
  <assemblyIdentity version="1.0.0.0" processorArchitecture="amd64" name="ModOrbit.Portable" type="win32" />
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


def make_payload(source, work):
    if sha256(source).hexdigest() != ZIP_SHA256:
        raise ValueError("Input ZIP must be the reviewed ModOrbit 1.0 Windows x64 asset")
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
    parser.add_argument("--zip", required=True, type=Path, help="Verified 1.0 ZIP")
    parser.add_argument("--output", required=True, type=Path, help="New output EXE")
    parser.add_argument("--toolchain", required=True, type=Path, help="Existing llvm-mingw bin directory")
    args = parser.parse_args()
    source, output, tools = args.zip.resolve(), args.output.resolve(), args.toolchain.resolve()
    if output.exists() or output.suffix.lower() != ".exe":
        parser.error("Specify a new .exe output file")
    if not output.parent.is_dir():
        parser.error("The output directory must already exist")
    here = Path(__file__).resolve().parent
    scratch = here.parent / "work"
    scratch.mkdir(exist_ok=True)
    compiler = tools / "x86_64-w64-mingw32-clang++.exe"
    resources = tools / "x86_64-w64-mingw32-windres.exe"
    with tempfile.TemporaryDirectory(prefix="standalone-", dir=scratch) as tmp:
        work = Path(tmp)
        make_payload(source, work)
        (work / "launcher.manifest").write_text(MANIFEST, encoding="utf-8")
        (work / "launcher.rc").write_text(
            '1 24 "launcher.manifest"\n101 RCDATA "payload.bin"\n102 RCDATA "payload.sha256"\n', encoding="ascii"
        )
        subprocess.run([str(resources), "launcher.rc", "launcher.res.o"], cwd=work, check=True)
        flags = ["-std=c++20", "-O2", "-Wall", "-Wextra", "-Werror", "-static", "-D_WIN32_WINNT=0x0A00", "-DUNICODE", "-D_UNICODE", "-Wl,--no-insert-timestamp"]
        link = ["launcher.res.o", "-ladvapi32", "-lshell32", "-luser32"]
        subprocess.run([str(compiler), *flags, str(here / "tests.cpp"), *link, "-o", "tests.exe"], cwd=work, check=True)
        junction = work / "existing-junction"
        (work / "junction-target").mkdir()
        cmd = Path(os.environ["SystemRoot"]) / "System32" / "cmd.exe"
        subprocess.run([str(cmd), "/d", "/c", "mklink", "/J", junction.name, "junction-target"],
                       cwd=work, check=True, stdout=subprocess.DEVNULL)
        try:
            subprocess.run([str(work / "tests.exe"), "zip-files.txt", junction.name], cwd=work, check=True)
        finally:
            junction.rmdir()
        subprocess.run(
            [str(compiler), *flags, "-municode", "-mwindows", str(here / "launcher.cpp"), *link, "-o", "launcher.exe"],
            cwd=work, check=True,
        )
        with (work / "launcher.exe").open("rb") as built, output.open("xb") as destination:
            shutil.copyfileobj(built, destination)
    print(f"{sha256(output).hexdigest()}  {output}")


if __name__ == "__main__":
    main()
