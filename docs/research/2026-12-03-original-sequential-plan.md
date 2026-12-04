# iPhone GPS Simulator Implementation Plan

> For agentic workers: use `superpowers:subagent-driven-development` when available, or `superpowers:executing-plans`, to execute this plan task by task. The items below are work to perform, not work already completed.

**Goal:** Build a developer-signed iPhone application that holds a location, follows a traffic-aware road route, and replays user GPX files with explicit timing and failure behavior.

**Architecture:** Native SwiftUI application, pure Swift simulation package, and isolated idevice device-service adapter. Route providers normalize into an immutable geometry/timing model. A session coordinator owns the monotonic clock and injection lifecycle; the UI never drives the timeline.

**Tech stack:** Swift, SwiftUI, Swift Package Manager, XCTest, Rust/idevice native bridge, XMLParser with external entities disabled, provider HTTP adapters, and a separately validated local developer tunnel. Working application name: LocationLab.

**Spec:** `iphone-gps-spoofer-research-and-design.md`, in this directory. Read it first. Source references below refer to that document's source register.

## Global constraints

- No jailbreak is assumed; Developer Mode, signing, pairing, and tunnel setup are explicit prerequisites where required.
- No hardware compatibility, field injection, background survival, App Store acceptance, or mapping-license permission is established by this plan.
- Recorded GPX timing and traffic-modeled driving are separate modes.
- The original imported GPX is immutable and local by default.
- The initial device backend advertises coordinate injection only unless a tested implementation establishes additional capabilities.
- Initial injection cadence is 2 Hz, configurable after device measurements; at most one write is in flight and one pending point is retained.
- Default long-stall threshold is 5 seconds. On exceeding it, pause and require an explicit resume action. This is a proposed product policy, not an iOS limit.
- Input limits are 25 MiB and 250,000 points. Reject excess before starting simulation.
- Default modeled-car parameters are acceleration 1.5 m/s², braking 2.0 m/s², and lateral acceleration 1.5 m/s².
- Default traffic refresh is 120 seconds while running, configurable to 60 seconds after cost and reliability evaluation.
- Completion holds at the destination; explicit stop requests restoration. Failed restoration is shown as unknown, not success.
- Do not copy GPL/AGPL application code into a differently licensed codebase without resolving the license. Use the references to understand behavior, or choose an explicitly license-compliant fork.

## Review focus

1. App suspension, force termination, or lost developer session must not leave the UI claiming continued injection.
2. GPX gaps, mixed timestamps, and multiple tracks must not silently create invented travel.
3. Updated traffic indices must never be applied to a different or simplified geometry version.
4. Slow device writes, stale callbacks, and wall-clock changes must not accumulate timing drift or restart a stopped session.
5. Pairing credentials, private GPX, and provider-restricted route content must not leak into logs, cloud sync, or export.

## Proposed repository layout

```text
LocationLab/
  App/
    LocationLabApp.swift
    Setup/SetupView.swift
    Map/MapScreen.swift
    GPX/GPXImportView.swift
    Playback/PlaybackPanel.swift
    Diagnostics/DiagnosticsView.swift
  Packages/
    SimulationCore/
      Package.swift
      Sources/SimulationCore/
        Coordinate.swift
        RoutePlan.swift
        Timeline.swift
        GPXDocument.swift
        GPXImporter.swift
        RecordedTrackCompiler.swift
        PathGeometry.swift
        DrivingProfileCompiler.swift
      Tests/SimulationCoreTests/
    DeviceBridge/
      Package.swift
      Sources/DeviceBridge/
        LocationBackend.swift
        IDeviceBackend.swift
        PairingStore.swift
      Tests/DeviceBridgeTests/
    SessionRuntime/
      Package.swift
      Sources/SessionRuntime/
        MonotonicClock.swift
        SessionRunner.swift
        SessionState.swift
        SessionDiagnostics.swift
      Tests/SessionRuntimeTests/
    RoutingAdapters/
      Package.swift
      Sources/RoutingAdapters/
        RoutingProvider.swift
        MapboxRoutingProvider.swift
        TrafficRefreshCoordinator.swift
      Tests/RoutingAdaptersTests/
  Observer/
    LocationObserverApp.swift
    ObservationRecorder.swift
  Tunnel/                         # only after the separate deployment gate
  Fixtures/
    GPX/
    Routes/
  Scripts/test-core.sh
  docs/device-matrix.md
  docs/provider-policy-review.md
  docs/third-party-notices.md
```

