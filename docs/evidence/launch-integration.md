# Launch C integration evidence

Issue: #12. Branch: `launch/03-app-integration`. Accepted launch base: `273c46358533a364baca0d38655042531c063a04`.

## Candidate

Exact test-execution revision: `00048e4f1629f1c332184771123185942d27a112`, after a normal merge of accepted main `5273685` (recovery persistence and dependency-boundary updates). The pull request records the final branch head; any later evidence-only commit does not change the tested implementation.

Changed public AppModel API:

- `ExecutionMode.deviceValidation(consented:)` for a future DEBUG-only, explicitly consented validation composition. No validation backend is enabled in Release and no live provider is bound.
- `RecoveryMarkerPersisting` and `RecoveryMarkerState` integrate the accepted `RecoveryMarkerStore` Boolean-marker implementation with model-level fail-closed execution gates.
- `AppState.activePlaybackTotalDuration`, `activePlaybackRemainingDuration`, and `playbackProgressIsVisible` for revision-safe playback presentation.
- `RouteRefreshCoordinator.lastAcceptedMonotonicNanoseconds` for monotonic traffic freshness; wall-clock `retrievedAt` is display metadata only.

## Validation composition and routing gates

The production app remains the deterministic synthetic preview. No real device transport, physical observer result, live routing provider, account, permission request, or network operation is enabled by opening the app. `deviceValidation(consented: false)` blocks device-affecting starts before the backend call. A future validation composition is blocked externally until Launch A approves the transport interface; live routing remains blocked until Launch B approves the provider interface.

## Recovery behavior

Launch C builds on the accepted main recovery persistence implementation (`RecoveryMarkerStore`, `RecoveryMarkingBackend`, and `RecoveryClearingSession`). Before a real device-affecting start, the model writes only a Boolean unresolved-session marker. A write or read failure fails closed and blocks the start. Preview starts never write or clear that marker. An existing marker blocks new device sessions until explicit backend clear reports `serviceAcknowledged` or verified `notActive`; `unknown` does not clear it. `PreviewComposition.makeSessionController` constructs `SessionRunner(clock:backend:recoveryRequired:)`, whose recovery state is clear-only and does not re-emit prior coordinates. The accepted file marker contains only one marker byte while unresolved and is removed after successful clear. It stores no coordinates, GPX, provider content, pairing data, credentials, or session identifiers.

## Traffic and playback behavior

Traffic freshness uses the monotonic clock. Foreground/background transitions do not schedule a catch-up burst; accepted traffic becomes stale after 360 seconds even if its wall-clock retrieval metadata is in the future. Accepted runtime splices update the active timeline revision and remaining duration only after the runtime commits. A revision mismatch hides progress instead of inventing progress. Pause after a commit still reconciles the committed revision.

## Exact shared-file wiring proposal for maintainer/D

`project.yml` is shared and was not edited by Launch C. Maintainer/D is asked to land exactly this hosted-target wiring, then confirm the generated target/test-host configuration in Xcode:

```diff
diff --git a/project.yml b/project.yml
--- a/project.yml
+++ b/project.yml
@@ -60,6 +60,22 @@ targets:
     dependencies:
       - target: LocationLab
+  LocationLabPlatformTests:
+    type: bundle.unit-test
+    platform: iOS
+    sources: [AppPlatformTests]
+    settings:
+      base:
+        PRODUCT_BUNDLE_IDENTIFIER: org.skytuhua.locationlab.platformtests
+        TEST_HOST: $(BUILT_PRODUCTS_DIR)/LocationLab.app/LocationLab
+    dependencies:
+      - target: LocationLab
+      - package: LocationLabPackages
+        product: LocationContracts
+      - package: LocationLabPackages
+        product: DeviceRuntime
+      - package: LocationLabPackages
+        product: AppModel
 schemes:
   LocationLab:
     build:
       targets:
         LocationLab: all
         LocationLabUITests: [test]
+        LocationLabPlatformTests: [test]
     test:
-      targets: [LocationLabUITests]
+      targets: [LocationLabUITests, LocationLabPlatformTests]
```

Affected tests: all `AppPlatformTests` hosted tests plus the existing `LocationLabUITests` scheme execution. No `Package.swift` change is proposed.

## Test evidence

Environment note: this Windows VM has no Swift/Xcode. Swift package tests were run in `swift:6.2` Linux Docker using a disposable `/work` copy. That harness normalizes CRLF in the copy and applies two Linux-only compatibility patches in the copy (`URLSession.data` instead of `bytes`, conditional `FoundationNetworking` imports). It does not modify repository sources. Linux results are compatibility evidence only; macOS Xcode CI remains authoritative.

1. Pre-change baseline, accepted base `273c46358533a364baca0d38655042531c063a04`:
   - Command: `Scripts/test.sh` inside the disposable Linux compatibility harness.
   - Result: PASS, 259 tests, 0 failures.
2. Targeted app-model suite:
   - Command: `Scripts/test.sh --filter AppModelTests` inside the disposable Linux compatibility harness.
   - Result: PASS, 78 tests, 0 failures.
3. Full package suite:
   - Command: `Scripts/test.sh` inside the disposable Linux compatibility harness.
   - Result: PASS, 285 tests, 0 failures.
4. Hosted iOS platform tests:
   - Command: `TBD` after maintainer/D lands the proposed `project.yml` wiring.
   - Result: NOT RUN — the target does not exist in shared `project.yml`; Launch C is not authorized to edit that shared file. Test sources are present under `AppPlatformTests/` and require Xcode/iOS.
5. Complete iOS UI tests on a named simulator and Debug/Release app builds:
   - Command: `Scripts/test-ios-ci.sh`, `Scripts/build-ios.sh`, `BUILD_CONFIGURATION=Release Scripts/build-ios.sh`.
   - Result: NOT RUN locally — this VM is Windows and has no Xcode/simulator. Expected to run in GitHub Actions macOS CI for the PR; record CI job results before maintainer handoff.

## External blockers

- Launch A transport/interface approval has not landed. No physical device validation, independent observer comparison, signed hardware transport test, or real validation composition can be claimed.
- Launch B approved live-routing interface has not landed. Live provider integration and permitted routing tests remain blocked; synthetic preview routes are not represented as roads or live traffic.
- Hosted `LocationLabPlatformTests` target/scheme wiring is shared `project.yml` work requiring maintainer/D coordination; exact diff above.
- Physical device matrix, signing, owner-approved candidate, release gates G5-G7, and D release qualification are outside this PR. No App Store readiness is claimed.
