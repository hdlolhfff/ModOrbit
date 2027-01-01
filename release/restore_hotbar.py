"""Load the preset for both native builds from the verified release ZIP in CI."""
import io, pathlib, re, zipfile
data = pathlib.Path("work/mac.zip").read_bytes()
path = pathlib.Path("presets/1.21.11/hotbar.nbt")
with zipfile.ZipFile(io.BytesIO(data)) as archive:
    # Read only the published hotbar from the verified release.
    jars = [n for n in archive.namelist() if re.fullmatch(
        r"Mod-Orbit-Version-[0-9]+(?:\.[0-9]+)+\.app/Contents/app/ModOrbit\.jar", n)]
    if len(jars) != 1:
        raise ValueError("Expected one ModOrbit app in the verified ZIP")
    jar = archive.read(jars[0])
with zipfile.ZipFile(io.BytesIO(jar)) as app:
    hotbar = app.read(path.as_posix())
path.parent.mkdir(parents=True, exist_ok=True)
with path.open("xb") as output:
    output.write(hotbar)
