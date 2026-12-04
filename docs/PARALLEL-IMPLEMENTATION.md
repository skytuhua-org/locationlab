# Parallel implementation control plan

Status: implementation not started. Four workstreams, one maintainer. The previous sequential plan is preserved only for research provenance. Current source paths, contracts and ownership are here.

## Workstream ownership (exclusive)

| Agent | Branch | Owned paths | Main products | Depends on |
|---|---|---|---|---|
| 01 | `agent/01-gpx-replay` | `Sources/ReplayCore/**`, `Tests/ReplayCoreTests/**`, `Fixtures/GPX/**`, `docs/evidence/agent-01.md` | GPX import + strict/generated replay | Frozen contracts |
| 02 | `agent/02-driving-traffic` | `Sources/DrivingCore/**`, `Tests/DrivingCoreTests/**`, `Fixtures/Routes/**`, `docs/provider-policy-review.md`, `docs/evidence/agent-02.md` | Route normalization, driving timeline + suffix | Frozen contracts |
| 03 | `agent/03-device-runtime` | `Sources/DeviceRuntime/**`, `Tests/DeviceRuntimeTests/**`, `Observer/**`, `docs/device-matrix.md`, `docs/third-party-notices.md`, `docs/evidence/agent-03.md`, `docs/evidence/device-*.md` | Runtime, backend adapter, independent observer | Frozen contracts; hardware gate |
| 04 | `agent/04-app-integration` | `Sources/AppModel/**`, `Tests/AppModelTests/**`, `App/**`, `AppUITests/**`, `project.yml`, `docs/evidence/agent-04.md`, `docs/evidence/integration-*.md` | UI, session orchestration, integration tests | Frozen contracts; final binding after merges |

Maintainer-owned: root `Package.swift`, `Sources/LocationContracts/**`, `Tests/LocationContractsTests/**`, CI, scripts, common docs, `.gitignore`, release decisions. Agent 03 may request native dependency/project changes; agent 04 can make approved Xcode target changes only after documenting them and coordinating. No agent edits another branch directly. A PR with unowned paths is blocked unless separately authorized.

## Wave 0: common base (starter)

One root SwiftPM manifest, shared immutable contracts, four intentionally unavailable starter modules, iOS app/observer skeleton, generated project spec, CI jobs, security docs, synthetic fixtures, plans and worktree/publish scripts. Run `Scripts/test.sh` on each worktree before changing anything. GitHub `main` must contain exactly the same commit from which all four work branches are created. Check `git merge-base main <branch>` equals that commit before starting. No live requests, signing, or physical session in baseline.

## Wave 1: four agents in parallel

- Agent 01: A01-A06 offline GPX parser/compiler/tests, no hardware.
- Agent 02: B01-B07 normalization/physics/suffix/evidence; external provider activation gated, fixtures always available.
- Agent 03: C01-C05 deterministic clock/runtime/adapter/observer; C06-C08 device/policy work only where prerequisites exist. Do not block preview on hardware.
- Agent 04: D01-D05 app state, UI, fake dependencies, preview and UI tests; D06 refresh orchestration against fake protocols, no concrete module wait.

Each opens draft PR early with status table and writes small commits. The maintainer reviews agents 01-03 independently. Each test suite should compile/run against original shared contracts. Agent 04 tests only fake dependencies at this stage. A blocker on one workstream does not authorize another agent to edit its files. No new agents spawned. If hardware/provider approval is missing, mark tasks BLOCKED and retain unavailable production adapter; do not close the release gate.

## Wave 2: integration using the same four-agent limit

Merge Agent 01, then 02, then 03 (or review 02/03 in parallel; order is deterministic for integration). Keep `main` green on Swift tests and unsigned iOS build CI. Each agent updates its own branch from current main using a normal merge if needed; no history rewrite. After these PRs land, Agent 04 merges `main` into its branch and switches composition root to actual concrete implementations. Use actual parser/compiler/preview backend in integrated test. Agent 04 does not alter other modules; file reproducible defects on their existing workstream issues and let the owner fix them in a follow-up branch. At most four active implementation workers at any time.

