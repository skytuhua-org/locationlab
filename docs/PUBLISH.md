# Publish the initial repository and launch the four workstreams

> **Phase 1 archived.** Historical initial-phase instructions, retained for provenance and applicable technical requirements. The four original implementation PRs have merged. Do not dispatch or republish from this archived plan; follow the current [release readiness](RELEASE-READINESS.md) and launch workstreams instead.

Intended repository: `skytuhua-org/locationlab`, public. This is a proposed name chosen for the project, not a claim that the remote already exists. The connected GitHub account exposed the organization but the available integration could not create a repository, and the alternate authenticated terminal was unavailable. Therefore the starter is delivered as a local committed Git repository bundle and source ZIP. Nothing has been published to GitHub yet.

## 1. Inspect and initialize

Download `locationlab-starter.bundle` for the exact committed Git history (recommended). On a computer with Git, GitHub CLI (`gh`) and Swift 6:

```sh
git clone locationlab-starter.bundle locationlab
cd locationlab
git remote remove origin
# The bundle includes main and four agent branch heads. The initial publisher will
# recreate the four local branches from the exact main commit if necessary.
git status --short
git log -1 --oneline
Scripts/test.sh
```

The bundle clone's origin points at the local bundle file; removing that local-only origin is necessary before publishing. This does not delete or change any GitHub repository. Alternatively unzip `locationlab-starter.zip`, enter `locationlab-starter/`, inspect the source tree, and the publisher will initialize and commit the clean files using your Git identity after an explicit typed confirmation.

Review all content before publishing. The repo is public, so no pairing records, Apple ID info, signing material, private paths/GPX, API keys, device traces or real provider data should be staged. The supplied fixtures are invented. Public visibility does not decide a software license. `docs/third-party-notices.md` records the pending owner license decision. If you want an open-source license, choose it explicitly before accepting third-party contributions/releasing software.

## 2. Publish with organization permission

Install and authenticate GitHub CLI if necessary. Do not paste a token into chat or commit one.

```sh
gh auth login
# Confirm you have permission to create public repositories in skytuhua-org.
Scripts/publish.sh --public-create
```

The script creates the public repo only under the stated organization/name, uses local `main`, pushes the exact common commit and four `agent/` branches, creates four issues linking the detailed plans, attempts main branch protection (PR workflow, required CI checks, no force push/deletion, linear history), sets squash merging and automatic branch deletion, and prints actual remote metadata/refs/issues. It never force-pushes or knowingly overwrites an existing repository. The GitHub API or organization policy may refuse creation or administrative settings; any such failure is visible. If creation succeeded but a later step failed, run `Scripts/publish.sh --resume-setup` only from the original clean main checkout and only before agents have started. The script verifies matching public repository identity and exact base commit; it refuses diverged workstreams. If an empty repository was manually created beforehand, don't run the create script against it; use the maintainer procedure below.

If the organization uses a branch ruleset or requires reviewers, configure the additional rules in GitHub settings. The script requests zero mandatory approval count (all implementation agents may use the same GitHub identity, so forced independent approval could make merging impossible) but the documented workflow still requires maintainer review. Admins can recover from failed CI; no routine direct main pushes. Do not disable the checks to hide failures. GitHub Actions may need organization's policy permission. CI is provisioned but not remotely run until publication. No hardware/provider credentials in CI.

## 3. Four parallel worktrees and dispatch

```sh
Scripts/worktrees.sh
```

The four worktrees are `.worktrees/01-gpx-replay`, `.worktrees/02-driving-traffic`, `.worktrees/03-device-runtime`, `.worktrees/04-app-integration`. Start one implementation agent in each directory with the exact plan linked in README. Each branch has the same starting commit; never give two agents the same working directory. Agents can use separate clones instead if their harness manages worktrees independently; checkout only the matching branch. No fifth integration worker; Agent 04 performs integration after 01-03 are merged.

Use `git worktree list`, `git branch -av`, and `git merge-base main <branch>` to verify. Each worker runs `Scripts/test.sh`, reads AGENTS.md and its full assignment, and pushes only its branch. A draft PR cannot be opened until the agent has at least one distinct commit. GitHub issue links in the publication output correspond to the four workstreams. For each agent, use the prompt in `docs/PARALLEL-IMPLEMENTATION.md`.

## 4. Maintainer procedure if repository already created manually

If the intended repository has been created in GitHub UI as an empty PUBLIC repo (no README/license/gitignore), verify exact organization, public visibility and emptiness. From the reviewed local main checkout:

```sh
git remote add origin https://github.com/skytuhua-org/locationlab.git
git push -u origin main
Scripts/publish.sh --resume-setup
```

Do not use this path for an existing nonempty repository or replace a remote with unrelated history. If default branch is not main, use repository settings after pushing main. If any permission is unavailable, the organization admin must perform that step. No publishing with a personal-account fallback unless owner explicitly requests it.

## 5. Verification after publication

- Confirm repository owner and PUBLIC visibility, default branch main, four agent branches all initially equal main, exactly four workstream issues, Actions CI enabled, main protection set as intended, no secrets or user data in tracked files.
- Confirm `package-tests` and `ios-build` CI pass. Local SwiftPM tests were run in the starter environment; Xcode builds/UI tests require macOS and remain NOT RUN until actual execution. CI status cannot prove physical device injection or traffic licensing.
- No hardware or live provider claims from preview. Device matrix and provider-policy gates remain blocked until measured evidence/authorization. See current parallel plan.
