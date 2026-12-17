# MediaRenamer
Native Android media identification and safe batch renaming. **Alpha: not yet run on a device or emulator by us.** Nothing is renamed without explicit preview approval, and every batch can be undone.

Current version: `0.1.0-alpha.3` (versionCode 4), debug-signed only until the owner sets up release signing (see `docs/signing.md`). Build with Gradle 8.9, JDK 17 and Android SDK 35: `gradle --no-daemon testDebugUnitTest assembleDebug`. CI (`.github/workflows/android.yml`) runs the unit tests and assembles the debug APK; see PROGRESS.md and the evidence below.

## Testing and release status

- **Unit tests:** run in CI on every push/PR (offline, fake transport/storage).
- **CI evidence:** Android CI #54 ([run 48574740523](https://github.com/kodachi-commits/MediaRenamer/actions/runs/48574740523)): the build job succeeded, including `gradle --no-daemon testDebugUnitTest assembleDebug` and the artifact upload (rechecked 2026-12-17). That run says nothing about emulator execution or `androidTest` compilation, which are not claimed from it.
- **Outstanding:** persistent release signing (owner setup, see `docs/signing.md`) and verification on a real device (folder grant, rename, undo, restart recovery) are both still to do.
- **Emulator smoke tests (written, NOT yet executed):** `app/src/androidTest/.../SafRenameSmokeTest.kt` exercises the real `SafDirectoryStorage` and `RenameTransaction` against a disposable test-only `DocumentsProvider` in the test APK's cache (never user files): grant, rename, undo, target collision, restart recovery (rename happened / did not happen) and revoked permission. Run on an emulator or device with `gradle connectedDebugAndroidTest`. CI does not run them yet because workflow changes are owner-only; an emulator job (e.g. `reactivecircus/android-emulator-runner`) needs adding to `.github/workflows`. Compilation is checked with `assembleDebugAndroidTest`.
- **Not tested:** physical devices, real storage providers (SD/USB/cloud), live TVmaze/TMDB APIs.
- **Signing/updates:** updates need the same signing certificate. Likely cause of failed updates (unconfirmed until fingerprints are compared): ephemeral debug keys. Persistent release signing is wired in `app/build.gradle.kts` (env-only secrets) with `scripts/package-signed-release.sh`; owner setup, a proposed release workflow and the one-time reinstall migration are in `docs/signing.md`. No signed release exists yet.
- **Packaging:** `scripts/package-release.sh` builds on the current commit and writes `dist/MediaRenamer-<version>-debug.apk` and a `.sha256`. The APK is signed with the Android **debug** key (no release keys exist or are committed). Publish a prerelease only from the exact tagged commit after CI is green.

## Metadata lookup (status)

`app/.../metadata` has TVmaze (no key) and TMDB (user-supplied v3 key) clients, an injectable HTTPS transport (10s connect / 15s read timeouts, cancellable, 2 MB cap), explicit error kinds (network, timeout, 429 with Retry-After, unauthorized, not found, server, bad response, missing key) and a candidate matcher. Candidates carry provider ID, title, year, episode title and confidence. Only a clearly best exact title/year/episode match is marked preferred; anything ambiguous needs user selection. Nothing is renamed automatically.

The TMDB key is entered at runtime, kept in app-private storage (`PrivateApiKeyStore`), excluded from backup and device transfer, and redacted from errors. It is never committed or logged.

## Preview UI (status)

The read-only preview now looks up each selected file: TVmaze needs no key; TMDB needs a key you enter under Settings (see "Settings, persistent key and appearance"; the key is app-private, never logged or backed up, and never shown once saved). Each file shows loading, no match, error (with Retry) or a list of candidates. Your choice is explicit: even a "suggested" candidate is not selected until you tap it. Failures keep the local filename hints. Network calls run off the main thread; changing the file list, the key, retrying, or stopping the activity cancels in-flight requests, and late results are ignored (`PreviewController`).

Status: unit-tested offline only (fake transport, UI state transitions, stale result rejection). Not tested against the live APIs or on a device. This section describes the lookup layer as first built; renaming is handled by the later sections. No broad storage permission is requested; folder access comes only from the user's `ACTION_OPEN_DOCUMENT_TREE` grant. The parser is untouched (issue #5 owns it).

