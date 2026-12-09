#!/usr/bin/env bash
# Builds the RELEASE APK signed with the owner's persistent keystore and verifies it.
# Required env: MEDIARENAMER_KEYSTORE_FILE, MEDIARENAMER_KEYSTORE_PASSWORD,
#   MEDIARENAMER_KEY_ALIAS, MEDIARENAMER_KEY_PASSWORD, MEDIARENAMER_EXPECTED_SHA256
#   (expected signing-certificate SHA-256 fingerprint, hex, colons optional).
# Optional: PREVIOUS_APK=<path> to also check the same certificate as an earlier release.
# Never prints secrets. Refuses to produce output if the fingerprint does not match.
set -euo pipefail
cd "$(dirname "$0")/.."
for v in MEDIARENAMER_KEYSTORE_FILE MEDIARENAMER_KEYSTORE_PASSWORD MEDIARENAMER_KEY_ALIAS MEDIARENAMER_KEY_PASSWORD MEDIARENAMER_EXPECTED_SHA256; do
  [ -n "${!v:-}" ] || { echo "missing $v" >&2; exit 1; }
done
norm() { tr -d ': \n' | tr 'A-F' 'a-f'; }
expected=$(printf %s "$MEDIARENAMER_EXPECTED_SHA256" | norm)
version=$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts)
gradle --no-daemon testDebugUnitTest assembleRelease
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
apksigner=$(ls -d "$sdk"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1 || true)
[ -n "$apksigner" ] || { echo "apksigner not found" >&2; exit 1; }
apk=app/build/outputs/apk/release/app-release.apk
[ -f "$apk" ] || { echo "no signed release APK produced (unsigned?)" >&2; exit 1; }
cert() { "$apksigner" verify --print-certs "$1" | sed -n 's/.*certificate SHA-256 digest: *//p' | head -1 | norm; }
"$apksigner" verify "$apk"
actual=$(cert "$apk")
[ "$actual" = "$expected" ] || { echo "certificate mismatch: $actual != $expected" >&2; exit 1; }
if [ -n "${PREVIOUS_APK:-}" ]; then
  prev=$(cert "$PREVIOUS_APK")
  [ "$prev" = "$actual" ] || { echo "certificate differs from previous APK ($prev): upgrade would FAIL" >&2; exit 1; }
  echo "same certificate as previous APK"
fi
mkdir -p dist
out="dist/MediaRenamer-${version}.apk"
cp "$apk" "$out"
(cd dist && sha256sum "$(basename "$out")" > "$(basename "$out").sha256")
echo "signed OK version=$version cert-sha256=$actual"; cat "$out.sha256"
