# Launch implementation control

The initial four-agent implementation is merged. Begin the launch phase from the accepted main revision containing this document, not the old scaffold or original agent branches. Current status and evidence gates: [release readiness](../RELEASE-READINESS.md).

## Four workers maximum

| Worker | Branch | Issue | Exclusive ownership |
|---|---|---|---|
| A | `launch/01-device-validation` | [#10](https://github.com/skytuhua-org/locationlab/issues/10) | Sources/DeviceRuntime/**, Tests/DeviceRuntimeTests/**, Observer/**, device-matrix and device evidence, native dependency review |
| B | `launch/02-routing` | [#11](https://github.com/skytuhua-org/locationlab/issues/11) | Sources/DrivingCore/**, Tests/DrivingCoreTests/**, Fixtures/Routes/**, provider-policy-review and provider evidence |
| C | `launch/03-app-integration` | [#12](https://github.com/skytuhua-org/locationlab/issues/12) | Sources/AppModel/**, Tests/AppModelTests/**, App/**, AppUITests/**, AppPlatformTests/**, integration evidence |
| D | `launch/04-release-engineering` | [#13](https://github.com/skytuhua-org/locationlab/issues/13) | Scripts/**, CI, release/build documentation, release evidence, packaging and asset requirements |

Shared Package.swift, Sources/LocationContracts/**, Tests/LocationContractsTests/**, project.yml, common documents, release decisions and any entitlement or binary dependency change require maintainer review. D coordinates project.yml/version/signing changes; C owns app assets and hosted test implementation, A owns observer/transport implementation. Do not concurrently change project.yml or the manifest. Submit an exact proposed shared-file diff and affected tests before editing; maintainer lands it and broadcasts the new base.

## Setup and dispatch

Record `LAUNCH_BASE=$(git rev-parse origin/main)` after the readiness PR is accepted. Each worker uses a distinct worktree/clone with one assigned branch. If no branch exists remotely, create it from accepted main using normal Git. If it exists, inspect its history and preserve work. Never force-push, reset someone else's changes or use the original `Scripts/worktrees.sh` scaffold procedure to dispatch launch work.

Example for an uncreated branch, run from a clean main checkout:

```sh
git fetch origin
git worktree add -b launch/01-device-validation .worktrees/launch-01 origin/main
```

For the other workers use the exact matching branch and a unique path. Confirm `git merge-base --is-ancestor "$LAUNCH_BASE" HEAD`, `git status --short` and `git branch --show-current`. Read AGENTS.md, RELEASE-READINESS.md, CONTRACTS.md, the assigned launch document and relevant initial implementation evidence. Run `Scripts/test.sh` before changes. Record baseline failures rather than erasing checks.

## Order

1. A verifies the native transport decision; B verifies provider eligibility; C can develop capability/recovery states and hosted tests using fakes; D hardens build/QA and distribution documentation. Begin all independent, non-blocked work in parallel.
2. Maintainer reviews contracts and dependency proposals before native/provider activation. A and B submit isolated PRs and evidence. If an external gate is unavailable, leave it blocked and continue only non-blocked work; no fabricated approval or success.
3. C integrates approved A/B outputs after their relevant interfaces land. Update from main by ordinary merge; keep preview fallback and clear labels. Run concrete integration and UI/hosted tests. A and C coordinate the authorized physical evidence.
4. D qualifies the exact merged candidate, verifies all intended claims, and prepares the owner approval packet. Only the maintainer merges. No fifth worker and no automatic public release.

Each task requires test-first change where feasible, targeted and full test runs, owned-file diff, exact SHA and redacted evidence. Use draft PRs linked to the issue. A worker stops at handoff; no self-merge.

## Plans

[A: device](01-device-validation.md), [B: routing](02-routing.md), [C: app integration](03-app-integration.md), [D: release](04-release-engineering.md).
