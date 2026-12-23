"""Prepare either disposable settings or the explicitly approved Desktop pair."""
import argparse
import gzip
import hashlib
from pathlib import Path
import stat
import struct
import zipfile

EXPECTED = {
    "hotbar.nbt": "2bee71a0a2727b35c429a8ef51605568ef89544b3ee620697f0db42a2c8b1c29",
    "options.txt": "3c3e69cadcb8b5ff0904867e93cf2ef64b9dd9b84879433f5aa5860500ed96e1",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--reviewed-zip", type=Path)
    args = parser.parse_args()
    if args.reviewed_zip:
        with zipfile.ZipFile(args.reviewed_zip) as archive:
            entries = archive.infolist()
            if len(entries) != 2 or {entry.filename for entry in entries} != set(EXPECTED):
                raise ValueError("Expected just hotbar.nbt and options.txt at the root of the private input")
            if any(entry.file_size > 16 * 1024 * 1024 or stat.S_ISLNK(entry.external_attr >> 16) for entry in entries):
                raise ValueError("Oversized or linked settings entry")
            defaults = {name: archive.read(name) for name in EXPECTED}
        for name, expected in EXPECTED.items():
            if hashlib.sha256(defaults[name]).hexdigest() != expected:
                raise ValueError("Settings did not match the reviewed Desktop pair")
        print("Both settings inputs match the approved Desktop digests.")
    else:
        key = b"DataVersion"
        defaults = {
            "hotbar.nbt": gzip.compress(b"\x0a\x00\x00\x03" + struct.pack(">H", len(key)) + key + struct.pack(">I", 4671) + b"\0"),
            "options.txt": b"version:4671\nguiScale:2\n",
        }
        print("Using disposable fixtures. No user settings are included.")
    args.destination.mkdir(parents=True, exist_ok=False)
    for name, data in defaults.items():
        (args.destination / name).write_bytes(data)


if __name__ == "__main__":
    main()
