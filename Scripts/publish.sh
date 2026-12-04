#!/usr/bin/env bash
# Run only from a clean, reviewed starter checkout with the organization's GitHub authorization.
# Creates a PUBLIC repository and publishes all tracked files. Never force-pushes or overwrites an existing repo.
set -euo pipefail
cd "$(dirname "$0")/.."
repo='skytuhua-org/locationlab'
mode="${1:-}"
if [[ "$mode" != --public-create && "$mode" != --resume-setup ]]; then
  printf 'Usage: %s --public-create | --resume-setup\n' "$0" >&2
  printf 'Review tracked contents before making this repository public. --resume-setup only for a repository created from this exact starter.\n' >&2
  exit 2
fi
command -v git >/dev/null || { echo 'Install Git.' >&2; exit 1; }
command -v gh >/dev/null || { echo 'Install GitHub CLI (https://cli.github.com/) and authenticate.' >&2; exit 1; }
gh auth status --hostname github.com >/dev/null 2>&1 || { echo 'Authenticate GitHub CLI with organization repository creation/administration permission: gh auth login' >&2; exit 1; }
branches=(agent/01-gpx-replay agent/02-driving-traffic agent/03-device-runtime agent/04-app-integration)
if [[ ! -d .git && ! -f .git ]]; then
  if [[ "$mode" == --resume-setup ]]; then echo 'Resume requires original Git checkout.' >&2; exit 1; fi
  git init -b main
  git add --all
  echo 'Files staged for initial commit; check git status and the public content before proceeding.'
  # The archive contains reviewed source only; ensure no extra private files were added before staging.
  git status --short
  git var GIT_AUTHOR_IDENT >/dev/null 2>&1 || { echo 'Configure Git author name/email, review staged files, then run git commit -m "chore: bootstrap LocationLab parallel implementation" and rerun this script.' >&2; exit 1; }
  printf 'Type PUBLISH to confirm every staged file is intended to be public: '
  read -r confirmation
  [[ "$confirmation" == PUBLISH ]] || { echo 'Cancelled.'; exit 1; }
  git commit -m 'chore: bootstrap LocationLab parallel implementation'
fi
[[ "$(git symbolic-ref --quiet --short HEAD || true)" == main ]] || { echo 'Use main checkout.' >&2; exit 1; }
[[ -z "$(git status --porcelain)" ]] || { echo 'Commit/review local changes before publication.' >&2; exit 1; }
# Reject common credential/private-data names among tracked files; this does not replace human review.
if git ls-files | grep -Ei '(^|/)(LocalSecrets|PrivateData|private-traces)(/|$)|(^|/)(\.env($|\.)|.*pairing-record)|\.(mobileprovision|p12|p8|pem|key|pairing|pairingfile)$' | grep -vE '(^|/)\.env\.example$'; then
  echo 'Potential private files are tracked. Abort.' >&2; exit 1
fi
if git ls-files '*.gpx' | grep -v '^Fixtures/GPX/'; then echo 'Unapproved GPX path tracked. Abort.' >&2; exit 1; fi
base="$(git rev-parse main)"
if [[ "$mode" == --public-create ]]; then
  if git remote get-url origin >/dev/null 2>&1; then echo 'origin already exists; refusing to create over it. Use --resume-setup only if exact starter was published.' >&2; exit 1; fi
  if gh repo view "$repo" --json nameWithOwner >/dev/null 2>&1; then
    echo "Repository $repo already exists. No changes made." >&2; exit 1
  fi
  # All new workstreams must share exactly the common base.
  for branch in "${branches[@]}"; do
    if git show-ref --verify --quiet "refs/heads/$branch"; then
      [[ "$(git rev-parse "$branch")" == "$base" ]] || { echo "Branch $branch has diverged; refusing initial publication." >&2; exit 1; }
    else
      git branch "$branch" "$base"
    fi
  done
  echo "Publishing PUBLIC repository $repo at $base."
  gh repo create "$repo" --public --description 'Native iOS location simulation research, GPX playback and traffic-aware route modeling.' --source . --remote origin --push
else
  origin="$(git remote get-url origin 2>/dev/null || true)"
  case "$origin" in
    "https://github.com/$repo"|"https://github.com/$repo.git"|"git@github.com:$repo.git"|"ssh://git@github.com/$repo.git") ;;
    *) echo 'Origin does not match the intended organization/repository; aborting.' >&2; exit 1;;
  esac
