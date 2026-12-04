# Launch C integration evidence

Issue: #12. Branch: `launch/03-app-integration`. Accepted launch base: `273c46358533a364baca0d38655042531c063a04`; current main was merged by normal merge without discarding Launch C work.

## Candidate scope

Changed public AppModel API:

- `ExecutionMode.deviceValidation(consented:)` for a future DEBUG-only, explicitly consented validation composition. No validation backend is enabled in Release and no live provider is bound.
- `RecoveryMarkerPersisting` and `RecoveryMarkerState` integrate the accepted `RecoveryMarkerStore` Boolean-marker implementation with model-level fail-closed execution gates.
- `AppState.activePlaybackTotalDuration`, `activePlaybackRemainingDuration`, and `playbackProgressIsVisible` for revision-safe playback presentation.
- `RouteRefreshCoordinator.lastAcceptedMonotonicNanoseconds` for monotonic traffic freshness; wall-clock `retrievedAt` is display metadata only.
- `PreviewComposition.makeSessionController` accepts an explicit marker store for hosted recovery composition tests.

## Validation composition and routing gates

The production app remains the deterministic synthetic preview. No real device transport, physical observer result, live routing provider, account, permission request, or network operation is enabled by opening the app. `deviceValidation(consented: false)` blocks device-affecting starts before the backend call. A future validation composition is blocked externally until Launch A approves the transport interface; live routing remains blocked until Launch B approves the provider interface.

## Recovery behavior

Launch C builds on the accepted main recovery persistence implementation (`RecoveryMarkerStore`, `RecoveryMarkingBackend`, and `RecoveryClearingSession`). Before a real device-affecting start, the model writes only a Boolean unresolved-session marker. A write or read failure fails closed and blocks the start. Preview starts never write or clear that marker.

An existing marker blocks new device sessions until explicit backend clear reports `serviceAcknowledged`. In accordance with the execution specification, `unknown`, `previewStopped`, and `notActive` do not clear a marker left by a prior process: an idle new process cannot prove that a previous process had no service side effects. `PreviewComposition.makeSessionController` constructs `SessionRunner(clock:backend:recoveryRequired:)`, whose recovery state is clear-only and does not re-emit prior coordinates. The file marker contains only one marker byte while unresolved and is removed after successful acknowledged clear. It stores no coordinates, GPX, provider content, pairing data, credentials, or session identifiers.

## Traffic and playback behavior

Traffic freshness uses the monotonic clock. Foreground/background transitions do not schedule a catch-up burst; accepted traffic becomes stale after 360 seconds even if its wall-clock retrieval metadata is in the future. Accepted runtime splices update the active timeline revision and remaining duration only after the runtime commits. A revision mismatch hides progress instead of inventing progress. Pause after a commit still reconciles the committed revision.

## Maintainer integration reconciliation

The maintainer merged current main and Launch C's subsequent integration work, preserved both histories, and resolved the recovery overlap in favor of the stricter execution specification. Duplicate file-store/composition implementations were removed; there is one canonical `RecoveryMarkerStore` implementation and one model-facing `RecoveryMarkerPersisting` interface. The app composition shares the same marker store with the session composition and model.

The hosted `LocationLabPlatformTests` target is wired in shared `project.yml`, depends on the app target, and is included in the `LocationLab` scheme test action. Generated Xcode settings confirm `TEST_HOST` and `BUNDLE_LOADER` point at the built LocationLab app.

Large Dynamic Type/landscape validation exposed a real accessibility defect: the Start Hold control was not hittable without scrolling. The layout now prioritizes primary controls and hides supplemental map/explanatory content in compact-height landscape while detailed status and diagnostics remain available below the controls.

## Test evidence

Launch C's original Windows VM used a Linux Docker compatibility harness for package evidence; those results are retained in branch history and are not treated as authoritative macOS evidence. Maintainer validation on macOS/Xcode after reconciliation:

1. Full package suite:
   - Command: `Scripts/test.sh`
   - Result: PASS, 286 tests, 0 failures.
2. Debug iOS simulator build:
   - Command: `Scripts/build-ios.sh`
   - Result: PASS, unsigned simulator builds for LocationLab and LocationObserver.
3. Final integrated simulator scheme:
   - Command: `SIMULATOR_ID=405F45A9-B471-47B7-A5D9-E545EA624713 Scripts/test-ios.sh`
   - Result: PASS. `LocationLabUITests` executed 12 tests, 0 failures; `LocationLabPlatformTests` executed 10 tests, 0 failures. The hosted target uses the app test host generated from the wired `project.yml`.
4. Integrated UI/platform scheme run before the accessibility repair:
   - Result: platform tests PASS; existing UI scenarios PASS; `testLargeDynamicTypeAndLandscapeKeepPrimaryControlsVisible` FAILED because Start Hold was not hittable in large type/landscape.
