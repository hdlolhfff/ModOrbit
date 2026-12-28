"""Install checksum-pinned parser and version comparison classes into a fresh build."""
import hashlib
from pathlib import Path
import sys
import urllib.request
import zipfile

artifacts = {
    "org/tomlj/tomlj/1.1.1/tomlj-1.1.1.jar":
        ("383b7c66966c42ee4913ec977a7b6573631866bddc5318ec4a6215b688dd0d6c", "org/tomlj/"),
    "org/antlr/antlr4-runtime/4.11.1/antlr4-runtime-4.11.1.jar":
        ("e06c6553c1ccc14d36052ec4b0fc6f13b808cf957b5b1dc3f61bf401996ada59", "org/antlr/v4/runtime/"),
    "org/apache/maven/maven-artifact/3.9.9/maven-artifact-3.9.9.jar":
        ("30f015d1c1a393e19c18cd4f43532089c36d4ca328608ce3dda78b74d3d31515", "org/apache/maven/artifact/versioning/ComparableVersion"),
}
classes = Path(sys.argv[1])
cache = Path(sys.argv[2]) if len(sys.argv)>2 else Path("work/dependencies")
cache.mkdir(exist_ok=True, parents=True)
for artifact, (expected, prefix) in artifacts.items():
    jar = cache / Path(artifact).name
    if not jar.exists():
        with urllib.request.urlopen("https://repo.maven.apache.org/maven2/" + artifact, timeout=30) as response:
            content = response.read(2_000_000)
        if hashlib.sha256(content).hexdigest() != expected:
            raise ValueError("Dependency download checksum mismatch " + artifact)
        jar.write_bytes(content)
    if hashlib.sha256(jar.read_bytes()).hexdigest() != expected:
        raise ValueError("Dependency cache checksum mismatch " + artifact)
    with zipfile.ZipFile(jar) as z:
        for key in z.namelist():
            if key.startswith(prefix) and key.endswith(".class") or key in ("META-INF/LICENSE","META-INF/NOTICE"):
                z.extract(key,classes)
(classes/"META-INF/ANTLR-LICENSE").write_bytes(Path("ANTLR-LICENSE.txt").read_bytes())
with (classes/"META-INF/NOTICE").open('a', encoding="utf-8") as out:
    out.write("\nIncludes Tomlj 1.1.1 (Apache License 2.0) and ANTLR runtime 4.11.1 (see ANTLR-LICENSE).\n")
