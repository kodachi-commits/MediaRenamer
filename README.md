# MediaRenamer
Native Android media identification and safe batch renaming. Early development; no device-verified build yet. Android CI (unit tests and debug APK) succeeded on commit 7ccb14c (run 48266978949); the app has not been run on a device.

Build with Gradle 8.9, JDK 17 and Android SDK 35. CI runs unit tests and assembles a debug APK. The initial matching engine parses movie years and SxxExx episode identifiers; metadata lookup and storage UI are next. Never rename files without explicit preview approval.


## Metadata lookup (status)

`app/.../metadata` has TVmaze (no key) and TMDB (user-supplied v3 key) clients, an injectable HTTPS transport (10s connect / 15s read timeouts, cancellable, 2 MB cap), explicit error kinds (network, timeout, 429 with Retry-After, unauthorized, not found, server, bad response, missing key) and a candidate matcher. Candidates carry provider ID, title, year, episode title and confidence. Only a clearly best exact title/year/episode match is marked preferred; anything ambiguous needs user selection. Nothing is renamed automatically.

The TMDB key is entered at runtime, kept in app-private storage (`PrivateApiKeyStore`), excluded from backup and device transfer, and redacted from errors. It is never committed or logged.

## Preview UI (status)

The read-only preview now looks up each selected file: TVmaze needs no key; TMDB needs a key you enter in the app (masked field, saved in app-private storage, never logged or backed up, "Clear key" removes it; the saved value is never shown). Each file shows loading, no match, error (with Retry) or a list of candidates. Your choice is explicit: even a "suggested" candidate is not selected until you tap it. Failures keep the local filename hints. Network calls run off the main thread; changing the file list, the key, retrying, or stopping the activity cancels in-flight requests, and late results are ignored (`PreviewController`).

Status: unit-tested offline only (fake transport, UI state transitions, stale result rejection). Not tested against the live APIs or on a device. Nothing is renamed and no storage permission is requested. Next: pure rename planning and durable undo. The parser is untouched (issue #5 owns it).

## Rename planning (status)

`RenamePlanner` (pure Kotlin, no I/O) turns explicitly selected metadata plus the original file name into proposed names. Presets: movie `Title (Year)`, TV `Show - S01E02 - Episode Title`, and simple TV `Show - S01E02` (`NamingPreset.TV_SIMPLE`). The original extension is kept, invalid/control characters are replaced, empty or dot-only names are rejected, and names are bounded to 255 UTF-8 bytes without losing the extension. Formatting is locale-independent.

Each entry is `READY`, `UNCHANGED`, `SKIPPED`, `UNMATCHED`, `CONFLICT` or `BLOCKED`, with reasons. Duplicate targets, case-insensitive collisions and existing sibling names (including unselected files) are conflicts; swaps, cycles and chains are rejected for now. If the folder listing is unavailable, entries are `BLOCKED` rather than assumed safe. Nothing is overwritten or renamed, and no permission is requested. Status: unit-tested only; not yet shown in the preview UI. Next: SAF preflight and a durable undo journal.


## Storage safety and undo journal (status)

`app/.../storage` holds the foundation for renaming; **nothing in the UI uses it and no files are modified by the app yet.**

- `DirectoryStorage` is the adapter for ONE directory the user granted via `ACTION_OPEN_DOCUMENT_TREE`. `SafDirectoryStorage` implements it with `DocumentsContract` (persist-only-tree-grants helper included; unused so far). Parents are never inferred from single-document URIs, so individually picked files stay read-only.
- `RenameTransaction.preflight/execute` lists ALL siblings (including unselected files) and blocks on: revoked grant, listing failure/incomplete listing, duplicate document ids, file not in the granted tree, folders, rename capability false or unknown, changed names, existing targets (case-insensitive), duplicate targets, and case-only changes (blocked for now). It re-lists immediately before each mutation.
- `FileJournalStore` writes one JSON file per batch in app-private storage (temp file, fsync, atomic move) with batch id, tree id, document ids, original/requested names, returned URI/name, per-item state (`QUEUED, PENDING, APPLIED, FAILED, AMBIGUOUS, UNDOING, UNDONE`) and error. Intent (`PENDING`) is saved before each rename and the result after. If a journal write fails, no further rename is attempted. It never deletes or evicts batches and stores no secrets.
- After every rename the result is verified with a fresh listing. A provider that returns a different name/URI than requested, or an unverifiable result, makes the item `AMBIGUOUS` and the batch stops. `recover` resolves interrupted `PENDING`/`UNDOING` items from a fresh listing without retrying; anything uncertain stays `AMBIGUOUS` until `confirm` records an explicit user decision.
- `undo` runs in reverse order, only when no entries are unresolved, re-checks that the file still has its renamed name and that the original name is free, and stops at the first problem. Nothing is deleted or overwritten.

### Provider limitations
SAF has no atomic "rename without overwrite" guarantee, and providers differ: some auto-rename on collision (e.g. "name (1)"), some change the document id/URI on rename, some report stale or partial listings, and `FLAG_SUPPORTS_RENAME` may be absent. We re-list around each mutation, treat any surprise as uncertainty, and cannot rule out a race with another app between the last check and the rename. Case-only renames are blocked because case-insensitive providers may handle them inconsistently.

### Manual device test plan (not yet run)
1. Grant a test folder on internal storage and on an SD card/USB or cloud provider; confirm the grant survives an app restart and that revoking it blocks preflight.
2. Rename two files via a debug harness; check the journal file and that names match.
3. Pre-create a file with the target name; confirm the batch is blocked and nothing changes.
4. Kill the app between intent and result (debugger breakpoint); restart, run `recover`, confirm no retry and a correct state.
5. Rename on a provider that changes the URI/name; confirm `AMBIGUOUS` handling.
6. Undo; then repeat with the original name occupied and confirm undo stops.

Next: a preview-approved rename UI on top of this layer.
