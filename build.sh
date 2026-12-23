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
if [ -n "${MODORBIT_DEFAULTS_DIR:-}" ]; then
  mkdir "$scratch/classes/game-defaults"
  cp "$MODORBIT_DEFAULTS_DIR/hotbar.nbt" "$MODORBIT_DEFAULTS_DIR/options.txt" "$scratch/classes/game-defaults/"
elif [ "${1:-}" = package ]; then
  echo "Set MODORBIT_DEFAULTS_DIR to the reviewed pair before building a package." >&2
  exit 1
fi
"${jdkbin}jar" --create --file "$scratch/input/ModOrbit.jar" --main-class ModOrbit -C "$scratch/classes" .
"${jdkbin}java" --enable-native-access=ALL-UNNAMED -if [ -n "${MODORBIT_DEFAULTS_DIR:-}" ]; then
  "${jdkbin}java" -cp "$scratch/input/ModOrbit.jar" GameDefaults
fi
cp "$scratch/input/ModOrbit.jar" Tests
if [ -n "${MODORBIT_DEFAULTS_DIR:-}" ]; then
  "${jdkbin}java" -cp "$scratch/input/ModOrbit.jar" GameDefaults
fi
cp "$scratch/input/ModOrbit.jar" dist/ModOrbit.jar
if [ "${1:-}" = "package" ]; then
  "${jdkbin}jpackage" --type app-image --name ModOrbit --app-version 2.0 --input "$scratch/input" --main-jar ModOrbit.jar \
    --dest "${2:-packages}" --add-modules java.desktop,jdk.crypto.ec --java-options "--enable-native-access=ALL-UNNAMED"
fi
