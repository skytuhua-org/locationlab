# Agent 04 execution specification: application and integration

> **Phase 1 archived.** Historical initial-phase instructions, retained for provenance and applicable technical requirements. The four original implementation PRs have merged. Do not dispatch or republish from this archived plan; follow the current [release readiness](../RELEASE-READINESS.md) and launch workstreams instead.

**Applies to:** [04-app-integration.md](04-app-integration.md), tasks D01-D07.
**Goal:** Eliminate remaining orchestration choices, especially recovery after restart and presentation after traffic replacement.
**Spec:** [plan review](../PLAN-REVIEW.md), [shared contracts](../CONTRACTS.md), and the original Agent 04 plan. Also read the cross-agent handoff sections in Agents 01-03 execution specifications, not their worktrees.
**Status:** Implementation requirements. No completed iOS application, device verification or provider authorization is implied.

## 1. Required action surface and independent implementation

Use the existing AppDependencies container unchanged. In AppModel implement the following model action names so tests and SwiftUI do not invent parallel control paths:

```swift
selectMode(_ mode: AppMode)
setHoldCoordinate(latitudeText: String, longitudeText: String) throws
startHold() async
importGPX(_ data: Data) async
selectTrack(index: Int)
compileGPX(mode: GPXTimingMode, gapPolicy: GapPolicy) async
startGPX(playbackRate: Double) async
calculateRoute() async
startDriving() async
pause() async
resume() async
confirmNextLeg() async
stop() async
refreshSnapshot() async
```

These are methods of the MainActor LocationLabModel. `GPXTimingMode` is an app-model-owned enum with `.recorded` and `.constantSpeed(metersPerSecond: Double)`. Add static typed presentation errors rather than returning raw provider/runtime strings. Invalid public actions leave the previous valid draft intact and publish a sanitized action error; they do not start a session.

The execution-mode configuration has three distinct meanings: ordinary preview, unavailable/verified production device mode, and DEBUG-only unverified device-validation mode. The last is a testing composition, not a user-facing override of verification. Do not encode provider authorization in a UI toggle that makes an unauthorized provider become authorized.

Implement D01-D06 with protocol fakes. AppModel imports no ReplayCore, DrivingCore or DeviceRuntime. D07 binds real modules only in App/. No fifth worker is needed. Keep per-operation IDs for imports, compilations, searches and route requests, plus session generation/revision for active playback. A draft operation ID is not interchangeable with a session generation.

## 2. GPX and local file handling decisions

Read files off the main actor in bounded chunks; cancel the worker when its parent task is canceled. Task.detached does not make cancellation propagation automatic: retain its handle, use a cancellation handler to cancel it, and check the operation ID before publication. Closing the security-scoped file and releasing access must occur on success, error and cancellation.

Agent 01 aggregates repeated diagnostics per code/segment and reports the first offending point. Display 'First occurrence at point N' rather than claiming the diagnostic count equals the defective-point count. A long untimed track is a supported generated-replay input, not inherently malformed. Invalid timestamp syntax is different: the importer rejects it rather than silently rewriting it.

Recorded timelines intentionally carry nil modeled speed in v1 to avoid a positive interpolated speed during recorded stops. Display 'Speed unavailable' or an empty value, never zero or the next interval's speed as a replacement. Coordinates and timing still replay exactly under the defined interpolation model. Generated constant-speed and driving modes can display their modeled speeds explicitly labeled as modeled.

Compilation creates a draft only. A second explicit Start action is necessary. Changing track, timing mode, selected speed or gap policy invalidates the old compiled draft and cancels its worker. A late result cannot restore an invalidated draft. If a new import fails, retain the previous valid document with an error and do not silently play it as though it were the newly selected file.

## 3. Non-sensitive crash marker and recovery composition

Introduce an app-model-owned injected storage boundary:

```swift
@MainActor public protocol RecoveryMarkerStore: AnyObject {
    func isRecoveryRequired() throws -> Bool
    func setRecoveryRequired(_ required: Bool) throws
}
```

Use a fake in cross-platform tests. The real App/ implementation persists only a local Boolean, no coordinates, route, token, UDID, GPX contents or claimed success state. Exclude its local backing file from backup. Use atomic replacement so a write failure is detectable. Before the first real device-affecting hold/start, successfully persist true; if that write fails, refuse the device action. Preview activity neither sets nor clears this marker.

