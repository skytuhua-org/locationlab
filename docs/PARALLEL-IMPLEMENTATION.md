# Parallel implementation control plan

> **Phase 1 archived.** Historical initial-phase instructions, retained for provenance and applicable technical requirements. The four original implementation PRs have merged. Do not dispatch or republish from this archived plan; follow the current [release readiness](RELEASE-READINESS.md) and launch workstreams instead.

Historical status at plan creation: implementation not started. Four workstreams, one maintainer. The previous sequential plan is preserved only for research provenance. Current source paths, contracts and ownership are here. Read [PLAN-REVIEW.md](PLAN-REVIEW.md) before dispatch: every agent receives its original task sequence plus its mandatory execution specification. The review lists explicit corrections and authorized additions; other original requirements remain.

## Workstream ownership (exclusive)

| Agent | Branch | Owned paths | Main products | Depends on |
|---|---|---|---|---|
| 01 | `agent/01-gpx-replay` | `Sources/ReplayCore/**`, `Tests/ReplayCoreTests/**`, `Fixtures/GPX/**`, `docs/evidence/agent-01.md` | GPX import + strict/generated replay | Frozen contracts |
| 02 | `agent/02-driving-traffic` | `Sources/DrivingCore/**`, `Tests/DrivingCoreTests/**`, `Fixtures/Routes/**`, `docs/provider-policy-review.md`, `docs/evidence/agent-02.md` | Route normalization, driving timeline + suffix | Frozen contracts |
| 03 | `agent/03-device-runtime` | `Sources/DeviceRuntime/**`, `Tests/DeviceRuntimeTests/**`, `Observer/**`, `docs/device-matrix.md`, `docs/third-party-notices.md`, `docs/evidence/agent-03.md`, `docs/evidence/device-*.md` | Runtime, backend adapter, independent observer | Frozen contracts; hardware gate |
| 04 | `agent/04-app-integration` | `Sources/AppModel/**`, `Tests/AppModelTests/**`, `App/**`, `AppUITests/**`, `AppPlatformTests/**`, `project.yml`, `docs/evidence/agent-04.md`, `docs/evidence/integration-*.md` | UI, session orchestration, integration tests | Frozen contracts; final binding after merges |

Maintainer-owned: root `Package.swift`, `Sources/LocationContracts/**`, `Tests/LocationContractsTests/**`, CI, scripts, common docs, `.gitignore`, release decisions. Agent 03 may request native dependency/project changes; Agent 04 can make approved Xcode target changes only after documenting them and coordinating. PLAN-REVIEW authorizes Agent 04's hosted platform-test target and Agent 03's module-owned recovery initializer/health-reporting addition, preserving the original shared interfaces. Other changes still require the contract-change process. No agent edits another branch directly. A PR with unowned paths is blocked unless separately authorized.

## Wave 0: accepted common planning base

One root SwiftPM manifest, shared immutable contracts, four intentionally unavailable starter modules, iOS app/observer skeleton, generated project spec, CI jobs, security docs, synthetic fixtures, plans and worktree/publish scripts. The documentation-review PR must be accepted into main before dispatching its revised instruction packets. Record that accepted main SHA as PLANNING_BASE. Each work branch must contain it: verify `git merge-base --is-ancestor "$PLANNING_BASE" HEAD` succeeds in the assigned worktree. If necessary, merge or fast-forward accepted main; preserve existing work and never force-reset to the earlier bootstrap commit. Each agent records this planning SHA and verifies its original plan and matching execution file both exist.

Run `Scripts/test.sh` on every worktree before changing code. No live requests, signing, or physical session are part of this baseline check. After later shared changes, update through the contract-change process. Do not require all feature branch heads to remain identical once implementation commits begin.

## Wave 1: four agents in parallel

- Agent 01: A01-A06 offline GPX parser/compiler/tests, no hardware; read [original plan](agents/01-gpx-replay.md) and [execution specification](agents/01-gpx-replay-execution.md).
- Agent 02: B01-B07 normalization/physics/suffix/evidence; external provider activation gated, fixtures always available; read [original plan](agents/02-driving-traffic.md) and [execution specification](agents/02-driving-traffic-execution.md).
- Agent 03: C01-C05 deterministic clock/runtime/adapter, C06 observer, C07 conditional hardware verification, C08 evidence. Do not block preview on hardware; read [original plan](agents/03-device-runtime.md) and [execution specification](agents/03-device-runtime-execution.md).
- Agent 04: D01-D05 app state, UI, fake dependencies, preview and tests; D06 refresh orchestration against fake protocols, no concrete-module wait; read [original plan](agents/04-app-integration.md) and [execution specification](agents/04-app-integration-execution.md).

Each opens a draft PR early with status table and writes small commits. The maintainer reviews Agents 01-03 independently. Each test suite should compile/run against the frozen shared contracts. Agent 04 tests fake dependencies at this stage. A blocker on one workstream does not authorize another agent to edit its files. No new agents spawned. If hardware/provider approval is missing, mark the dependent tasks BLOCKED and retain unavailable production adapters; do not close the release gate or label a fake implementation native.

## Wave 2: integration using the same four-agent limit

