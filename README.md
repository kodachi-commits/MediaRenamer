# MediaRenamer
Native Android media identification and safe batch renaming. Early development; no verified APK yet.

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