5. Accessibility regression after repair:
   - Command: `xcodebuild ... -only-testing:LocationLabUITests/LocationLabUITests/testLargeDynamicTypeAndLandscapeKeepPrimaryControlsVisible test`
   - Result: PASS, 1 test, 0 failures.

## Completion follow-up evidence

The final audit initially found residual gaps after the first Launch C merge. Current main already contained the explicit long-untimed-GPX generated-mode, draft-change invalidation, and nil-recorded-speed UI regressions through normal merged maintenance. The follow-ups were narrowed to backup exclusion and direct synthetic file-boundary coverage. Existing README user instructions were re-audited and already describe preview operation, explicit recovery, unavailable real capabilities, build commands, and unsupported claims, so no unapproved common-document edit is included.

PR #36 exact validation revision: `71e5e8c8e1638d90cca6951019b7af9b938848d5`; maintainer merge: `d29ac10`. Exact CI run: [47352004511](https://github.com/skytuhua-org/locationlab/actions/runs/47352004511).

- `Scripts/test.sh` in [package-tests](https://github.com/skytuhua-org/locationlab/actions/runs/47352004511/job/145114779203): PASS, 304/304 package XCTest cases, 0 failures. `testMarkerIsExcludedFromBackup` executed and passed on macOS.
- `Scripts/build-ios.sh` in [ios-build](https://github.com/skytuhua-org/locationlab/actions/runs/47352004511/job/145114778683): PASS, unsigned Debug simulator builds for LocationLab and LocationObserver.
- `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` in the same job: PASS, unsigned Release simulator builds for LocationLab and LocationObserver.
- `Scripts/test-ios-ci.sh` in the same job: PASS on dedicated iPhone simulator `DA820E91-8996-4652-970B-7D93CDEFD7FF`, runtime iOS 26.2, device type iPhone 17. Integrated simulator XCTest total: 26/26, 0 failures; LocationLabUITests 16/16 and LocationLabPlatformTests 10/10. The hosted recovery lifecycle test passed with the backup-exclusion assertion.

PR #40 exact validation revision: `3e38bf360120d5b748b3a122d38f5da6884965fd`; maintainer merge: `ad16d4c`. Exact CI run: [47358760453](https://github.com/skytuhua-org/locationlab/actions/runs/47358760453).

- `Scripts/test.sh` in [package-tests](https://github.com/skytuhua-org/locationlab/actions/runs/47358760453/job/145130269499): PASS, 307/307 package XCTest cases, 0 failures, including malformed-marker and fake atomic-write/backup-exclusion boundary regressions.
- `Scripts/build-ios.sh` in [ios-build](https://github.com/skytuhua-org/locationlab/actions/runs/47358760453/job/145130269831): PASS, unsigned Debug simulator builds for LocationLab and LocationObserver.
- `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` in the same job: PASS, unsigned Release simulator builds for LocationLab and LocationObserver.
- `Scripts/test-ios-ci.sh` in the same job: PASS on dedicated iPhone simulator `FAC7229B-934E-4928-BF0A-65E4E0FF42A0`, runtime iOS 26.2, device type iPhone 17. Integrated simulator XCTest total: 29/29, 0 failures; LocationLabUITests 16/16 and LocationLabPlatformTests 13/13. LocalGPXReaderTests passed 7/7, including exact-cap and inaccessible-file-type cases; RecoveryPersistencePlatformTests passed 6/6, including malformed-marker coverage.

Linux compatibility verification at pre-integration revision `914291a949eacb08c38cc3e35285c4aa47a7215f`: `Scripts/test.sh --filter AppModelTests` PASS, 81 tests, 0 failures; full `Scripts/test.sh` PASS, 288 tests, 0 failures. After integrating current main, the Linux compatibility harness is blocked by unowned DrivingCore Linux compilation errors in `HTTPClient.swift`; this does not affect the authoritative macOS CI evidence above and is not a Launch C owned-file repair.

No physical devices were used. Simulator evidence is the only device evidence; physical matrix, signing, transport validation, independent observation, live-provider permission, and release qualification remain blocked as listed below. Release compilation evidence is the unsigned `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` CI build; no DEBUG validation activation path exists in Release.

## External blockers

- Launch A transport/interface approval has not landed. No physical device validation, independent observer comparison, signed hardware transport test, or real validation composition can be claimed.
- Launch B approved live-routing interface has not landed. Live provider integration and permitted routing tests remain blocked; synthetic preview routes are not represented as roads or live traffic.
- Physical device matrix, signing, owner-approved candidate, release gates G5-G7, and D release qualification are outside this PR. No App Store readiness is claimed.