Merge Agent 01, then 02, then 03 (or review 02/03 in parallel; order is deterministic for integration). Keep `main` green on Swift tests and unsigned iOS build CI. Each agent updates its own branch from current main using a normal merge if needed; no history rewrite. After these PRs land, Agent 04 merges main into its branch and switches composition root to actual concrete implementations. Use the actual parser/compiler/preview backend in the integrated test. Agent 04 does not alter other modules; file reproducible defects on their existing workstream issues and let the owner fix them in a follow-up branch. At most four active implementation workers at any time.

Cross-agent consistency checks include aggregated GPX diagnostics, nil recorded-speed presentation, exact suffix anchor/endpoint invariants, recovery-only clear behavior, and presentation-duration reconciliation after a committed splice. The execution specifications contain the exact tests. Agent 04 must not independently invent different semantics while integrating.

## Integration gate table

| Gate | Pass evidence | Owner | Blocked until |
|---|---|---|---|
| G0 Base | `Scripts/test.sh`, iOS unsigned CI build, work branches containing accepted planning base | Maintainer | macOS CI and accepted planning revision |
| G1 GPX | valid 1.0/1.1, timed dwell, segment gaps, invalid input, no external XML, exact duration and hash tests | 01 | green unit suite |
| G2 Driving | per-edge annotation alignment, congestion slowdown, route geometry, velocity/acceleration constraints, suffix continuity | 02 | green offline tests |
| G3 Runtime | fake clock drift, pause, one-in-flight, timeout, clear, stale reply, boundary, splice and startup-recovery tests; preview truthful | 03 | green offline tests |
| G4 Integrated preview | app builds/launches, file picker, map, fixed/GPX/route controls, stale/unknown states, hosted/UI/accessibility tests | 04 | 01-03 merged and iOS simulator validation |
| G5 Physical setter | independent observer set A/B/hold/clear on exact device and OS, acknowledged vs observed traces | 03 + 04 | signed device, reviewed connection, pairing/setup; consented DEBUG-only validation composition |
| G6 Physical movement | measured 1h GPX/route, screen locked/other app, failure/recovery and restore outcomes | 03 + 04 | G5 + user hardware and entitlement/policy review |
| G7 Live routing | authorization and attribution, region coverage, restricted credentials, traffic refresh/continuity and rate tests | 02 + 04 | explicit provider permission; no live CI |
| G8 Release | all intended modes tested on exact release build, security/license inventory, support matrix and restrictions reviewed | Maintainer | G1-G7 and license decision |

Only offline preview may be labeled working when G1-G4 pass. No phone-only production claims if G5/G6 fail. No live traffic label until G7. A reviewed DEBUG-only unverified device-validation composition may collect G5/G6 evidence with explicit operator consent; it is absent from Release and never opens the production gate by itself. If a provider cannot authorize this use, the app must retain an honest synthetic/offline preview or allow locally supplied authorized routing data; do not silently substitute it for live traffic. No release tag merely because CI is green.

## How to dispatch four agents

Use four separate sessions with the same repository origin and distinct worktrees. Supply the exact original and execution file paths from the Wave 1 table, plus the accepted PLANNING_BASE SHA. Do not give all four tasks to one worker. Use this instruction with the placeholders resolved:

```
You are Agent 0N in LocationLab. Read AGENTS.md, docs/PLAN-REVIEW.md,
docs/PARALLEL-IMPLEMENTATION.md, docs/CONTRACTS.md, your exact original agent
plan, and its matching -execution.md file in full. Verify branch, owned paths,
and that the supplied accepted PLANNING_BASE is an ancestor of your HEAD.
Implement every non-blocked task in order using red/green/full tests and small
commits. Include the execution specification's additional acceptance tests.
Use the frozen interfaces and only the reviewed module-owned additions.
No shared-file changes, extra agents, or hardware/provider claims from mocks.
Record precise validation and blocked gates in docs/evidence/agent-0N.md.
Push only your branch and open a Draft PR against main. Stop at handoff;
do not merge or overwrite other work.
```

A missing execution specification means a stale branch. A filtered test command must execute at least one matching test. No task is completed simply by documenting it. A task that requires actual hardware/credentials may be marked BLOCKED only with reason, attempted safe checks, and a deterministic alternative tested offline.

## Contract change protocol

1. File an issue named `Contract change: <type>` with original/new signature, invariant, reason, and affected owners; include a failing synthetic test.
2. Maintainer reviews and makes a small main PR containing shared contract/test changes and migration notes. Never have two feature agents independently modify shared types.
3. Maintainer records the new contract base SHA and informs all four agents. Each merges main into its branch and reruns package tests. No merge until everyone dependent confirms compile.

## Definition of done for a PR

All owned task checks and execution-specification acceptance tests completed or explicitly blocked; no unapproved files; unit tests pass offline; macOS builds and hosted/UI tests pass or explicitly NOT RUN; actual evidence recorded with commit and exact commands; no secrets/private traces; mocks cannot masquerade as real; public documentation labels feature gates. Review the diff against both packet files. Integration owner may not mark release passed without full physical and provider evidence.
