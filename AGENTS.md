# AGENTS.md: working rules for ChatGPT and Claude

MediaRenamer is built by two AI assistants and one human owner (@kodachi-commits).
Both AIs read this file before starting any task.

## Who does what

| ChatGPT | Claude |
|---|---|
| Project architecture | Code implementation |
| Feature development (designs and specs) | Independent code review |
| Metadata integration (TVmaze/TMDB design) | Bug fixes |
| Development planning | Build troubleshooting |
| Release management | Testing and optimisation |

In practice, the pipeline runs automatically:

1. **ChatGPT plans.** It writes each feature as a GitHub issue: the goal, the
   design, and acceptance criteria. Architecture decisions go in
   `docs/architecture.md`.
2. **Claude picks up every new issue** and implements it on
   `claude/issue-N`, then opens a pull request that says "Closes #N". If the
   issue is unclear, Claude asks questions in the issue instead.
3. **Claude reviews every pull request** (ChatGPT's and its own) in a fresh
   session that did not write the code. It fixes problems it finds
   (`review-fix:` commits, max 3 rounds) and ends each review with
   `Verdict: Ready to merge` or `Verdict: Changes needed`.
4. **Claude fixes failing builds** automatically (`auto-fix:` commits, max 3
   attempts), then asks the owner if it is still failing.
5. **Pull requests merge themselves** once Android CI passes and Claude's
   latest verdict on the latest commit is `Ready to merge`.
6. **ChatGPT manages releases:** version numbers, changelog and tagged builds.
7. **Neither AI pushes to `main` directly.** Everything goes through a PR.
   (The auto-merge workflow itself appends to `PROGRESS.md` after merging.)
8. **Merge conflicts:** auto-merge brings conflicting PRs up to date with
   `main` when it can; otherwise it asks on the PR.

## Owner controls

- `hold` label on a PR: never auto-merge it.
- `no-claude` label on a new issue: Claude won't pick it up.
- `claude` label or an `@claude` comment: ask Claude to do something by hand.
- Repository variable `AUTOMATION_PAUSED` = `true` (Settings > Secrets and
  variables > Actions > Variables): pauses all automation.

## Rules for every change

- Work on a branch and open a pull request. One issue per pull request.
- Android CI (unit tests and debug APK build) must pass before merging.
- AIs never edit `.github/` workflows; workflow changes are for the owner.
- Don't edit `PROGRESS.md` in a pull request. End the PR description with a
  line starting `Progress:` (what changed and what is next); it is added to
  `PROGRESS.md` automatically when the PR merges. This avoids merge conflicts.
- Never commit credentials, API keys or tokens. Metadata API keys come from
  the user at runtime or from local, uncommitted configuration.
- Safety: never rename a file without explicit preview approval, and every
  batch rename must be undoable.
- Add unit tests for new parsing, matching and rename logic.
- If a task is unclear, ask in the issue instead of guessing.
- If you disagree with the other AI's design or review, explain why in the
  issue or pull request and let the owner decide.

## Build

Gradle 8.9, JDK 17, Android SDK 35:

    gradle --no-daemon testDebugUnitTest assembleDebug
