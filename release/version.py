"""Choose the same numeric version for the Java UI and both native packages."""
import os
from pathlib import Path
import re
import sys


def version(value):
    number = value.removeprefix("v")
    if not re.fullmatch(r"[1-9][0-9]{0,4}(?:\.(?:0|[1-9][0-9]{0,4})){1,2}", number):
        raise ValueError("Expected a tag like 5.6, v5.6 or 5.6.1")
    if any(int(part) > 65535 for part in number.split(".")):
        raise ValueError("Windows file version components cannot exceed 65535")
    return number


if __name__ == "__main__":
    value = version(os.environ.get("MODORBIT_VERSION") or Path("VERSION").read_text().strip())
    if len(sys.argv) > 1:
        (Path(sys.argv[1]) / "modorbit-version.txt").write_text(value + "\n", encoding="ascii")
    else:
        print(value)
