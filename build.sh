#!/bin/bash
set -eu
cd "$(dirname "$0")"
mkdir -p work dist
scratch=$(mktemp -d work/build.XXXXXXXX)
mkdir "$scratch/classes" "$scratch/input"
python3 release/version.py "$scratch/classes"
version=$(cat "$scratch/classes/modorbit-version.txt")
sources=()
for f in src/*.java; do
    case "${f##*/}" in
        *Tests.java|*Checks.java|*Fixtures.java|SqliteFixture.java|SettingsTransfer.java|GuiTest.java|Live.java|Integration.java|SlugTest.java) continue ;;
        *) sources+=("$f") ;;
    esac
done
python3 loader_dependencies.py "$scratch/classes"
javac -cp "$scratch/classes" -proc:none --release 25 -encoding UTF-8 -d "$scratch/classes" "${sources[@]}"
bar=presets/1.21.11/hotbar.nbt
if [ -f "$bar" ]; then
    mkdir -p "$scratch/classes/presets/1.21.11"
    cp "$bar" "$scratch/classes/$bar"
fi
jar --create --file "$scratch/input/ModOrbit.jar" --main-class ModOrbit -C "$scratch/classes" . inventory.json
cp "$scratch/input/ModOrbit.jar" dist/
if [ "${1:-}" = package ]; then
    java -Djava.awt.headless=true release/PackageIcon.java "$version" "$scratch/ModOrbit.icns"
    jpackage --type app-image --icon "$scratch/ModOrbit.icns" --name ModOrbit --app-version "$version" --input "$scratch/input" --main-jar ModOrbit.jar \
      --dest "${2:-packages}" --add-modules java.desktop,jdk.crypto.ec --java-options "--enable-native-access=ALL-UNNAMED" \
      --java-options "-XX:TieredStopAtLevel=1" --java-options "-XX:CompileCommand=exclude,java.lang.StringLatin1::indexOfChar"
fi
