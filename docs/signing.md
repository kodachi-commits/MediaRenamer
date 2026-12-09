# APK signing and updates

## Why updates fail to install
Android only installs an update if the new APK has the same package name, a higher `versionCode`, and the **same signing certificate**. Package ID (`com.mediarenamer.app`) has not changed and `versionCode` has risen each release (alpha.3 = 4), so the likely cause is a certificate mismatch: CI-built APKs are signed with the Android *debug* key, which is generated per machine and is probably different on each CI runner. **This is unconfirmed.** Confirm it by comparing fingerprints of two published APKs:

    apksigner verify --print-certs MediaRenamer-A.apk
    apksigner verify --print-certs MediaRenamer-B.apk

If the `certificate SHA-256 digest` lines differ, that is the cause.

## One-time owner setup (nothing here is committed)
1. Create a keystore on your own machine and back it up somewhere safe (losing it means users must reinstall again):

       keytool -genkeypair -v -keystore mediarenamer-release.jks -alias mediarenamer \
         -keyalg RSA -keysize 4096 -validity 10000

2. Print its fingerprint: `keytool -list -v -keystore mediarenamer-release.jks -alias mediarenamer` (SHA-256 line).
3. Add GitHub encrypted secrets (Settings > Secrets and variables > Actions):
   `MEDIARENAMER_KEYSTORE_BASE64` (`base64 -w0 mediarenamer-release.jks`), `MEDIARENAMER_KEYSTORE_PASSWORD`,
   `MEDIARENAMER_KEY_ALIAS`, `MEDIARENAMER_KEY_PASSWORD`, and `MEDIARENAMER_EXPECTED_SHA256` (this one is public, so a variable is fine).

The Gradle `release` build type signs only when `MEDIARENAMER_KEYSTORE_FILE`, `_KEYSTORE_PASSWORD`, `_KEY_ALIAS` and `_KEY_PASSWORD` are all set in the environment; otherwise it is left unsigned (never debug-signed).

## Local signed build
    export MEDIARENAMER_KEYSTORE_FILE=/path/mediarenamer-release.jks MEDIARENAMER_KEYSTORE_PASSWORD=... \
           MEDIARENAMER_KEY_ALIAS=mediarenamer MEDIARENAMER_KEY_PASSWORD=... MEDIARENAMER_EXPECTED_SHA256=<fingerprint>
    PREVIOUS_APK=old-signed.apk scripts/package-signed-release.sh

It verifies the signature, fails on a fingerprint mismatch, and (with `PREVIOUS_APK`) fails if the certificate differs from the earlier build.

## Proposed workflow (for the owner to review; AIs may not edit `.github/`)
Save as `.github/workflows/release.yml`:

```yaml
name: Release
on:
  push:
    tags: ['v*']
permissions:
  contents: write
jobs:
  release:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: 17 }
      - uses: android-actions/setup-android@v3
      - uses: gradle/actions/setup-gradle@v4
        with: { gradle-version: 8.9 }
      - name: Decode keystore
        env: { KS: "${{ secrets.MEDIARENAMER_KEYSTORE_BASE64 }}" }
        run: echo "$KS" | base64 -d > "$RUNNER_TEMP/release.jks"
      - name: Build, sign and verify
        env:
          MEDIARENAMER_KEYSTORE_FILE: ${{ runner.temp }}/release.jks
          MEDIARENAMER_KEYSTORE_PASSWORD: ${{ secrets.MEDIARENAMER_KEYSTORE_PASSWORD }}
          MEDIARENAMER_KEY_ALIAS: ${{ secrets.MEDIARENAMER_KEY_ALIAS }}
          MEDIARENAMER_KEY_PASSWORD: ${{ secrets.MEDIARENAMER_KEY_PASSWORD }}
          MEDIARENAMER_EXPECTED_SHA256: ${{ vars.MEDIARENAMER_EXPECTED_SHA256 }}
        run: scripts/package-signed-release.sh
      - name: Publish
        env: { GH_TOKEN: "${{ github.token }}" }
        run: gh release create "$GITHUB_REF_NAME" dist/*.apk dist/*.sha256 --prerelease --generate-notes
```

## One-time migration
Debug-signed builds (any earlier alpha) cannot be updated by a release-signed build, and the old debug key is not recoverable from CI. Users must **uninstall and reinstall once**. From then on, every build signed with the same keystore updates in place. Do not lose or rotate the keystore.

Settings: app data is deleted on uninstall and backup is disabled (`allowBackup=false`), so appearance settings are lost in the one-time reinstall. The TMDB key is deliberately excluded from backup/transfer and must be re-entered; no tool here extracts or exports it. Rename journals are also app-private, so finish or undo batches before reinstalling.
