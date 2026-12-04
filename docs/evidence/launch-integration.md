# Launch C integration evidence

Issue: #12. Branch: `launch/03-app-integration`. Accepted launch base: `273c46358533a364baca0d38655042531c063a04`.

## Candidate

Exact test-execution revision: `3d222e8bfbf21bbaf4bf38d1f392c974bf9c7ded`. The pull request records the final branch head; any later evidence-only commit does not change the tested implementation.

Changed public AppModel API:

- `ExecutionMode.deviceValidation(consented:)` for a future DEBUG-only, explicitly consented validation composition. No validation backend is enabled in Release and no live provider is bound.
- `RecoveryMarkerStore` and `RecoveryMarkerState` for the minimal unresolved-device Boolean marker.
- `AppState.activePlaybackTotalDuration`, `activePlaybackRemainingDuration`, and `playbackProgressIsVisible` for revision-safe playback presentation.
- `RouteRefreshCoordinator.lastAcceptedMonotonicNanoseconds` for monotonic traffic freshness; wall-clock `retrievedAt` is display metadata only.

## Validation composition and routing gates

The production app remains the deterministic synthetic preview. No real device transport, physical observer result, live routing provider, account, permission request, or network operation is enabled by opening the app. `deviceValidation(consented: false)` blocks device-affecting starts before the backend call. A future validation composition is blocked externally until Launch A approves the transport interface; live routing remains blocked until Launch B approves the provider interface.

## Recovery behavior

Before a real device-affecting start, the model writes only a Boolean unresolved-session marker. A write or read failure fails closed and blocks the start. Preview starts never write or clear that marker. An existing marker blocks new device sessions until explicit restore/clear reaches `serviceAcknowledged`; `unknown` and `notActive` do not clear it. `DeviceSessionComposition.makeRecoveryAwareRunner` consumes the marker only to construct `SessionRunner(clock:backend:recoveryRequired:)`, whose recovery state is clear-only and does not re-emit prior coordinates. The file marker stores exactly `true` while unresolved and is removed after successful clear. It stores no coordinates, GPX, provider content, pairing data, credentials, or session identifiers.

## Traffic and playback behavior

Traffic freshness uses the monotonic clock. Foreground/background transitions do not schedule a catch-up burst; accepted traffic becomes stale after 360 seconds even if its wall-clock retrieval metadata is in the future. Accepted runtime splices update the active timeline revision and remaining duration only after the runtime commits. A revision mismatch hides progress instead of inventing progress. Pause after a commit still reconciles the committed revision.

## Maintainer integration reconciliation

The maintainer merged current main into this branch and reconciled the two recovery implementations. The app-model protocol is now named `RecoveryMarkerPersisting`; the conservative low-level atomic file type is `RecoveryMarkerFileStore`, so the names no longer collide. Both implementations use the same minimal `true`/absent file representation. The session-level marker is cleared only after `serviceAcknowledged`; `unknown`, `previewStopped`, and `notActive` never reconcile a marker left by a prior process. Device-validation compositions use the recovery-aware path as well as device-enabled compositions.

The hosted `LocationLabPlatformTests` target is now wired in shared `project.yml` by the maintainer, depends on the app target, and is included in the `LocationLab` scheme test action. Generated Xcode settings confirm `TEST_HOST` and `BUNDLE_LOADER` point at the built LocationLab app.

Large Dynamic Type/landscape UI validation exposed a real accessibility defect: the Start Hold control was not hittable without scrolling. The layout now prioritizes primary controls, hides supplemental map/explanatory content in compact-height landscape, and keeps detailed status/diagnostics available below the controls.

## Test evidence

Environment note: Launch C's original Windows/Linux compatibility evidence is retained above in git history. The following maintainer results were produced locally on macOS with Xcode after merging current main:

1. Full package suite:
   - Command: `Scripts/test.sh`
   - Result: PASS, 286 tests, 0 failures.
2. Debug iOS simulator build:
   - Command: `Scripts/build-ios.sh`
   - Result: PASS, unsigned simulator builds for LocationLab and LocationObserver.
3. Hosted iOS platform tests:
   - Command: `xcodebuild -project LocationLab.xcodeproj -scheme LocationLab -destination 'platform=iOS Simulator,id=405F45A9-B471-47B7-A5D9-E545EA624713' -configuration Debug -only-testing:LocationLabPlatformTests test`
   - Result: PASS, 13 tests, 0 failures.
4. Integrated UI/platform scheme run before the accessibility repair:
   - Result: platform tests PASS, 13/13; existing UI scenarios PASS; `testLargeDynamicTypeAndLandscapeKeepPrimaryControlsVisible` FAILED because Start Hold was not hittable in large type/landscape.
5. Accessibility regression after repair:
   - Command: `xcodebuild ... -only-testing:LocationLabUITests/LocationLabUITests/testLargeDynamicTypeAndLandscapeKeepPrimaryControlsVisible test`
   - Result: PASS, 1 test, 0 failures.

## External blockers

- Launch A transport/interface approval has not landed. No physical device validation, independent observer comparison, signed hardware transport test, or real validation composition can be claimed.
- Launch B approved live-routing interface has not landed. Live provider integration and permitted routing tests remain blocked; synthetic preview routes are not represented as roads or live traffic.
- Physical device matrix, signing, owner-approved candidate, release gates G5-G7, and D release qualification are outside this PR. No App Store readiness is claimed.