Create a root Xcode workspace with LocationLab and LocationObserver schemes. Package-only unit tests must run without a physical phone, pairing file, provider token, or network. The first implementation task creates package manifests and test commands together with the code that requires them.

## Shared interface contract

These signatures specify boundaries, not complete implementation code. Each named type is owned by the file of the same name or by the interface file listed below.

```swift
// SimulationCore
struct Coordinate: Sendable, Equatable {
    let latitude: Double
    let longitude: Double
    init(latitude: Double, longitude: Double) throws
}

struct PlaybackFrame: Sendable, Equatable {
    let elapsedSeconds: Double
    let coordinate: Coordinate
    let modeledSpeedMPS: Double?
    let modeledCourseDegrees: Double?
    let distanceMeters: Double
}

struct Timeline: Sendable {
    let durationSeconds: Double
    func frame(at elapsedSeconds: Double) -> PlaybackFrame
}

struct GPXImporter {
    func parse(_ data: Data) throws -> GPXDocument
}

struct RecordedTrackCompiler {
    func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline
}

struct DrivingProfileCompiler {
    func compile(route: RoutePlan, profile: VehicleProfile) throws -> Timeline
}

// DeviceBridge
protocol LocationBackend: Sendable {
    func prepare() async throws -> BackendCapabilities
    func setCoordinate(_ coordinate: Coordinate,
                       sequence: UInt64) async throws -> EmissionReceipt
    func clear() async throws -> ClearReceipt
    func disconnect() async
}

// SessionRuntime
protocol MonotonicClock: Sendable {
    func nowNanoseconds() -> UInt64
}

actor SessionRunner {
    init(clock: any MonotonicClock, backend: any LocationBackend)
    func start(timeline: Timeline) async throws
    func pause() async
    func resume() async throws
    func stopAndClear() async -> StopOutcome
}

// RoutingAdapters
protocol RoutingProvider: Sendable {
    func route(_ request: RouteRequest) async throws -> RoutePlan
}
```

`Timeline.swift` also owns playback frames, timeline pieces, and explicit segment-boundary markers. `GPXDocument.swift` owns GPXTrack, GPXSegment, GPXPoint, import diagnostics, and GapPolicy. `RoutePlan.swift` owns RouteRequest, RoutePlan, SegmentAnnotation, VehicleProfile, data provenance, and provider-retention metadata. `LocationBackend.swift` owns capabilities and receipts. `SessionState.swift` owns session states and StopOutcome. All distances and internal speeds use meters and seconds.

## Task 0: establish a physical-device baseline

**Files:** Create `Observer/LocationObserverApp.swift`, `Observer/ObservationRecorder.swift`, `docs/device-matrix.md`, and a minimal development target using a reviewed on-device backend.

**Consumes:** User-owned hardware and signing credentials obtained during implementation, not available during this research.

**Produces:** A support record keyed by model, exact OS build, signing, tunnel implementation, and pinned library revision.

- [ ] Build the observer to record coordinates, CLLocation timestamp, accuracy, speed/course values and validity, and source-information fields. Label observations separately from injection commands.
- [ ] Use the selected prototype to set A, set B, hold, and clear. Verify fresh receiver samples, not only the prototype's map marker.
- [ ] Run foreground, another-app-foreground, locked-screen, and one-hour playback scenarios; test tunnel failure and network changes.
- [ ] Record pass/fail/unknown and measured intervals. Stop the phone-only release track if this gate fails; continue only reusable core work or an explicitly separate desktop-assisted product.
- [ ] Commit the observer and redacted support report. Do not commit credentials or personal traces.

