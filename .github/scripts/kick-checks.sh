#!/usr/bin/env bash
# Usage: kick-checks.sh <branch> <pr-number>
# After an automated push, make sure Android CI and Claude's review run on the
# new commit. Pushes made with the workflow's GITHUB_TOKEN do not start other
# workflows by themselves, so start any that are missing.
set -euo pipefail
branch="$1"; pr="$2"
sha=$(gh api "repos/$GITHUB_REPOSITORY/branches/$branch" --jq .commit.sha)
sleep 30  # give GitHub time to start runs triggered by the push itself
# Runs stuck on "approval required" (GitHub does this for pushes made by the
# automation itself) don't count.
ci=$(gh run list --workflow android.yml --commit "$sha" --json conclusion --jq '[.[] | select(.conclusion != "action_required")] | length')
if [ "$ci" = "0" ]; then
  echo "Starting Android CI on $branch ($sha)"
  gh workflow run android.yml --ref "$branch"
fi
rv=$(gh run list --workflow claude-review.yml --event pull_request --commit "$sha" --json conclusion --jq '[.[] | select(.conclusion != "action_required")] | length')
if [ "$rv" = "0" ]; then
  echo "Starting Claude review for PR #$pr"
  gh workflow run claude-review.yml -f pr="$pr"
fi