## Rename planning (status)

`RenamePlanner` (pure Kotlin, no I/O) turns explicitly selected metadata plus the original file name into proposed names. Presets: movie `Title (Year)`, TV `Show - S01E02 - Episode Title`, and simple TV `Show - S01E02` (`NamingPreset.TV_SIMPLE`). The original extension is kept, invalid/control characters are replaced, empty or dot-only names are rejected, and names are bounded to 255 UTF-8 bytes without losing the extension. Formatting is locale-independent.

Each entry is `READY`, `UNCHANGED`, `SKIPPED`, `UNMATCHED`, `CONFLICT` or `BLOCKED`, with reasons. Duplicate targets, case-insensitive collisions and existing sibling names (including unselected files) are conflicts; swaps, cycles and chains are rejected for now. If the folder listing is unavailable, entries are `BLOCKED` rather than assumed safe. The planner itself never renames anything or requests permission; its output is shown in the preview UI and executed only after approval (see "Rename, recovery and undo UI"). Status: unit-tested only.


## Storage safety and undo journal (status)

`app/.../storage` holds the foundation for renaming; this layer is now used by the rename UI below.

- `DirectoryStorage` is the adapter for ONE directory the user granted via `ACTION_OPEN_DOCUMENT_TREE`. `SafDirectoryStorage` implements it with `DocumentsContract` (its helper persists only tree grants; `MainActivity` uses it when you choose a folder). Parents are never inferred from single-document URIs, so individually picked files stay read-only.
- `RenameTransaction.preflight/execute` lists ALL siblings (including unselected files) and blocks on: revoked grant, listing failure/incomplete listing, duplicate document ids, file not in the granted tree, folders, rename capability false or unknown, changed names, existing targets (case-insensitive), duplicate targets, and case-only changes (blocked for now). It re-lists immediately before each mutation.
- `FileJournalStore` writes one JSON file per batch in app-private storage (temp file, fsync, atomic move) with batch id, tree id, document ids, original/requested names, returned URI/name, per-item state (`QUEUED, PENDING, APPLIED, FAILED, AMBIGUOUS, UNDOING, UNDONE`) and error. Intent (`PENDING`) is saved before each rename and the result after. If a journal write fails, no further rename is attempted. It never deletes or evicts batches and stores no secrets.
- After every rename the result is verified with a fresh listing. A provider that returns a different name/URI than requested, or an unverifiable result, makes the item `AMBIGUOUS` and the batch stops. `recover` resolves interrupted `PENDING`/`UNDOING` items from a fresh listing without retrying; anything uncertain stays `AMBIGUOUS` until `confirm` records an explicit user decision.
- `undo` runs in reverse order, only when no entries are unresolved, re-checks that the file still has its renamed name and that the original name is free, and stops at the first problem. Nothing is deleted or overwritten. Undo is therefore not guaranteed: it can be blocked by a collision (the original name is now taken, or the renamed file changed or moved) or by unresolved provider state (`AMBIGUOUS`/interrupted entries, unreadable journal files). In those cases it stops, reports why and keeps the journal; fix the folder in a file manager, refresh and retry.

### Provider limitations
SAF has no atomic "rename without overwrite" guarantee, and providers differ: some auto-rename on collision (e.g. "name (1)"), some change the document id/URI on rename, some report stale or partial listings, and `FLAG_SUPPORTS_RENAME` may be absent. We re-list around each mutation, treat any surprise as uncertainty, and cannot rule out a race with another app between the last check and the rename. Case-only renames are blocked because case-insensitive providers may handle them inconsistently.

### Manual device test plan (not yet run)
1. Grant a test folder on internal storage and on an SD card/USB or cloud provider; confirm the grant survives an app restart and that revoking it blocks preflight.
2. Rename two files via a debug harness; check the journal file and that names match.
3. Pre-create a file with the target name; confirm the batch is blocked and nothing changes.
4. Kill the app between intent and result (debugger breakpoint); restart, run `recover`, confirm no retry and a correct state.
5. Rename on a provider that changes the URI/name; confirm `AMBIGUOUS` handling.
6. Undo; then repeat with the original name occupied and confirm undo stops.

