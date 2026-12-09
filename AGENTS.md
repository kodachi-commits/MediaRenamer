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

In practice:

1. **ChatGPT plans.** It writes each feature as a GitHub issue: the goal, the
   design, and acceptance criteria. Architecture decisions go in
   `docs/architecture.md`.
2. **The owner hands work to Claude.** Adding the `claude` label to an issue,
   or commenting `@claude`, starts Claude on it.
3. **Claude implements** on a `claude/...` branch and opens a pull request
   that links the issue.
4. **Claude reviews every other pull request** automatically (including
   ChatGPT's) and ends with "Ready to merge" or "Changes needed". Claude does
   not review its own pull requests; ChatGPT or the owner reviews those.
5. **Claude fixes failing builds.** If Android CI fails, the owner comments
   `@claude fix the build` on the pull request.
6. **ChatGPT manages releases:** version numbers, changelog and tagged builds.
7. **Only the owner merges.** Neither AI merges into `main` or pushes to it
   directly.

## Rules for every change

- Work on a branch and open a pull request. One issue per pull request.
- Android CI (unit tests and debug APK build) must pass before merging.
- Update `PROGRESS.md` with a dated line: what changed and what is next.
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
