"""Create synthetic OneClient targets for Windows 2.0 tests."""
import json
from pathlib import Path
import sqlite3
import sys

data = Path(sys.argv[1]).absolute()
data.mkdir(parents=True, exist_ok=False)
with sqlite3.connect(data / "user_data.db") as db:
    db.executescript("""
    CREATE TABLE clusters(id INTEGER PRIMARY KEY,name TEXT,folder_name TEXT,mc_version TEXT,
        mc_loader INTEGER,mc_loader_version TEXT,stage INTEGER,setting_profile_name TEXT,
        linked_modpack_hash TEXT,kind INTEGER,takes_bundles INTEGER);
    CREATE TABLE setting_profiles(name TEXT PRIMARY KEY,java_path TEXT,launch_args TEXT,launch_env TEXT,game_args TEXT);
    CREATE TABLE cluster_flags(cluster_id INTEGER,key TEXT,value TEXT);
    CREATE TABLE java_versions(absolute_path TEXT PRIMARY KEY,version TEXT);
    CREATE TABLE cluster_artifacts(cluster_id INTEGER,cluster_file_name TEXT,hash TEXT,bundle_name TEXT,enabled INTEGER,package_id TEXT);
    """)
    fixtures = [
        ("Fabric Shared", "1.21.11", 4, "0.20.1", 0, "fabric",
         ["net.fabricmc:fabric-loader:0.20.1"], "net.fabricmc.loader.impl.launch.knot.KnotClient", 21),
        ("Forge Legacy", "1.20.1", 1, "47.4.32", 2, "forge.v1",
         ["net.minecraftforge:forge:1.20.1-47.4.32:universal"], "cpw.mods.bootstraplauncher.BootstrapLauncher", 17),
        ("NeoForge Isolated", "1.21.11", 2, "21.11.1", 2, "neo.v1",
         ["net.neoforged:neoforge:21.11.1:universal", "net.neoforged.fancymodloader:loader:4.0.45@jar"],
         "cpw.mods.bootstraplauncher.BootstrapLauncher", 21),
    ]
    for i, (name, game, loader, build, kind, format, libs, main, java) in enumerate(fixtures, 1):
        cluster = data / "clusters" / name
        (cluster / "mods").mkdir(parents=True)
        (cluster / ".modorbit-test-fixture").touch()
        if kind == 0:
            (cluster / ".shared_group").write_text("Dedicated test share", encoding="utf8")
            (data / "shared" / "Dedicated test share").mkdir(parents=True)
        db.execute("INSERT INTO clusters VALUES(?,?,?,?,?,?,3,NULL,NULL,?,0)", (i,name,name,game,loader,build,kind))
        ident = f"{game}-{build}"
        versions = data / "metadata" / "versions" / ident
        versions.mkdir(parents=True)
        (versions / f"{ident}.{format}.json").write_text(json.dumps({
            "id": ident, "type": "release", "mainClass": main,
            "libraries": [{"name": lib} for lib in libs], "javaVersion": {"majorVersion": java},
        }), encoding="utf8")