## Rename, recovery and undo UI (status)

Implemented in `RenameSession` (UI-independent, unit-tested with a fake provider) and `MainActivity`. **Not run on a device; not tested against live APIs or real storage providers.** Unit tests (fake storage and journal, queued fake executor) and `assembleDebug` only.

- **Folder grant:** "Choose folder to rename (recommended)" uses `ACTION_OPEN_DOCUMENT_TREE` and persists a read/write grant; the tree URI is remembered and re-attached on restart. The folder listing and recovery run off the main thread. The single-file picker ("Select individual files (read-only preview, cannot rename)") stays read-only; while no folder is granted the app shows a persistent read-only explanation with a "Grant folder to enable renaming" button: no folder is known, so nothing can be renamed.
- **Preview:** every media file shows original name, proposed name, status and reasons (conflict, missing metadata, no selection, and case-only renames which are shown as blocked by storage). Metadata is only used when you explicitly select it; presets are Auto/Movie/TV/TV simple.
- **Approval:** "Review rename" opens a dialog listing the exact count, folder and every old/new name. Only that immutable batch is executed. Changing any selection, preset, grant or folder listing discards the approval; a stale confirmation is refused. A re-preflight runs again at execution. Blocked, conflicting or incomplete plans cannot be approved.
- **Serialization:** all storage/journal work runs on one process-wide thread; while it runs, other controls are disabled and repeated taps are ignored.
- **Restart/lifecycle:** approvals are memory-only, so nothing is ever replayed after a restart. On startup or re-grant, interrupted `PENDING`/`UNDOING` entries of the same folder are reconciled from a fresh listing (no retry). `AMBIGUOUS` entries are shown with what the folder currently contains, and you may only record an answer the listing supports; otherwise fix things in a file manager, refresh, and answer then. New renames and undo are blocked while any entry of the same folder is unresolved or any journal file is unreadable.
- **Results and undo:** partial results and the full journal history are shown. "Undo batch" asks for confirmation of the exact reverse-order steps, stops at the first conflict, reports it and keeps the journal.

### Provider race limitation
Between the final listing check and `renameDocument` another app or the provider itself can still change the folder; SAF cannot guarantee an atomic no-overwrite rename. We verify afterwards and mark surprises `AMBIGUOUS`, but cannot prevent such a race.

### Manual device test instructions (not yet performed)
1. Install the debug APK, tap "Choose folder to rename (recommended)", pick a scratch folder with 2-3 video files plus a `.txt`; confirm only video files are listed.
2. Select a metadata candidate per file; check original/proposed names; choose different presets and confirm any open confirmation dialog closes.
3. Tap "Review rename", check the dialog lists exact names and count, cancel; confirm nothing changed. Review again and confirm; check files and journal history.
4. Pre-create a file with a target name, and a file differing only by case; confirm both are shown blocked and cannot be approved.
5. Kill the app during a batch of many files; restart; confirm recovery message, no repeated renames and sensible states.
6. Revoke the folder grant (system settings) and try to rename; confirm it is blocked. Re-grant the same folder and confirm recovery runs.
7. Undo a batch; repeat with an original name occupied and confirm undo stops and the journal remains.
8. Repeat on an SD card/USB or cloud provider and note any provider that renames oddly.

