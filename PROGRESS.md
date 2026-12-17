# Development log
2026-12-09: Initial Android Kotlin scaffold, read-only Storage Access Framework selection, filename hints, parser tests and CI workflow. No verified build yet. Next: inspect CI, add TVmaze/TMDB clients, candidate confidence and safe rename/undo transaction design. Claude collaboration: use separate branches and PRs; no credentials in source.
2026-12-09: Added AGENTS.md (ChatGPT/Claude roles and rules), CLAUDE.md and full automation: new issues go to Claude, Claude reviews and fixes every PR, auto-fixes failing builds, and PRs auto-merge when CI passes and the review says Ready. Owner controls: hold and no-claude labels, AUTOMATION_PAUSED variable. Next: ChatGPT writes issues for TVmaze/TMDB clients and rename/undo design.
2026-12-09: Fixed unbalanced bracket in the `if:` condition of claude.yml so `@claude` mentions and the `claude` label work again. Next: confirm an `@claude` comment triggers a run.
2026-12-09: Issue #7: added TVmaze/TMDB clients, injectable transport, error states (incl. 429), candidate matcher with confidence, private key store with backup exclusions, and offline unit tests. Not wired to UI, not tested against live APIs or a device. Next: UI for key entry and candidate selection, then preview/undo rename design.
2026-12-09: #11 automated pushes now always get a real CI run and review. Next: watch #6 merge itself.
2026-12-09: #6 FilenameParser now recognises NxNN episodes (1x02, 10x05) while ignoring resolutions like 1920x1080; tests added. Next: TVmaze/TMDB clients.
2026-12-09: #14 Added metadata lookup and explicit candidate selection to the read-only preview with key entry and stale-result protection; next is pure rename planning and durable undo.
2026-12-09: #16 Added the tested pure rename planner and presets, with the README updated. Next is SAF preflight and a durable undo journal, then wiring plans into the preview UI.
2026-12-09: #18 Added the storage adapter, durable journal and rename/undo transaction layer with tests and docs; next is a preview-approved rename UI built on it.
2026-12-09: #19 auto-merge can now close linked issues. Next: ChatGPT continues with wiring rename plans into the preview UI.
2026-12-09: #21 Rename preview, confirmed execution, recovery and undo are wired into the UI with controller tests; next is verifying on a real device and release packaging.
2026-12-09: #23 Added unexecuted-but-compiling emulator SAF smoke tests, version 0.1.0-alpha.1 and a SHA-256 packaging script; next is the owner adding an emulator CI job, running the tests, and tagging the prerelease.
2026-12-09: #25 Folder rename is now the primary, discoverable flow with pinned Review status and API 35 inset handling; next is checking it on real Android 15 and older devices.
2026-12-09: #27 Added Settings screen with persistent masked TMDB key and light/dark/system theme, version 0.1.0-alpha.2 with APK version check; next is device verification of theming and a real folder rename.
2026-12-09: #29 Fixed the Android 17 startup crash in applySystemBars and bumped to alpha.3 (code 4); next is running ColdLaunchTest on an emulator and tagging the release.
2026-12-09: #31 Added env-only release signing, a verifying signed-release script and owner setup docs. Next: owner creates the keystore/secrets and approves the release workflow, then publish the first signed prerelease.
2026-12-10: #33 Subtitles are now renamed, previewed, journaled and undone together with their video, controlled by a Settings toggle; next is device verification and release.
2026-12-17: #35 README now matches the implemented rename flow and records CI #54; next is owner release-signing setup and real-device verification.
