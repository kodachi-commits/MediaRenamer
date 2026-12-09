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
# Verify the APK itself reports the expected version (not just the source tree).
aapt=$(ls -d "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1 || true)
if [ -n "$aapt" ]; then
  badge=$("$aapt" dump badging "$out" | sed -n 's/^package:.*versionName=\x27\([^\x27]*\)\x27.*/\1/p')
  [ "$badge" = "$version" ] || { echo "APK versionName '$badge' != expected '$version'" >&2; exit 1; }
  echo "verified APK versionName=$badge"
else
  echo "WARNING: aapt2 not found; APK versionName NOT verified" >&2
fi
(cd dist && sha256sum "$(basename "$out")" > "$(basename "$out").sha256")
echo "version=$version commit=$commit"; cat "$out.sha256"
