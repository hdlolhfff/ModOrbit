"""Verify the actual package contains the launcher artwork for the JAR version."""
import os
from pathlib import Path
import struct
import subprocess
import sys
import zipfile

from version import version


def verify(app, expected):
    windows = app.suffix == ".exe"
    jar = Path("dist/ModOrbit.jar") if windows else app / "Contents/app/ModOrbit.jar"
    with zipfile.ZipFile(jar) as package:
        if package.read("modorbit-version.txt").decode("ascii").strip() != expected:
            raise ValueError("Packaged application version mismatch")
    # Regenerate on this runner because native font rendering can differ by OS.
    icon = Path("work/expected.ico" if windows else "work/expected.icns")
    subprocess.run(["java", "-Djava.awt.headless=true", "release/PackageIcon.java",
                    expected, str(icon)], check=True)
    data = icon.read_bytes()
    if windows:
        exe = app.read_bytes()
        count = struct.unpack_from("<H", data, 4)[0]
        if count != 5:
            raise ValueError("Incomplete Windows icon")
        for i in range(count):
            length, offset = struct.unpack_from("<II", data, 6 + 16 * i + 8)
            frame = data[offset:offset + length]
            if not length or len(frame) != length or frame not in exe:
                raise ValueError(f"Missing or outdated EXE icon frame {i}")
    elif (app / "Contents/Resources/ModOrbit.icns").read_bytes() != data:
        raise ValueError("Missing or outdated Mac app icon")
    print(f"Verified {app.name} icon and app version {expected}")


if __name__ == "__main__":
    verify(Path(sys.argv[1]), version(os.environ.get("MODORBIT_VERSION") or Path("VERSION").read_text().strip()))
