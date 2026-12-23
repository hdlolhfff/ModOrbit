"""Create a fresh synthetic OneClient registry for the Windows update test."""
import argparse
import json
from pathlib import Path
import sqlite3

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("directory", type=Path, help="New disposable directory")
data = parser.parse_args().directory.resolve()
data.mkdir(parents=True, exist_ok=False)
cluster = data / "clusters" / "Disposable Fabric"
(cluster / "mods").mkdir(parents=True)
(cluster / ".modorbit-test-fixture").touch(exist_ok=False)
profile = data / "metadata" / "versions" / "1.20-0.16.14"
profile.mkdir(parents=True)
(profile / "1.20-0.16.14.fabric.json").write_text(json.dumps({
    "id": "1.20-0.16.14",
    "type": "release",
    "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
    "libraries": [{"name": "net.fabricmc:fabric-loader:0.16.14"}],
    "javaVersion": {"majorVersion": 17},
}), encoding="utf-8")
with sqlite3.connect(data / "user_data.db") as db:
    db.executescript("""
    CREATE TABLE clusters(id INTEGER PRIMARY KEY,name TEXT,folder_name TEXT,mc_version TEXT,
        mc_loader INTEGER,mc_loader_version TEXT,stage INTEGER,setting_profile_name TEXT,linked_modpack_hash TEXT,kind INTEGER,takes_bundles INTEGER);
    CREATE TABLE setting_profiles(name TEXT PRIMARY KEY,java_path TEXT,launch_args TEXT,launch_env TEXT,game_args TEXT);
    CREATE TABLE cluster_flags(cluster_id INTEGER,key TEXT,value TEXT);
    CREATE TABLE java_versions(absolute_path TEXT PRIMARY KEY,version TEXT);
    CREATE TABLE cluster_artifacts(cluster_id INTEGER,cluster_file_name TEXT,hash TEXT,bundle_name TEXT,enabled INTEGER,package_id TEXT);
    INSERT INTO clusters VALUES(1,'Disposable Fabric','Disposable Fabric','1.20',4,'0.16.14',3,NULL,NULL,2,1);
    INSERT INTO cluster_artifacts VALUES(1,'bundle.jar','synthetic','fixture-bundle',1,'MANAGED2');
    INSERT INTO cluster_artifacts VALUES(1,'wanted.jar','synthetic',NULL,1,'WANTED01');
    """)
state = cluster / ".oneclient"
state.mkdir()
(state / "bundle_overrides.json").write_text(json.dumps({
    "bundles": {"fixture-bundle": {"mods/override.jar": "a" * 40}},
}), encoding="utf-8")
(state / "modpacks.json").write_text(json.dumps([{
    "bundle_name": "modpack:modrinth:sample",
    "wanted": [{"sha1": "b" * 40, "package_id": "WANTED01", "version_id": "older"}],
}]), encoding="utf-8")
print(cluster)
