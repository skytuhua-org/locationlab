# LocationLab

Native iPhone location-simulation research and development project for authorized testing on devices you own. Intended modes: hold a selected coordinate, follow a road route with estimated traffic-aware timing, and replay a local GPX track at recorded speed. **This initial commit is a scaffold, not a working GPS changer.** There is no validated device injection, live routing or completed iOS app yet.

## Start here

Read [AGENTS.md](AGENTS.md), [the current parallel plan](docs/PARALLEL-IMPLEMENTATION.md), and [the shared contracts](docs/CONTRACTS.md). The previous [research](docs/research/2026-12-03-research-and-design.md) explains the design decisions and sources; its original sequential plan is historical and is superseded by the current branch ownership and Swift contracts.

| Agent | Workstream | Plan |
|---|---|---|
| 01 | GPX import and recorded timeline compilation | [Agent 01](docs/agents/01-gpx-replay.md) |
| 02 | Route normalization, motion, traffic and replanning | [Agent 02](docs/agents/02-driving-traffic.md) |
| 03 | Device bridge, session runtime, observer and hardware gates | [Agent 03](docs/agents/03-device-runtime.md) |
| 04 | Native UI, application model, refresh orchestration and integration | [Agent 04](docs/agents/04-app-integration.md) |

## Local development

Swift 6.0+ is required. Package tests run without iOS hardware, signing, secrets or provider credentials:

```sh
Scripts/test.sh
```

For the iOS simulator app and observer, use macOS with Xcode 16 or newer and XcodeGen 2.42+ (`brew install xcodegen`). Deployment target iOS 17.0 is a compilation floor only. Xcode 26+ is preferred for modern physical devices; select a version that supports the exact target OS. The Xcode project is generated, not committed.

```sh
Scripts/generate-xcode.sh
open LocationLab.xcodeproj
Scripts/build-ios.sh
# For UI tests, pick a simulator from xcrun simctl list devices available:
SIMULATOR_ID=<uuid> Scripts/test-ios.sh
```

The scaffold does not require a paid developer account for simulator builds. Configure signing locally for device builds; do not commit personal team IDs, provisioning profiles or secrets. Before real-device use, see [device support matrix](docs/device-matrix.md). Before live traffic, see [provider policy review](docs/provider-policy-review.md).

## Parallel development

Exactly four implementation branches start from the same scaffold commit. Use `Scripts/worktrees.sh` from a clean `main` checkout after publication; it creates separate directories in `.worktrees/` so concurrent agents do not share a working tree. Each agent reads only its assignment plus the common documents, implements test-first, and opens one or more draft PRs against `main`. No agent merges its own changes or edits another workstream's files without a separate approved contract change.

The maintainer integrates in order 01, 02, 03, 04; 01-03 can be reviewed independently. Agent 04 keeps the app compiling against dependency injection fakes until the other modules are merged. Device and provider gates may remain blocked while offline preview/core work proceeds.

## Publication / license

Planned GitHub repository: `skytuhua-org/locationlab` (public). This starter includes `Scripts/publish.sh` for a GitHub CLI-authenticated organization administrator. It creates the remote only if the name is available, pushes the scaffold and four branches, opens four workstream issues, and attempts branch protection. Inspect the public contents before using it. Do not publish a second copy or overwrite an existing repository. See [publication instructions](docs/PUBLISH.md).

A public repository is not automatically open source. Repository license is pending owner decision; no third-party application code is copied or bundled. See [third-party notices](docs/third-party-notices.md) and [security rules](SECURITY.md).