## Task 1: implement geometry and timeline primitives

**Files:** Create `Coordinate.swift`, `PathGeometry.swift`, `Timeline.swift`, package manifest, and `GeometryTests.swift` / `TimelineTests.swift` under SimulationCore.

**Produces:** Validated coordinates; geodesic cumulative distance; deterministic position evaluation; boundary markers.

- [ ] Write failing tests `rejectsNonFiniteCoordinates`, `rejectsOutOfRangeCoordinates`, `interpolatesAcrossAntimeridian`, `retainsExactEndpoints`, `doesNotCutPolylineCorners`, and `repeatedEvaluationIsIdentical`.
- [ ] Run `swift test --package-path Packages/SimulationCore`; confirm the new tests fail before implementation.
- [ ] Implement the shared contracts. Collapse zero-length spatial edges without deleting timed dwell periods. Store actual partial final-edge lengths.
- [ ] Run the same command; require all tests to pass. Commit the package and fixtures.

## Task 2: normalize GPX safely

**Files:** Create `GPXDocument.swift`, `GPXImporter.swift`, `GPXImporterTests.swift`, and synthetic fixtures under `Fixtures/GPX/`.

**Consumes:** Coordinate validation from Task 1.

**Produces:** Track/segment-preserving GPXDocument with original timestamps, optional elevation, and explicit diagnostics.

- [ ] Write failing tests for GPX 1.0/1.1, namespace-free input, multiple tracks, route points, isolated waypoints, repeated coordinates, missing/mixed timestamps, descending time, invalid coordinates, 25 MiB limit, 250,000-point limit, and external-entity rejection.
- [ ] Run `swift test --package-path Packages/SimulationCore --filter GPXImporterTests`; verify failure.
- [ ] Implement bounded XML parsing without external entity/network resolution. Preserve source ordering and segment identities. Do not infer a timestamp from an absent value.
- [ ] Run the filtered tests and the full core suite; require success. Commit fixtures and implementation without personal GPX files.

## Task 3: compile recorded-timing GPX

**Files:** Create `RecordedTrackCompiler.swift` and `RecordedTrackCompilerTests.swift`.

**Consumes:** GPXTrack, GapPolicy, Timeline.

**Produces:** A time-indexed strict-replay timeline and explicit break markers.

- [ ] Write failing tests `fortyFiveMinuteTraceLasts2700Seconds`, `preservesDwell`, `rebasesOldDates`, `rejectsMissingRecordedTiming`, `doesNotSortBrokenTimes`, and `pausesAtUnexplainedSegmentBreak`.
- [ ] Run the filtered core tests; confirm failure.
- [ ] Implement relative timing and interpolation only inside known continuous segments. Duplicate equal-time/equal-coordinate samples may normalize; equal-time/different-coordinate samples must diagnose ambiguity.
- [ ] Run filtered and full tests. Verify the compiler has no routing-provider dependency and does not alter source bytes. Commit.

## Task 4: build the backend adapter and protected pairing storage

**Files:** Create all listed DeviceBridge files, `IDeviceBackendTests.swift`, `PairingStoreTests.swift`, and `docs/third-party-notices.md`.

**Consumes:** Coordinate; a pinned idevice library; reviewed transport prerequisites from Task 0.

**Produces:** A serialized LocationBackend implementation with coordinate-only capabilities by default.

- [ ] Write failing fake-FFI tests for connection failure, wrong-device pairing, timeout, one-in-flight write, clear-before-disconnect ordering, idempotent cleanup, and no credential logging.
- [ ] Run `swift test --package-path Packages/DeviceBridge`; verify failure.
- [ ] Implement actor-owned session handles and error conversion. Protect credentials locally and define locked-screen accessibility deliberately. Keep developer image/tunnel setup version-specific behind the adapter.
- [ ] Run unit tests and repeat the Task 0 hardware sequence through this adapter. Require fresh observer evidence before adding a supported matrix row. Commit the adapter and license inventory.

