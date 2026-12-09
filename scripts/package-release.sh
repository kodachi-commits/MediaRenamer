#!/usr/bin/env bash
# Builds the DEBUG-signed APK and writes dist/<name>.apk plus a .sha256 file.
# Usage: scripts/package-release.sh   (run only on the exact commit that is to be tagged)
# No signing keys are used or stored: the APK is signed with the Android debug key.
set -euo pipefail
cd "$(dirname "$0")/.."
version=$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts)
commit=$(git rev-parse --short HEAD)
gradle --no-daemon testDebugUnitTest assembleDebug
mkdir -p dist
out="dist/MediaRenamer-${version}-debug.apk"
cp app/build/outputs/apk/debug/app-debug.apk "$out"
(cd dist && sha256sum "$(basename "$out")" > "$(basename "$out").sha256")
echo "version=$version commit=$commit"; cat "$out.sha256"
