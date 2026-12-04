# Agent 03 evidence: monotonic runtime and device feasibility

> **Phase 1 archived.** Historical agent report for the initial implementation. Subsequent maintainer corrections and integrated CI are recorded in [integrated-preview.md](integrated-preview.md). This report does not establish current release readiness.

Branch: `agent/03-device-runtime`  
Required base: `eae97635ec80dadc64f5fc47480c6f1907b8df7a`  
Validation machine: macOS, Apple Swift 6.3.3, `arm64-apple-macosx26.0`

## Implemented commits

- `25a962c` — deterministic monotonic clock primitives and controlled runtime fakes.
- `b541e05` — absolute-time playback state machine, bounded writer, preview truthfulness.
- `bdbc963` — pause/boundary/stall/stop/recovery/health behavior.
- `4a4e655` — atomic generated-driving splice transaction.
- `8c98a33` — preview and bounded device-service adapter interface.
- `f0aebd1` — independent observer app and bounded local recorder.
- `d6c858b` — task reference-cycle cleanup.
- `341be11` — writer drain-before-cancel reliability fix.
- `b5da39c` — bounded-operation cancellation races preserve operation outcomes and monotonic deadlines.

## Actual validation commands and results

- `swift test --filter RuntimeClockTests`: PASS, 6 tests.
- `swift test --filter SessionRunnerTests`: PASS, 12 tests, including initial-write latency and one-hour absolute-deadline drift proofs.
- `swift test --filter SessionFailureTests`: PASS, 24 tests.
- `swift test --filter DrivingSpliceTests`: PASS, 13 tests.
- `swift test --filter DeviceServiceBackendTests`: PASS, 10 tests.
- `Scripts/test.sh`: PASS, 75 tests, 0 failures (latest full run at `b5da39c`: 5.577 s test execution).
- Ten consecutive runs of `swift test --filter 'SessionFailureTests|DrivingSpliceTests|DeviceServiceBackendTests'`: 10 PASS, 0 failures.
- `git diff --check`: PASS.
- `Scripts/build-ios.sh`: PASS for both `LocationLab` and `LocationObserver`, Debug iOS Simulator, `CODE_SIGNING_ALLOWED=NO`.
- GitHub Actions on PR #9 at `f42e7d1`: `package-tests` PASS, `ios-build` PASS, `Devin Review` PASS.

XcodeGen was not initially installed on the validation machine, so the first iOS build attempt was NOT RUN with `Install XcodeGen: brew install xcodegen`. XcodeGen 2.49.0 was installed locally and the build script then succeeded. XcodeGen is build tooling only; no app dependency was added.


Representative red observations before implementation/fixes:

- Initial `swift test --filter RuntimeClockTests` did not compile because `SessionTiming` did not exist.
- `testAbsoluteDeadlinesDoNotAccumulateLatency` initially failed: the session did not hold and only 504 writes were recorded instead of the expected cadence; investigation separated test-driving error from production behavior before the test passed.
- The first broad `SessionFailureTests` run had 21/22 passing; `testLateWriteCannotReviveStoppedSession` failed with `.serviceAcknowledged` instead of `.unknown` before timeout quarantine was fixed.
- The first health-loss test compile failed because the health-event test API did not exist; after implementation the deterministic health test passed.
- CI exposed a cancellation-race hang after the first task-reference fix. Local investigation reproduced the missing outcome path in `boundedOperation`; `b5da39c` fixed cancellation handling while preserving the original monotonic deadline.

## Runtime evidence summary

The tests use `ManualClock` registration/completion barriers and synthetic coordinates only. They establish module behavior under controlled time, not physical device behavior. Covered invariants include:

- absolute 2 Hz playback deadlines without accumulated write latency over one modeled hour;
- first-write latency excluded from playback elapsed time;
- one in-flight write and at most one replaceable pending frame;
- pause settling an in-flight frame and resume from exact safe progress;
- explicit recorded-track boundary confirmation;
- stop/pause/stop races, concurrent stop coalescing, clear-before-disconnect ordering, and stale-write suppression;
- 5.0 second exact scheduler boundary and more-than-5.0 second suspension handling;
- startup recovery sends no coordinate and failed recovery remains unknown;
- optional backend health loss while holding becomes unknown;
- atomic driving splice freshness, continuity, resource limits, revision/generation checks, and no sequence/origin reset;
- bounded device transport serialization, timeout quarantine, static redacted errors, clear-before-close, and idempotent disconnect;
- preview acknowledgements remain local-only (`serviceAcknowledged == false`).

## Agent 04 composition handoff

Exact offline composition APIs:

```swift
let clock = ContinuousMonotonicClock()
let preview = PreviewBackend()
let runner = SessionRunner(clock: clock, backend: preview)
```

Use `UnavailableBackend()` for fail-closed real mode. Construct `DeviceServiceBackend(transport:clock:)` only after an authorized `DeveloperTransport` implementation is validated; no such production transport exists in this branch. Recovery startup uses `SessionRunner(clock:backend:recoveryRequired:)` and performs no device write during initialization.

Snapshot meanings: `planned` is the timeline position the runtime intends to emit; `lastAcknowledgedCoordinate` and `lastAcknowledgedSequence` are set only from matching backend receipts. `serviceAcknowledged == false` preview receipts never mean device/service acceptance. `isPreviewOnly` mirrors backend capabilities. `stopOutcome == .serviceAcknowledged` means only that the service acknowledged clear; physical restoration was not independently observed.

Transition contract implemented by `SessionRunner`: idle/stopped -> preparing -> holding/running; running -> paused only by explicit pause or bounded scheduler stall; running -> awaitingBoundaryConfirmation at a nonfinal endpoint and -> holding at final endpoint; awaitingBoundaryConfirmation -> running only through `confirmNextLeg`; active states -> stopping through `stopAndClear`; stopping -> stopped only for `.serviceAcknowledged`, `.previewStopped`, or `.notActive`, otherwise unknown. Startup uncertainty remains unknown until explicit recovery through `stopAndClear` prepares, clears, and disconnects successfully.

Capability flags: `BackendCapabilities(canSetCoordinate:isPreviewOnly:)` is the only runtime capability input. `PreviewBackend` reports `(true, true)`; `UnavailableBackend` remains fail closed; fake-tested `DeviceServiceBackend` reports `(true, false)` only after transport preparation verifies an authorized device and available location service.

## Hardware, provider, and native-integration gates

BLOCKED — no physical device, exact iOS build, pairing record, Developer Mode state, tunnel, native `idevice` ABI, or authorized live developer-service connection was available or measured. No physical test is marked PASS.

BLOCKED — the native `idevice` bridge is not implemented. `DeviceServiceBackend` is a bounded adapter interface tested only with a fake `DeveloperTransport`; it is not proof of service compatibility. The proposed upstream research anchor remains unverified as a dependency pin and no third-party source or binary is bundled.

BLOCKED — platform-protected pairing storage is not implemented. Only the validating in-memory protocol/fake exists for non-native tests. Locked-screen accessibility, malformed platform records, backup behavior, and credential memory lifecycle remain unmeasured.

BLOCKED — live provider routing, background playback, locked-screen sampling, network-loss behavior, clear restoration, real Core Location source metadata, and physical observation matrices are unverified. Observer compile success is not a physical observation.

Observer behavior is independent: it records Core Location callbacks into a bounded local ring buffer, exposes permission state/sample count/source metadata, and does not write to the injection service or share state with the simulator. Raw coordinates and UDIDs must remain local; only aggregate statistics may be exported.

## Unsupported claims

No claim is made that a coordinate acknowledged by a developer service proves physical location. No claim is made about universal app acceptance, background execution, App Store release eligibility, exact hardware compatibility, or production device-mode availability.