### UI layout (issue #24)
- Folder rename is the primary action; individual files are labelled read-only. In folder mode the metadata list says "Metadata selected (this is the title match, not the filename preview)" and a separate "Filename preview" section shows proposed names.
- "Review rename" and a status line are pinned below the scrolling list, so they stay visible with long lists. When disabled, the status line gives the reason (blocked/conflicting files, nothing selected, unresolved journal entries, busy, no permission); when enabled it shows the ready count. Approval, sibling checks, journal and undo are unchanged.
- On Android 15+ (edge-to-edge enforced) the layout pads by system-bar/cutout insets once; older versions get no extra padding (`Insets`).
- **Owner observation (2026-12-09, dev APK; historical, from the layout work in #24):** live TMDB returned plausible matches for The Electric State and The Shining. Renaming on a device has NOT been verified.
- Remaining device checks: confirm no overlap with status/navigation bars on Android 15 and on an older version (API 26-34), the pinned Review bar with a long list and keyboard open, and a real folder rename + undo.

### Settings, persistent key and appearance (issue #26)
- A "Settings" button on the main screen opens `SettingsActivity`; the key controls are no longer on the main screen. The key field is masked by default (checkbox shows what you are typing), with explicit "Save key" and "Remove key" (asks first). A saved key is never displayed or logged; the status line only says one is saved. Changing the key in Settings restarts lookups when you return.
- **Migration:** Settings reuses the existing `PrivateApiKeyStore` (file `credentials`, entry `tmdb_api_key`), so a key saved by an earlier build is kept with no migration step. It stays excluded from backup and device transfer (`allowBackup=false`, backup rules). A unit test pins the file/key names and the exclusions.
- **Appearance:** Follow system (default) / Light / Dark, stored in a separate non-secret `settings` preference. Applied through `AppTheme.Light`/`AppTheme.Dark` styles to the main screen, Settings, dialogs and system bars (status/navigation bar colours and icon contrast). Colours are in `res/values/colors.xml`; a unit test checks WCAG AA (4.5:1) text contrast for both palettes.
- **State note:** changing the theme recreates the main screen once you return to it, which drops unconfirmed in-memory state (metadata selections, any open approval). That is safe: nothing is renamed, the folder grant is re-attached and the journal recovered. Recreation is deferred while a rename/undo is running.
- **Packaging:** Settings shows the installed version. `scripts/package-release.sh` now reads the built APK with `aapt2 dump badging` and fails if its versionName differs from `app/build.gradle.kts`. We could not reproduce the earlier "0.1.0-dev" install: no `0.1.0-dev` string exists in the repository, so an old artifact built from an earlier commit is the likely cause; check the version in Settings after installing.
- **Not verified:** no device or emulator run (theme switching, bar icon colours, keyboard/masking behaviour), and the CI result is not claimed here; see the PR's checks.

Next: device verification and persistent release signing.

## alpha.3 startup crash fix (#28)

alpha.2 crashed on launch on Android 17 (NPE in `PhoneWindow.getInsetsController`, because the decor view did not exist yet). `applySystemBars` now goes through `window.decorView.windowInsetsController` (which creates the decor) with null-safe fallbacks, and cannot crash startup. Theme and API key preferences are untouched, so no data clearing is needed. `ColdLaunchTest` (androidTest, cold-launches both activities in every theme) was added but NOT yet executed (compiled only; CI has no emulator job). Version is now `0.1.0-alpha.3` (code 4); check it in Settings and verify the APK with `scripts/package-release.sh` before distributing.

## Associated subtitles (#32)

Settings has **Rename associated subtitles** (persistent, default on). When on, sibling `.srt` files (extension case-insensitive) of a video that is going to be renamed are renamed with it: new name = approved video target stem + the subtitle's original suffix + its original extension (`Movie.en.forced.SRT` becomes `Alpha (2001).en.forced.SRT`). Matching (`SubtitleMatcher`, pure) is conservative: the subtitle name must be the video's exact stem (case-insensitive) plus an optional suffix made only of a language code (ISO 639-1/-2/-3, optional region such as `pt-BR`) and/or `forced`, `sdh`, `cc`, `hi`, `default`. Anything else is untouched. A subtitle that matches more than one video (e.g. `Movie.en.srt` with both `Movie.mkv` and `Movie.en.mkv`), or two subtitles of one video with the same suffix, are rejected as ambiguous, left alone and listed in the preview.

Subtitles appear in the preview, the confirmation dialog and the journal as ordinary rename items after their video, so the existing sibling/collision checks, stale-plan rejection, preflight, recovery and reverse-order undo apply unchanged. A subtitle target that already exists, duplicates another target, is case-only or too long marks the row conflicting/blocked, which blocks the whole batch (nothing is overwritten). If a subtitle rename fails, the batch stops and the journal keeps what was applied; undo restores subtitles before their video. Toggling the setting discards any open approval. Unit-tested with fakes only; not run on a device.
