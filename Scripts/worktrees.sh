#!/usr/bin/env bash
# Create at most four isolated worktrees; never reset a branch or overwrite a directory.
set -euo pipefail
root="$(git -C "$(dirname "$0")/.." rev-parse --show-toplevel)"
cd "$root"
if [[ "$(git symbolic-ref --quiet --short HEAD || true)" != main ]]; then
  echo 'Run from the main checkout, not an agent worktree.' >&2; exit 1
fi
if [[ -n "$(git status --porcelain)" ]]; then
  echo 'Main checkout is not clean. Commit or review changes first.' >&2; exit 1
fi
if git remote get-url origin >/dev/null 2>&1; then
  git fetch origin
  if [[ "$(git rev-parse main)" != "$(git rev-parse origin/main)" ]]; then
    echo 'Main differs from origin/main; reconcile explicitly before creating worktrees.' >&2; exit 1
  fi
fi
branches=(agent/01-gpx-replay agent/02-driving-traffic agent/03-device-runtime agent/04-app-integration)
mkdir -p .worktrees
for branch in "${branches[@]}"; do
  path="$root/.worktrees/${branch#agent/}"
  if [[ -e "$path" ]]; then
    actual_root="$(git -C "$path" rev-parse --show-toplevel 2>/dev/null || true)"
    actual_branch="$(git -C "$path" symbolic-ref --quiet --short HEAD 2>/dev/null || true)"
    if [[ "$actual_root" == "$path" && "$actual_branch" == "$branch" ]]; then
      printf 'Existing worktree: %s (%s)\n' "$path" "$branch"; continue
    fi
    echo "Refusing to overwrite existing path: $path" >&2; exit 1
  fi
  if git show-ref --verify --quiet "refs/heads/$branch"; then
    git worktree add "$path" "$branch"
  elif git show-ref --verify --quiet "refs/remotes/origin/$branch"; then
    git worktree add -b "$branch" "$path" "origin/$branch"
  else
    echo "Creating new local branch from main: $branch"
    git worktree add -b "$branch" "$path" main
  fi
done
printf '\nFour assigned worktrees:\n'
git worktree list