At launch, a true marker means unresolved device state, not proof that simulation is still active. The composition root constructs the concrete `SessionRunner(clock:backend:recoveryRequired: true)` overload specified for Agent 03. This initializer performs no automatic connection. Display the unresolved-device warning immediately. Restore is an explicit action; the runtime recovery path prepares/clears/disconnects without setting a coordinate.

Clear the persisted marker only after actual service clear acknowledgement with no unresolved operation. A previewStopped result never clears it. A new idle runtime returning notActive is not enough to reconcile a marker from a previous process. Failed clear, unavailable native backend or failed persistence of false retains the warning and blocks new real sessions. Ordinary preview can remain available but must not conceal the unresolved-device banner.

Read and write failures must be distinguishable from a clean marker. Fail closed for real mode when marker state is unreadable. Reinstalling or deleting app data cannot prove remote device restoration; do not claim otherwise.

## 4. Remove the device-verification circular dependency

Normal production device mode remains unavailable until G5 evidence exists for the intended configuration. However, G5 itself needs a controlled way to exercise the real adapter.

Create a DEBUG-only developer-validation composition, compiled out of Release. It requires reviewed signing/pairing/transport prerequisites and explicit local operator consent. Show 'Unverified device validation' continuously. It exposes only the same explicit hold, short playback and clear operations needed to collect the physical report. It must never suppress simulated-source metadata or enable an unreviewed tunnel.

With no native adapter, show the exact unmet setup stage and do not present a fake successful connection. When Agent 03 supplies a reviewed pairing store/import workflow, the setup screen may use a local security-scoped file picker. 'No credential upload fields' means no cloud/server submission, not a prohibition on a necessary local credential import. Never log file names or contents.

Verification evidence later enables the ordinary supported-device configuration. A debug validation run alone does not approve all OS versions, background operation, App Store distribution or live provider use.

## 5. Refresh freshness, scheduling and transaction publication

Use the original 120-second absolute refresh interval, one request in flight, no catch-up burst and no requests in hold/GPX/paused/background states. Capture a separate monotonic response-received instant in app state; provider retrievedAt remains descriptive wall-clock metadata. Wall-clock adjustments must not make stale traffic look fresh.

For v1, label the estimate stale after 360 seconds without an accepted response, and immediately after an actual refresh failure or rejected changed-geometry response. Compute freshness when the scene becomes active or a snapshot is displayed; stopping the UI timer in background must not freeze a fresh badge forever. Label provider data as an estimate, not a guaranteed current measurement. Synthetic preview always stays synthetic.

Use identical original RouteRequest coordinates for v1 refresh. Compare both geometryVersion and exact vertices. Changed geometry requires an explicit new route selection and never a hidden restart. A closure/invalid response likewise keeps the current trajectory, marks its estimate stale and does not fabricate a replacement.

### Correction: remaining duration must change after a successful splice

SessionSnapshot currently has elapsed time and revision, but no total duration. Keeping only the original compiled timeline would show incorrect remaining time after traffic changes. Do not add uncoordinated fields to the frozen shared snapshot.

Add app-model-owned `ActivePlaybackPresentation` containing generation, revision and the immutable Timeline used only for presentation. Add a pure `PresentationTimelineSplicer` that mirrors Agent 03's specified knot construction: preserve old knots before the anchor, append the original anchor once, then suffix.dropFirst shifted by anchor elapsed. Distances remain absolute. Rebuild through shared TimelineLeg/Timeline initializers.

Construct this presentation candidate before asking runtime to commit. Runtime is authoritative. Publish the candidate, new route metadata and fresh status only after `replaceDrivingRemainder` succeeds and generation/revision still match the expected committed session. On rejection, keep the old presentation timeline. Never drive emission from this mirror.

After the runtime's atomic commit, do not discard the presentation update merely because the refresh task was canceled by pause or scene inactivity. Reconcile the committed revision first when the same session still exists; stopping/new session invalidates it by generation. Agent 03 must not throw cancellation after its atomic commit. If snapshot revision and presentation revision disagree unexpectedly, hide remaining-time/progress estimates and show a diagnostic rather than fabricate a duration; retain safe session controls.

For same-session success, the new revision is anchor.revision + 1, elapsed time is unchanged, and remaining time is the new leg duration minus current elapsed, clamped at zero. A rejected or expired splice cannot change the displayed ETA to that rejected proposal. Retry a stale anchor once using the same provider response; never make an extra routing request solely for that retry.

## 6. Platform-test ownership and fixtures

