#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
mkdir -p work
scratch=$(mktemp -d "$PWD/work/mac-test.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
home="$scratch/home"
data="$home/Library/Application Support/Polyfrost/OneClient"
python3 fixtures/oneclient-loaders/setup.py "$data"
python3 fixtures/oneclient-update/setup.py "$scratch/update"
python3 ci/prepare-defaults.py "$scratch/defaults"
# Test bundled settings only in a disposable copy, keeping the release JAR clean.
mkdir "$scratch/project"
cp -R src fixtures inventory.json build.sh "$scratch/project/"
cd "$scratch/project"
MODORBIT_DEFAULTS_DIR="$scratch/defaults" sh build.sh
run_test() {
  "${JAVA_HOME:+$JAVA_HOME/bin/}java" "-Duser.home=$home" --enable-native-access=ALL-UNNAMED -cp dist/ModOrbit.jar "$@"
}
run_test UpdateTests "$scratch/update/clusters/Disposable Fabric"
run_test DefaultsGuiTest "$data/clusters/Fabric Shared" "$data/clusters/Forge Legacy" "$data/clusters/NeoForge Isolated"
