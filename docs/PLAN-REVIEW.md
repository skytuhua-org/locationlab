# Four-agent implementation plan readiness review

> **Phase 1 archived.** Historical initial-phase instructions, retained for provenance and applicable technical requirements. The four original implementation PRs have merged. Do not dispatch or republish from this archived plan; follow the current [release readiness](RELEASE-READINESS.md) and launch workstreams instead.

Reviewed baseline: `eae97635ec80dadc64f5fc47480c6f1907b8df7a`.
Scope: all four original agent plans, shared Swift contracts, module stubs, package/project/test configuration, coordination rules, research and evidence gates. This is a planning correction, not feature implementation.

## Verdict

The original plans contain substantial task, ownership and test detail, but length alone did not make them safe to execute independently. Several remaining choices could produce mutually incompatible implementations or incorrect user-visible behavior. The original plans plus their mandatory execution specifications below form the reviewed instruction packets.

| Agent | Original plan | Required execution specification |
|---|---|---|
| 01 | [GPX/replay](agents/01-gpx-replay.md) | [Parser limits, diagnostics and numerical replay tests](agents/01-gpx-replay-execution.md) |
| 02 | [Driving/traffic](agents/02-driving-traffic.md) | [Provider shape, motion algorithm and suffix tests](agents/02-driving-traffic-execution.md) |
| 03 | [Device/runtime](agents/03-device-runtime.md) | [Deadlines, actor races, startup recovery and hardware gate](agents/03-device-runtime-execution.md) |
| 04 | [App/integration](agents/04-app-integration.md) | [Recovery storage, splice presentation and hosted tests](agents/04-app-integration-execution.md) |

Do not dispatch a worker with only the original Markdown file. Its execution specification is part of its assignment, not optional background reading. All original requirements remain unless an explicit correction below replaces them.

## Precedence and ownership

Shared Swift declarations remain the compile-time interface. The shared semantic contracts and original plan remain in force except for the specifically listed planning decisions below. The corresponding execution specification defines those decisions. Historical research does not override current source or these instructions. An implementation agent must request maintainer clarification through the existing contract-change process rather than edit a frozen type to fit an assumption.

No `LocationContracts` source or package manifest change is introduced by this review. Two narrowly scoped additions are authorized:

1. Agent 03 adds a DeviceRuntime-owned `SessionRunner(clock:backend:recoveryRequired:)` initializer while preserving the original constructor. Agent 04 consumes it only at the concrete composition root. Optional backend-health reporting also remains entirely inside DeviceRuntime.
2. Agent 04 owns `AppPlatformTests/**` and wires its hosted iOS unit-test target through already-owned project.yml. All other ownership boundaries remain unchanged.

These are documented additions to feature work, not claims that those APIs or test targets already exist in the scaffold. The four-agent maximum remains unchanged. This review creates no fifth implementation workstream.

## Decisions that replace ambiguous original instructions

