"""Build the native x64 standalone launcher from the current ModOrbit app image."""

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

MAGIC = b"MORBIT01"
XPRESS_HUFF = 4
ERROR_INSUFFICIENT_BUFFER = 122

MANIFEST = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
  <assemblyIdentity version="{file_version}" processorArchitecture="amd64" name="ModOrbit.Portable" type="win32" />
  <trustInfo xmlns="urn:schemas-microsoft-com:asm.v3">
    <security><requestedPrivileges>
      <requestedExecutionLevel level="requireAdministrator" uiAccess="false" />
    </requestedPrivileges></security>
  </trustInfo>
</assembly>
"""

VERSION_INFO = r"""
1 VERSIONINFO
FILEVERSION {numeric_version}
PRODUCTVERSION {numeric_version}
FILEOS 0x40004
FILETYPE 1
BEGIN
    BLOCK "StringFileInfo"
    BEGIN
        BLOCK "040904b0"
        BEGIN
            VALUE "FileDescription", "ModOrbit {version}"
            VALUE "FileVersion", "{file_version}"
            VALUE "ProductName", "ModOrbit"
            VALUE "ProductVersion", "{version}"
        END
    END
    BLOCK "VarFileInfo"
    BEGIN
        VALUE "Translation", 0x409, 1200
    END
END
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
    parser.add_argument("--image", required=True, type=Path)
    parser.add_argument("--version", required=True)
    parser.add_argument("--icon", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args=parser.parse_args()
    parts = args.version.split(".")
    if len(parts) not in (2, 3) or any(not v.isdecimal() or int(v) > 65535 for v in parts):
        parser.error("Invalid application version")
    parts += ["0"] * (4 - len(parts))
    info = dict(version=args.version, file_version=".".join(parts), numeric_version=",".join(parts))
    image,output=args.image.resolve(),args.output.resolve()
    if image.name!="ModOrbit" or not (image/"ModOrbit.exe").is_file():
        parser.error("Expected a ModOrbit jpackage image")
    here=Path(__file__).resolve().parent
    with tempfile.TemporaryDirectory(prefix="standalone-",dir=here.parent/"work") as tmp:
        work=Path(tmp)
        source=work/"image.zip"
        with zipfile.ZipFile(source,"x") as z:
            for file in sorted(image.rglob("*")):
                if file.is_symlink() or getattr(file,"is_junction",lambda:False)():
                    raise ValueError("Unexpected package link")
                if file.is_file():
                    z.write(file,file.relative_to(image.parent).as_posix())
        make_payload(source, work)
        (work / "launcher.manifest").write_text(MANIFEST.format(**info), encoding="utf-8")
        shutil.copyfile(args.icon, work / "ModOrbit.ico")
        (work / "launcher.rc").write_text(
            '1 ICON "ModOrbit.ico"\n1 24 "launcher.manifest"\n101 RCDATA "payload.bin"\n102 RCDATA "payload.sha256"\n'
            + VERSION_INFO.format(**info), encoding="ascii"
        )
        subprocess.run(["rc.exe","/nologo","launcher.rc"],cwd=work,check=True)
        subprocess.run(["cl.exe","/nologo","/std:c++20","/EHsc","/O2","/MT","/D_WIN32_WINNT=0x0A00",
            "/DUNICODE","/D_UNICODE",str(here/"launcher.cpp"),"launcher.res","/Fe:launcher.exe",
            "/link","/MANIFEST:NO","/SUBSYSTEM:WINDOWS","advapi32.lib","shell32.lib","user32.lib"],
            cwd=work,check=True)
        with (work / "launcher.exe").open("rb") as built, output.open("xb") as destination:
            shutil.copyfileobj(built, destination)
    print(f"{sha256(output).hexdigest()}  {output}")


if __name__ == "__main__":
    main()
