#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p work dist
scratch=$(mktemp -d work/build.XXXXXXXX)
trap 'rm -rf -- "$scratch"' EXIT
jdkbin=""
if [ -n "${JAVA_HOME:-}" ]; then jdkbin="$JAVA_HOME/bin/"; fi
mkdir "$scratch/classes" "$scratch/input"
"${jdkbin}javac" -encoding UTF-8 --release 25 -d "$scratch/classes" src/*.java
cp inventory.json "$scratch/classes/"
"${jdkbin}jar" --create --file "$scratch/input/ModOrbit.jar" --main-class ModOrbit -C "$scratch/classes" .
"${jdkbin}java" --enable-native-access=ALL-UNNAMED -cp "$scratch/input/ModOrbit.jar" Tests
cp "$scratch/input/ModOrbit.jar" dist/ModOrbit.jar
if [ "${1:-}" = "package" ]; then
  "${jdkbin}jpackage" --type app-image --name ModOrbit --input "$scratch/input" --main-jar ModOrbit.jar \
    --dest "${2:-packages}" --add-modules java.desktop,jdk.crypto.ec --java-options "--enable-native-access=ALL-UNNAMED"
fi
