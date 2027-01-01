"""Reuse only the already published, checksum-pinned 1.21.11 preset."""
from hashlib import sha256
from io import BytesIO
import os
from pathlib import Path
import sys
from subprocess import run
from zipfile import ZipFile

ZIP = "https://github.com/hdlolhfff/ModOrbit/releases/download/5.5/Mod-Orbit-Version-5.5-macOS-arm64.zip"
ZIP_HASH = "3b66fa5411ed7f2240c98f15b06cdc00e4f6f514d17879ea111ec26897b89eda"
PRESET = Path("presets/1.21.11/hotbar.nbt")
PRESET_HASH = "2bee71a0a2727b35c429a8ef51605568ef89544b3ee620697f0db42a2c8b1c29"


def checked(data, digest):
    if sha256(data).hexdigest() != digest:
        raise ValueError("Unexpected release ZIP or preset checksum")
    return data


def extract():
    archive = Path("work/preset-source.zip")
    archive.parent.mkdir(exist_ok=True)
    run(["curl", "-fsSL", "--retry", "3", "-o", archive, ZIP], check=True)
    with ZipFile(BytesIO(checked(archive.read_bytes(), ZIP_HASH))) as package:
        jar = package.read("Mod-Orbit-Version-5.5.app/Contents/app/ModOrbit.jar")
    with ZipFile(BytesIO(jar)) as app:
        preset = checked(app.read(PRESET.as_posix()), PRESET_HASH)
    PRESET.parent.mkdir(parents=True, exist_ok=True)
    # CI uses a fresh checkout. Never replace a local customization.
    with PRESET.open("xb") as out:
        out.write(preset)


def verify(jar):
    with ZipFile(jar) as app:
        checked(app.read(PRESET.as_posix()), PRESET_HASH)
        if app.read("modorbit-version.txt").decode("ascii").strip() != os.environ["MODORBIT_VERSION"]:
            raise ValueError("Packaged app version does not match release version")


if __name__ == "__main__":
    if len(sys.argv) == 1:
        extract()
    else:
        verify(sys.argv[1])