In addition to the original owned paths, Agent 04 owns `AppPlatformTests/**` for tests of App-only file access and recovery storage. This is a narrow ownership addition authorized by the planning review. Wire an iOS unit-test target named `LocationLabPlatformTests` in the already-owned project.yml, dependent on the app target, and add it to the LocationLab scheme's test action. Do not change Package.swift or import iOS APIs into AppModel. Confirm the generated target/test-host configuration with Xcode, not just YAML parsing.

Use temporary synthetic files for LocalGPXReader and RecoveryMarkerStore tests: exactly cap bytes, cap + 1, canceled read, inaccessible file, malformed marker, atomic-write failure through a fake file boundary, and access-release on every exit. Test owned platform helpers directly through the hosted test target. UI tests alone should not be the only evidence that file cleanup works.

SwiftPM fixtures are not resources in the current manifest. Use in-memory data in package tests or a test-only #filePath-based repository-root loader. UI-test launch fixtures must be compiled into a DEBUG test composition or explicitly included as test resources through project.yml. Do not assume the repository Fixtures directory appears on the simulator filesystem.

## 7. Additional acceptance tests

| Test | Required assertion |
|---|---|
| `testLongUntimedImportOffersGeneratedMode` | Aggregated missing-time diagnostics do not disable generated replay for a valid long track. |
| `testNilRecordedSpeedIsNotDisplayedAsMovingOrZero` | Nil speed presents unavailable; no synthetic speed is invented. |
| `testDraftChangeInvalidatesCompiledTimeline` | Changing track/rate mode/speed during compilation prevents the old result from becoming startable. |
| `testRecoveryMarkerWrittenBeforeDeviceStart` | Storage success precedes the sole session-start invocation; storage failure means zero device calls. |
| `testPreviewCannotClearUnresolvedDeviceMarker` | Preview stop leaves the real-device recovery marker true. |
| `testRelaunchUnknownRequiresExplicitRestore` | Existing true marker causes warning and recovery composition, with no prepare/set until explicit action. |
| `testNotActiveDoesNotResolvePreviousProcessMarker` | A fresh idle controller cannot clear an unresolved persisted marker merely by returning notActive. |
| `testSuccessfulSpliceUpdatesRemainingDuration` | Original duration 100 s, anchor 20 s, replacement suffix duration 120 s: committed total becomes 140 s; at elapsed 15 remaining is 125 s. |
| `testRejectedSpliceKeepsOldDuration` | Same proposal rejected: total remains 100 s and remaining at elapsed 15 is 85 s. |
| `testPauseAfterCommitStillReconcilesRevision` | A successful runtime replacement followed by pause updates presentation revision/duration without resuming. |
| `testRevisionMismatchHidesProgress` | Unexpected revision mismatch hides ETA/progress but retains stop and uncertainty controls. |
| `testTrafficAgesWhileUIInactive` | 361 monotonic seconds without accepted refresh yields stale on foreground, without an automatic request burst. |
| `testWallClockJumpDoesNotRenewTrafficFreshness` | Changing Date alone cannot reset monotonic freshness age. |
| `testRealValidationModeAbsentFromRelease` | Release construction contains no debug-validation activation path; verify actual build configuration, not only a Boolean unit test. |

In the 140-second splice example, anchor is in the future when committing; the current frame is not moved to elapsed 20. The presentation-only candidate and runtime candidate must agree on the same knot/time rule.

## 8. Verification and integration handoff

Run `swift test --filter AppModelTests`, `swift test --filter RefreshCoordinatorTests`, and `Scripts/test.sh`, verifying nonzero filtered counts. On macOS generate the project, build both simulator apps, then run `SIMULATOR_ID=<actual UUID> Scripts/test-ios.sh`; confirm the test action includes both platform and UI test targets. Record actual target/test counts and failures. Linux package results cannot certify the hosted tests or SwiftUI build.

D07 must use actual ReplayCore/DrivingCore/DeviceRuntime modules with PreviewBackend, not four mutually agreeing always-success fakes. Keep unavailable real services disabled. Exercise the twenty-second dwell track, generated untimed import, segment confirmation, congested synthetic route, failed clear, and traffic-splice duration updates through the integrated composition. Keep observer independent.

The handoff records each gate PASS, FAIL, BLOCKED or NOT RUN with command/build/commit evidence. Physical-device and provider gates remain separate. Do not merge another agent's files, silently change frozen interfaces or launch an extra implementation worker to solve an integration defect.
