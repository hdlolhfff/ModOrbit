#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p work/classes dist
javac -encoding UTF-8 --release 21 -d work/classes src/*.java
cp inventory.json work/classes/
jar --create --file dist/ModOrbit.jar --main-class ModOrbit -C work/classes .
java -cp dist/ModOrbit.jar Tests
if [ "${1:-}" = "package" ]; then
  jpackage --type app-image --name ModOrbit --input dist --main-jar ModOrbit.jar --dest packages --add-modules java.desktop,jdk.crypto.ec
fi
