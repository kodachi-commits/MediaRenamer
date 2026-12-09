# MediaRenamer
Native Android media identification and safe batch renaming. Early development; no verified APK yet.

Build with Gradle 8.9, JDK 17 and Android SDK 35. CI runs unit tests and assembles a debug APK. The initial matching engine parses movie years and SxxExx episode identifiers; metadata lookup and storage UI are next. Never rename files without explicit preview approval.


## Metadata lookup (status)

`app/.../metadata` has TVmaze (no key) and TMDB (user-supplied v3 key) clients, an injectable HTTPS transport (10s connect / 15s read timeouts, cancellable, 2 MB cap), explicit error kinds (network, timeout, 429 with Retry-After, unauthorized, not found, server, bad response, missing key) and a candidate matcher. Candidates carry provider ID, title, year, episode title and confidence. Only a clearly best exact title/year/episode match is marked preferred; anything ambiguous needs user selection. Nothing is renamed automatically.

The TMDB key is entered at runtime, kept in app-private storage (`PrivateApiKeyStore`), excluded from backup and device transfer, and redacted from errors. It is never committed or logged.

Status: unit-tested offline with a fake transport only. There is **no UI wiring yet**, and it has not been tested against the live APIs or on a device. The initial CI run (48238158322) passed unit tests and debug assembly; artifact 16254060310 is a debug artifact, not device-tested and not a release. The parser is untouched (issue #5 owns it).