## Integration gate table

| Gate | Pass evidence | Owner | Blocked until |
|---|---|---|---|
| G0 Base | `Scripts/test.sh`, iOS unsigned CI build, worktrees at common base | Maintainer | remote publication/macOS CI |
| G1 GPX | valid 1.0/1.1, timed dwell, segment gaps, invalid input, no external XML, exact duration and hash tests | 01 | green unit suite |
| G2 Driving | per-edge annotation alignment, congestion slowdown, route geometry, velocity/acceleration constraints, suffix continuity | 02 | green offline tests |
| G3 Runtime | fake clock drift, pause, one-in-flight, timeout, clear, stale reply, boundary, splice tests; preview truthful | 03 | green offline tests |
| G4 Integrated preview | app builds/launches, file picker, map, fixed/GPX/route controls, stale/unknown states, UI/accessibility tests | 04 | 01-03 merged and iOS simulator validation |
| G5 Physical setter | independent observer set A/B/hold/clear on exact device and OS, acknowledged vs observed traces | 03 + 04 | signed device, reviewed connection, pairing/setup |
| G6 Physical movement | measured 1h GPX/route, screen locked/other app, failure/recovery and restore outcomes | 03 + 04 | G5 + user hardware and entitlement/policy review |
| G7 Live routing | authorization and attribution, region coverage, restricted credentials, traffic refresh/continuity and rate tests | 02 + 04 | explicit provider permission; no live CI |
| G8 Release | all intended modes tested on exact release build, security/license inventory, support matrix and restrictions reviewed | Maintainer | G1-G7 and license decision |

Only offline preview may be labeled working when G1-G4 pass. No phone-only production claims if G5/G6 fail. No live traffic label until G7. If a provider cannot authorize this use, the app must retain an honest synthetic/offline preview or allow locally supplied authorized routing data; do not silently substitute it for live traffic. No release tag merely because CI is green.

## How to dispatch four agents

Use four separate sessions with the same repository origin and distinct worktrees. In each session paste the matching file path and this instruction (do not give all four tasks to one worker):

```
You are Agent 0N in LocationLab. Read AGENTS.md, docs/PARALLEL-IMPLEMENTATION.md,
docs/CONTRACTS.md and your docs/agents/0N-*.md. Verify branch and owned paths.
Implement every non-blocked task in order using red/green/full tests and small
commits. Use the frozen interfaces, no shared-file changes, no extra agents,
no live provider or hardware claims from mocks. Record precise validation and
blocked gates in docs/evidence/agent-0N.md. Push only your branch and open a
Draft PR against main. Stop at handoff; do not merge or overwrite other work.
```

Each agent has exact step-level instructions and explicit tests in its assigned plan. No task is completed simply by documenting it. A task that requires actual hardware/credentials may be marked BLOCKED only with reason, attempted safe checks, and a deterministic alternative tested offline.

## Contract change protocol

1. File an issue named `Contract change: <type>` with original/new signature, invariant, reason, and affected owners; include a failing synthetic test.
2. Maintainer reviews and makes a small main PR containing shared contract/test changes and migration notes. Never have two feature agents independently modify shared types.
3. Maintainer records new contract base SHA and informs all four agents. Each merges main into its branch and reruns package tests. No merge until everyone dependent confirms compile.

## Definition of done for a PR

All owned task checks completed or explicitly blocked; no unapproved files; unit tests pass offline; macOS builds and UI tests pass or explicitly NOT RUN; actual evidence recorded with commit and exact commands; no secrets/private traces; mocks cannot masquerade as real; public documentation labels feature gates. Review the diff against plan. Integration owner may not mark release passed without full physical and provider evidence.