## Task 5: implement monotonic scheduling and lifecycle

**Files:** Create SessionRuntime files, `SessionRunnerTests.swift`, fake clock and fake backend test utilities.

**Consumes:** Timeline, LocationBackend.

**Produces:** Running/paused/holding/reconnecting/stopping/unknown state transitions and sequence-aware diagnostics.

- [ ] Write failing tests `doesNotAccumulateWriteLatency`, `wallClockJumpDoesNotMovePlayback`, `pauseExcludesElapsedTime`, `queueContainsAtMostOnePendingFix`, `fiveSecondStallPauses`, `stopDropsQueuedFixes`, and `oldSessionReplyCannotReviveNewSession`.
- [ ] In the drift fixture, simulate a 600-second timeline and 40 ms write latency; require the timeline position at monotonic 600 seconds to be the endpoint, not a sample-count-derived earlier point. Do not imply physical receiver latency is zero.
- [ ] Run `swift test --package-path Packages/SessionRuntime`; confirm failures.
- [ ] Implement absolute deadlines, generation IDs, bounded backpressure, and explicit long-stall pause. Do not use UI timers as time authority. Clear the service before disconnecting when possible.
- [ ] Run the full runtime suite. Verify failed clear returns unknown and never successful restoration. Commit.

## Task 6: deliver the fixed-location and GPX interface

**Files:** Create the listed App files and `AppUITests/SetupTests.swift`, `AppUITests/PlaybackTests.swift`.

**Consumes:** DeviceBridge, SessionRunner, GPXImporter, RecordedTrackCompiler.

**Produces:** Search/input, hold, GPX import/preview, track selection, pause/resume, and restore UI.

- [ ] Write UI tests for denied permission, absent pairing, invalid GPX, multiple-track selection, unsupported fields, pause/resume, and failed restoration status.
- [ ] Run the new tests against a mock backend; confirm failure before adding screens.
- [ ] Implement controls and state presentation. Name internal speed as modeled when it is not a verified receiver field. Present a pre-simulation physical fix as last known, not live actual position.
- [ ] Run `xcodebuild test -workspace LocationLab.xcworkspace -scheme LocationLab -destination 'platform=iOS Simulator,name=<installed simulator>'` with an available simulator substituted. Then repeat set/move/clear on the recorded physical device.
- [ ] Commit only after mock/UI tests and the relevant hardware checks are recorded.

## Task 7: implement road-provider normalization

**Files:** Create RoutingAdapters package, `RoutingProvider.swift`, `MapboxRoutingProvider.swift`, `RoutePlan.swift`, `ProviderNormalizationTests.swift`, and `docs/provider-policy-review.md`.

**Consumes:** Coordinate and RouteRequest.

**Produces:** RoutePlan with original geometry indices, per-leg annotation mapping, retrieval time, attribution, and content policy.

- [ ] Write failing fixture tests for longitude/latitude ordering, multiple legs, n-versus-n-minus-one arrays, duplicate boundary vertices, missing speeds, unknown speed limits, mixed speed units, zero duration, closures, and invalid provider responses.
- [ ] Run `swift test --package-path Packages/RoutingAdapters`; confirm failure.
- [ ] Implement Mapbox normalization using full geometry. Model absent data explicitly. Gate external requests and any export/retention behavior on documented provider policy; do not assume a contract grants the intended simulation use.
- [ ] Run fixture tests without a token/network, then a separate opted-in smoke request in the deployment region. Commit redacted fixtures and policy findings.

## Task 8: implement generated driving profiles

**Files:** Create `DrivingProfileCompiler.swift`, `DrivingProfileTests.swift`, and synthetic route fixtures.

**Consumes:** RoutePlan, VehicleProfile, PathGeometry, Timeline.