| ID | Original risk | Binding decision | Owning packet |
|---|---|---|---|
| R01 | Per-point missing-time warnings exhaust the 10,000-diagnostic limit on ordinary long untimed GPX. | Aggregate once per code/track/segment, keep earliest point index, bound container counts, and test a 10,001-point untimed track. | 01, UI presentation in 04 |
| R02 | Outgoing-interval speed stored at knots interpolates into positive speed during recorded dwell. | Recorded-mode speed is nil in v1; preserve coordinate/time replay and display unavailable rather than false speed. | 01, 04 |
| R03 | Namespace handling, CDATA, duplicate scalar fields and invalid timestamps leave parser repair choices open. | Explicit namespace/version matching and duplicate-field rejection; malformed timestamps fail import; generated timing does not repair XML. | 01 |
| R04 | Distance-mismatch warning and B04 reference-speed rule disagree. | Provider/geometric distance mismatch above 10% uses geometric distance/duration with warning. | 02 |
| R05 | A closure test is named but its request/response handling is not defined. | Request closure annotation; reject reported closures/closed incidents in v1 instead of treating them as slow traffic. | 02 |
| R06 | An optional suffix-planning approach leaves speed continuity and hard-cap handling open. | Fixed-anchor forward calculation within backward hard/soft envelopes, with exact inequalities and infeasible-anchor rejection. | 02 |
| R07 | Positive-distance 0-to-0 cells and receive-after-download size checks can slip through. | Insert interior nodes between forced stops; enforce HTTP body cap during receipt. | 02 |
| R08 | Pause/stop deadlines and initial playback origin are unspecified. | Origin after accepted initial set; explicit prepare/set/clear/close budgets; pause settles in-flight progress; stop wins over stale completions. | 03 |
| R09 | An idle new process can return notActive although a previous process left device state unresolved. | Persist a non-sensitive unresolved Boolean and use recovery-only prepare/clear/disconnect without any location-setting command. | 03, 04 |
| R10 | Waiting for G5 before enabling any native operation prevents collecting G5 evidence. | Separate DEBUG-only, explicitly consented unverified validation composition; production verification gate stays closed. | 03, 04 |
| R11 | App still knows the original duration after runtime changes the route suffix. | Update a presentation-only timeline mirror after successful atomic splice; hide progress on revision mismatch. Runtime remains authoritative. | 03, 04 |
| R12 | Canceling a refresh after successful runtime commit can discard its UI reconciliation. | Atomic runtime success is not later reported as cancellation; same-session presentation reconciles the committed revision even when paused. | 03, 04 |
| R13 | Traffic freshness can freeze when UI polling stops or wall-clock time changes. | Monotonic age, stale after 360 seconds without accepted refresh, immediate stale on refresh failure, reevaluate on foreground. | 04 |
| R14 | Platform-only file access/storage tests and fixture-loading paths are absent. | Hosted AppPlatformTests target; explicit in-memory/#filePath fixtures; no undeclared Bundle.module. | 01, 02, 04 |
| R15 | A matching session generation alone does not prevent actor reentrancy errors. | Recheck phase, revision and operation tokens after every relevant await; bounded single writer and explicit health-loss handling. | 03 |

## Evidence from this review

All four original files were read in full, including their acceptance gates. The published main and four implementation branches were observed at the same baseline commit before this documentation branch was created.

The baseline Swift package was rerun locally on Swift 6.2.1, x86_64 Linux: ten XCTest tests passed, zero failed. They cover six shared-contract tests and four scaffold/status tests. They do not exercise completed GPX, driving, runtime or UI features because those implementations are still stubs.

A standalone probe compiled against the actual shared Geo/Timeline source reproduced R02. With coordinates `(0,0)` at seconds 0 and 10, then `(0,0.001)` at second 20, the original outgoing-speed-knot approach returns a stationary coordinate with modeled speed 5.559754011676647 m/s at second 5. Using nil recorded speeds retains that dwell and the exact twenty-second duration without asserting false motion.

The same shared model gives 111.19508023353293 meters for `(0,0)` to `(0,0.001)`, yielding 11.119508023353294 seconds at 10 m/s. Those values support the explicit replay oracle, not a survey-grade geodesic claim.

Provider request/closure fields were checked against the official Mapbox Directions and API overview documentation linked from Agent 02's execution specification. No live provider request, credential use, billing action or terms approval was performed.

Xcode compilation, simulator UI/hosted tests, physical-device transport and background operation were not run in this review. Any CI results on the documentation PR must be inspected separately; local tests do not establish GitHub Actions success.

## Dispatch after the planning revision is accepted

The maintainer merges the documentation PR through normal repository rules, then records the accepted main SHA. Each agent must merge or fast-forward that accepted main into its own work branch before implementation. Existing work must be preserved through a normal merge; do not reset, force-push or overwrite an implementation branch. The earlier bootstrap-base check now means the accepted planning revision, not permanently the original bootstrap commit.

Use the existing separate worktrees and maximum four workers. Each assignment must explicitly name its original plan and matching `-execution.md` file. Before writing code, the agent records the accepted planning SHA and verifies both files exist. Missing execution specifications mean a stale branch, not permission to proceed from memory.

Every task remains red test, implementation, green filtered suite, full suite, owned-path diff, small commit and factual evidence. A filter that executes zero tests is not a pass. Tests listed in the execution specifications are acceptance requirements to implement, not tests claimed to have passed during this review.

The packets are sufficiently specified for independent offline implementation and controlled native-integration work. Actual device compatibility, live provider authorization, signing, permitted background behavior and release approval remain evidence-dependent gates. Documentation cannot establish those outcomes in advance.