fi
remote_identity="$(gh repo view "$repo" --json nameWithOwner,visibility --jq '.nameWithOwner + " " + .visibility')"
[[ "$remote_identity" == "$repo PUBLIC" ]] || { echo "Remote identity/visibility mismatch: $remote_identity" >&2; exit 1; }
git fetch origin
[[ "$(git rev-parse origin/main)" == "$base" ]] || { echo 'Remote main does not match the exact local starter commit. No further mutations.' >&2; exit 1; }
for branch in "${branches[@]}"; do
  if git show-ref --verify --quiet "refs/remotes/origin/$branch"; then
    [[ "$(git rev-parse "origin/$branch")" == "$base" ]] || { echo "Remote branch $branch already has implementation work; refusing bootstrap mutation." >&2; exit 1; }
  fi
  if ! git show-ref --verify --quiet "refs/heads/$branch"; then git branch "$branch" "$base"; fi
  [[ "$(git rev-parse "$branch")" == "$base" ]] || { echo "Local branch $branch diverged; aborting setup." >&2; exit 1; }
  git push -u origin "refs/heads/$branch:refs/heads/$branch"
done
# Repository settings and issues are safe to retry during a partial bootstrap.
settings_ok=1
gh repo edit "$repo" --default-branch main --enable-issues --enable-squash-merge --enable-merge-commit=false --enable-rebase-merge=false --delete-branch-on-merge || settings_ok=0
issue_titles=(
  '[Agent 01] GPX import and replay compiler'
  '[Agent 02] Traffic-aware routing and driving timeline'
  '[Agent 03] Device runtime and independent observer'
  '[Agent 04] Native app, refresh and integration'
)
plans=(01-gpx-replay 02-driving-traffic 03-device-runtime 04-app-integration)
existing_titles="$(gh issue list --repo "$repo" --state all --limit 100 --json title --jq '.[].title')"
for i in 0 1 2 3; do
  title="${issue_titles[$i]}"
  if printf '%s\n' "$existing_titles" | grep -Fxq "$title"; then printf 'Existing issue: %s\n' "$title"; continue; fi
  gh issue create --repo "$repo" --title "$title" --body "Branch: \`${branches[$i]}\`

Read [AGENTS.md](https://github.com/$repo/blob/main/AGENTS.md), [parallel plan](https://github.com/$repo/blob/main/docs/PARALLEL-IMPLEMENTATION.md), [contracts](https://github.com/$repo/blob/main/docs/CONTRACTS.md), and [full implementation assignment](https://github.com/$repo/blob/main/docs/agents/${plans[$i]}.md).

- [ ] Verify base and owned paths
- [ ] Execute non-blocked task steps with red/green/full tests
- [ ] Record evidence and explicitly blocked hardware/provider gates
- [ ] Open draft PR against main; maintainer reviews and merges

No additional implementation agents. No changes to another workstream or frozen shared contracts without approval."
done
# Require CI and PR workflow. Approvals remain manual policy until an independent reviewer exists.
# Admin enforcement is false so the organization owner can recover from a broken CI configuration.
# Only configure during exact initial bootstrap; not a general-purpose protection overwrite tool.
protection_ok=1
if ! gh api --hostname github.com --method PUT "repos/$repo/branches/main/protection" --input - >/dev/null <<'JSON'
{
  "required_status_checks": {"strict": true, "contexts": ["package-tests", "ios-build"]},
  "enforce_admins": false,
  "required_pull_request_reviews": {"dismiss_stale_reviews": true, "required_approving_review_count": 0},
  "restrictions": null,
  "required_linear_history": true,
  "allow_force_pushes": false,
  "allow_deletions": false,
  "required_conversation_resolution": true
}
JSON
then
  protection_ok=0
  echo 'WARNING: branch protection could not be configured. Organization admin must apply it manually before agents merge.' >&2
fi
printf '\nRepository: https://github.com/%s\n' "$repo"
gh repo view "$repo" --json nameWithOwner,visibility,defaultBranchRef,url
printf '\nPublished branch refs:\n'
git ls-remote --heads origin main 'agent/*'
printf '\nWorkstream issues:\n'
gh issue list --repo "$repo" --state all --limit 10
if [[ "$settings_ok" != 1 || "$protection_ok" != 1 ]]; then
  echo 'Remote creation/push succeeded but one or more administrative settings were not confirmed. Review settings before implementation.' >&2
  exit 3
fi
printf '\nBootstrap published. Wait for CI evidence before merging. Run Scripts/worktrees.sh to dispatch four workers.\n'