**Produces:** Road-constrained timeline with acceleration, braking, curvature, stops, and traffic-sensitive pacing.

- [ ] Write failing tests for zero start/end speed, congested motorway slowdown, approach braking, no corner cutting, configured acceleration/braking bounds, final partial cell, positive-distance zero-speed rejection, and no duplicated traffic-delay budget.
- [ ] Run the filtered SimulationCore tests; verify failure.
- [ ] Build provisional per-segment pace, curve/road ceilings, backward braking and forward acceleration passes, then derive time along distance. Reject or diagnose infeasible ETA constraints instead of breaking speed ceilings. Do not apply these transformations to strict GPX replay.
- [ ] Run all core tests and visual/debug traces. Compare intended path and receiver observations on a short physical test route. Commit.

## Task 9: add traffic refresh and continuous replanning

**Files:** Create `TrafficRefreshCoordinator.swift` and `TrafficRefreshTests.swift`; integrate into SessionRuntime through a route-versioned update boundary.

**Consumes:** RoutingProvider, current simulated progress, current timeline version.

**Produces:** A revised remaining-route timeline with continuity and freshness metadata.

- [ ] Write failing tests for 120-second scheduling, no requests while paused, stale responses, changed geometry indices, offline fallback, quota failure, route-prefix preservation, and no position teleport at replacement.
- [ ] Run RoutingAdapters and SessionRuntime test suites; confirm expected failures.
- [ ] Implement cancellation/version checks and splice only ahead of current progress. Carry current speed into the remaining profile. Show stale/model-only status on traffic failure without discarding the user's route.
- [ ] Run tests and count calls in a simulated hour. Commit with measured request-count behavior, not an unverified monetary estimate.

## Task 10: validate background operation and optional bundled tunnel

**Files:** Add approved background-session implementation to App, any separately cleared Tunnel target, `BackgroundLifecycleTests.swift`, and update `docs/device-matrix.md`.

**Consumes:** The passing Task 0 connection model and SessionRunner.

**Produces:** Evidence-backed background support or an explicit unsupported limitation.

- [ ] Create tests/checklists for app switching, screen lock, low-power mode, permission revocation, process termination, device restart, tunnel conflict, network migration, and failed reconnect.
- [ ] Review Network Extension entitlements and intended-use requirements before bundling a tunnel. Do not treat external-tunnel success as approval for an embedded implementation.
- [ ] Implement only the reviewed background strategy. Do not add silent-audio keepalive or hidden behavior. A Live Activity is status presentation, not a substitute for validating the scheduler.
- [ ] Run one-hour and extended physical sessions; archive redacted observer traces and measured battery/thermal behavior. Document cases where actual location returns.
- [ ] Commit supported combinations only after review. Block phone-only release where the session cannot meet its stated behavior.

## Task 11: privacy, failure handling, and release evidence

**Files:** Create `Scripts/test-core.sh`, final privacy/logging tests, and complete device, policy, and license documents.

**Consumes:** All previous deliverables.

**Produces:** A signed candidate with reproducible tests and clearly scoped support statements.

- [ ] Add tests for credential redaction, private-GPX offline replay, provider-export restrictions, cancelled imports, signing/setup errors, and stale success notifications.
- [ ] Implement remaining protections, release diagnostics controls, credential replacement, and data deletion.
- [ ] Run all package suites and available UI tests. Run every mandatory physical matrix scenario again with the exact candidate build.
- [ ] Verify the binary's entitlements, dependency/license inventory, provider authorization, and restoration wording. Preserve failures and unknowns in the release report.
- [ ] Commit and tag only after the required gates pass. A compiled binary alone is not evidence of reliable system location simulation.

## Completion definition

The project is complete only when all three user-facing modes work on the explicitly supported hardware/build matrix, failed operation is visible, GPX timing is correct, generated motion respects its constraints, and background/restoration behavior has measured evidence. Source inspection in the accompanying research does not satisfy those device gates.
