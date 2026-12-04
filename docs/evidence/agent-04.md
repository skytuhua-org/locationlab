# Agent 04 evidence: native app, refresh and integration

> **Phase 1 archived.** Historical agent report for the initial implementation. Subsequent maintainer corrections and integrated CI are recorded in [integrated-preview.md](integrated-preview.md). This report does not establish current release readiness.

Prepared December 3, 2026 (America/Los_Angeles) on branch `agent/04-app-integration`.

Base commit verified before work: `eae97635ec80dadc64f5fc47480c6f1907b8df7a`.
Implementation commits:

- `114dbdcc9df4afc20e0871b59f53825b89b48a54` — dependency-injected session model
- `dcef981ace70205ccef4a8b7f28da821a254d565` — offline GPX import and replay selection
- `b04ff8fec6104080e49f2c82ed8ac3a075cfaa3b` — authorized route review/start
- `0ee654163ce824b5586601d002046690a11a069a` — preview workflows and traffic refresh coordination
- `bd3cba42047baf2ca2f22ef12f8089dd997882d0` — lifecycle/uncertain device-state handling

Toolchain used for final local verification: Apple Swift 6.3.3 (`arm64-apple-macosx26.0`), Xcode 26.6 build 17F113, XcodeGen 2.49.0, macOS arm64. Simulator used for UI tests: iPhone 17, iOS 26.5, simulator UUID `EDD9B083-63F1-44E6-9A7B-0A6964CC2561`.

## Ownership and safety checks

- Branch verified as `agent/04-app-integration`; no main push was made.
- Work was limited to Agent 04-owned paths. `Package.swift`, `Sources/LocationContracts`, shared contract tests, `.github`, `Scripts`, `README.md`, and other agents' implementation/test paths were not edited.
- The generated `LocationLab.xcodeproj` remains untracked.
- No external dependency was added.
- No physical-device credential, pairing record, private trace, provider token, raw provider response, or exact private device trace is included.
- Preview composition uses explicit synthetic fakes only. It does not request current-location permission, prepare a device backend, send a live routing request, or claim physical GPS state changed.
- No silent-audio, hidden background keepalive, entitlement, jailbreak, integrity bypass, or suppression of iOS simulated-source flags was added.

## D01 — app state/model and explicit sessions

Red command: `swift test --filter AppModelTests` (`/tmp/agent04-d01-red.log`). Result: expected compile failure because `LocationLabModel`, preview execution state, active-session state, and stale-response APIs did not exist.

Green/full evidence:

- `swift test --filter AppModelTests`: 9 tests, 0 failures (`/tmp/agent04-d01-green-attempt.log`).
- `Scripts/test.sh`: 19 tests, 0 failures (`/tmp/agent04-d01-full.log`).
- Commit: `114dbdcc9df4afc20e0871b59f53825b89b48a54`.

Implemented exact tests: `testInitialStateDoesNotPrepareOrRequest`, `testInvalidCoordinateCannotStart`, `testHoldRequiresExplicitStart`, `testActiveSessionCannotBeSilentlyReplaced`, `testSessionSnapshotSeparatesPlannedAndAck`, `testPreviewNeverClaimsDevice`, `testUnavailableDeviceCannotStart`, `testStopUnknownIsPersistent`, `testStaleHoldResponseIgnored`.

## D02 — local GPX import, selection and replay draft

Red command: `swift test --filter GPXModelTests` (`/tmp/agent04-d02-red.log`). Result: expected compile failure because GPX timing mode, import/compile/start APIs, and state did not exist.

Green/full evidence:

- `swift test --filter GPXModelTests`: 10 tests, 0 failures (`/tmp/agent04-d02-green-attempt.log`).
- `Scripts/test.sh`: 29 tests, 0 failures (`/tmp/agent04-d02-full.log`).
- Commit: `dcef981ace70205ccef4a8b7f28da821a254d565`.

Implemented exact tests: `testImportDoesNotStartPlayback`, `testMultipleTracksRequireChoice`, `testWaypointsAreHoldOnly`, `testRecordedAndGeneratedModesDistinct`, `testMissingTimestampErrorOffersGeneratedMode`, `testBoundaryRequiresExplicitConfirm`, `testStrictReplayMakesZeroRoutingCalls`, `testStaleImportResultDiscarded`, `testImportCancellationLeavesPreviousValidDraft`, `testInvalidSpeedRejected`.

`App/Services/LocalGPXReader.swift` performs bounded security-scoped local reads in chunks with cancellation and a 25 MiB cap. GPX bytes remain local; no upload path exists.

## D03 — explicit route calculation, authorization gate and driving start

Red command: `swift test --filter RouteModelTests` (`/tmp/agent04-d03-red.log`). Result: expected compile failure because route state and `calculateRoute` did not exist.

Green/full evidence:

- `swift test --filter RouteModelTests`: 10 tests, 0 failures (`/tmp/agent04-d03-green.log`).
- `Scripts/test.sh`: 39 tests, 0 failures (`/tmp/agent04-d03-full.log`).
- Commit: `b04ff8fec6104080e49f2c82ed8ac3a075cfaa3b`.

Implemented exact tests: `testNoRouteRequestBeforeExplicitCalculate`, `testRouteGateDeniesWithoutAuthorization`, `testRoutesRequestOrder`, `testRoutePreviewDoesNotStart`, `testUnauthorizedRouteCannotCompileOrStart`, `testProviderFailureNoStraightLineFallback`, `testStaleRouteResponseIgnoredAfterEndpointChange`, `testDrivingStartsAtOneX`, `testRouteWarningsAndETASeparate`, `testGPXDoesNotUseTraffic`.

`App/Services/PlaceSearchService.swift` uses explicit user-submitted `MKLocalSearch` queries only, cancels prior requests, discards stale generations, and never requests or uses current device location.

## D04 — native SwiftUI workflows and deterministic UI tests

Implemented a single `NavigationStack` with Hold/Drive/GPX mode controls, manual coordinate input, explicit synthetic fixture loading, map/pin selection, route review, imported track/waypoint handling, diagnostics, and an always-available playback panel when active/unknown. The UI exposes the requested stable accessibility identifiers and keeps planned position, service acknowledgement, and unmeasured physical position distinct.

Relevant implementation files: `App/LocationLabApp.swift`, `App/PreviewComposition.swift`, `App/Views/*.swift`, `AppUITests/LocationLabUITests.swift`. `AppUITests/StarterUITests.swift` was removed because it asserted only obsolete scaffold behavior.

Commands/results:

- `Scripts/build-ios.sh`: PASS for both unsigned simulator targets (`** BUILD SUCCEEDED **`, `/tmp/agent04-ios-build-final.log`).
- First UI attempt: 9 tests executed, 5 failures (`/tmp/agent04-ui-test-attempt.log`). Failures were deterministic-fixture issues: the synthetic GPX legs were too short for pause/boundary assertions, and `traffic-status` was hidden in a collapsed disclosure.
- Second UI attempt after fixture/accessibility fixes: 10 tests executed, 1 failure (`/tmp/agent04-ui-test-attempt2.log`); boundary confirmation completed too quickly because the second fast leg was only 0.5 seconds.
- Focused boundary test after extending only the post-boundary fast leg: PASS (`** TEST SUCCEEDED **`, `/tmp/ui-boundary.log`).
- Final full UI run: `SIMULATOR_ID=EDD9B083-63F1-44E6-9A7B-0A6964CC2561 Scripts/test-ios.sh`; 10 tests, 0 failures in 76.164 seconds, `** TEST SUCCEEDED **` (`/tmp/agent04-ui-test-final2.log`).

Final UI coverage includes initial inactive/no-permission state, invalid hold inputs disabled, explicit hold preview start, pause/resume of synthetic GPX, boundary confirmation, stop-unknown fake scenario, route preview confirmation, stale traffic label, unavailable real-device mode, and accessibility identifiers.

## D05 — lifecycle, privacy and error handling

Implemented exact tests: `testOldAsyncResultCannotReviveStoppedSession`, `testModeChangeCancelsDraftRequest`, `testForegroundReadsSnapshotWithoutAutoResume`, `testClearAcknowledgedNotPhysicalObservation`, `testProviderCredentialsNotInUserError`, `testOversizeImportRejected`, `testStopCancelsRefresh`.

Evidence: final `swift test --filter LifecycleModelTests` — 8 tests, 0 failures (`/tmp/optin-test3.log`).

The first five regression behaviors were already present as a consequence of D01-D03 implementation, so their initial red phase was not independently reproduced; this is a process limitation. `testStopCancelsRefresh` was added after implementing the D06 coordinator and verifies integration cancellation. No failing checks were removed and no test was converted into a tautology intentionally.

Lifecycle behavior now cancels route refresh when a scene becomes inactive/backgrounded. On becoming active it refreshes the snapshot and only resumes refresh scheduling for an already-running driving session; it does not resume playback or claim continued physical state. Raw provider/transport errors are replaced with static sanitized messages. Stop acknowledgement text explicitly says physical location was not independently verified.

Commit: `bd3cba42047baf2ca2f22ef12f8089dd997882d0`.

## D06 — traffic refresh orchestration

Implemented `Sources/AppModel/RouteRefreshCoordinator.swift` and exact tests in `Tests/AppModelTests/RefreshCoordinatorTests.swift` using a manual monotonic clock, fake routing provider, fake driving compiler, and fake session runtime.

Evidence:

- Initial coordinator run exposed two real scheduling defects: the recurring schedule waited an extra interval after each refresh, producing 15 rather than 30 requests/hour, and the delayed in-flight case missed the expected next refresh. These were fixed by keeping one continuous absolute-deadline loop and skipping missed deadlines without catch-up bursts.
- Final `swift test --filter RefreshCoordinatorTests`: 12 tests, 0 failures (`/tmp/d06-tests.log`).

Implemented exact tests: `testNoRefreshBefore120Seconds`, `testThirtyScheduledRefreshesInOneHour`, `testPausedOrStoppedNoRefresh`, `testOneInFlightAndNoCatchUpBurst`, `testChangedGeometryRetainsOldTimeline`, `testSameVersionDifferentVerticesRejected`, `testStaleResponseDiscardedAfterNewSession`, `testRefreshSpliceHandshake`, `testExpiredAnchorRetriesOnce`, `testProviderFailureShowsStale`, `testNoNetworkInStrictGPX`, `testNoRouteExportOrPersistence`.

Behavior implemented:

- 120 second default interval, one request in flight, absolute scheduling, and missed-refresh skipping.
- No request before the first 120 second deadline.
- Up to 30 scheduled refreshes in one uninterrupted active hour after the initial route calculation request; this is a designed request count, not measured provider billing.
- Cancellation on pause, stop, explicit opt-out, scene inactive/background, session generation change, or coordinator replacement. Resume starts a fresh interval rather than bursting. Refresh is off unless explicitly opted in.
- Running generated-driving session validation before network use.
- Exact geometry-version and vertex continuity validation; changed geometry retains the old timeline and marks traffic stale/changed.
- Splice-anchor request, off-main remaining-timeline compilation, runtime commit, one stale-anchor retry without another provider request, and stale labeling on failure.
- No route export or persistence API was added. Refresh state is memory-only.

Process limitation: because the continuation session already contained partial traffic design context, the first coordinator implementation was written before these tests were executed. The failing first run did expose and drive correction of real scheduling defects, but this was not a pure red-first cycle.

## Final verification

- `Scripts/test.sh` final run after all implementation commits: 59 package tests, 0 failures (`/tmp/agent04-full-test-final4.log`).
- `Scripts/build-ios.sh` final unsigned simulator build after all implementation commits: PASS, both app and observer targets (`/tmp/postreview-ios-build5.log`).
- `SIMULATOR_ID=EDD9B083-63F1-44E6-9A7B-0A6964CC2561 Scripts/test-ios.sh` final full run: 10 UI tests, 0 failures in 76.320 seconds (`/tmp/agent04-ui-test-final.log`).

The full UI run was performed before the final non-behavioral test-prefill/accessibility adjustments; focused hold/import gating was rerun separately. Final package tests and final iOS build were rerun after the model changes. Refresh requires explicit opt-in; preview composition does not enable live/provider traffic.

## Blocked and unsupported claims

| Gate/claim | Status | Reason |
|---|---|---|
| D07 integration against concrete Agents 01-03 implementations | BLOCKED | Maintainer has not reviewed/merged Agents 01-03 at this base. AppModel compiles against protocol fakes as required. |
| Physical iPhone injection and clear behavior | BLOCKED / NOT RUN | No user-owned provisioned physical iPhone, signing, reviewed transport, or independent observer evidence available. |
| Background playback/refresh | NOT RUN / NOT CLAIMED | No approved background execution evidence; no hidden workaround added. Scene inactivity cancels refresh orchestration. |
| Live traffic/provider routing | BLOCKED / NOT RUN | No approved provider terms, credential, region coverage, display permission, or live provider evidence. All routes in app preview are synthetic fixtures. |
| Real-device compatibility matrix | NOT CLAIMED | iOS 17 is only the compile floor. No exact hardware/OS/build compatibility was measured. |
| Physical restoration after stop | NOT CLAIMED | Service acknowledgement is displayed as acknowledgement only, never independent physical observation. |
| App Store/release readiness | NOT CLAIMED | Owner/license/distribution decisions and G5-G8 evidence are absent. |

## Remaining integration requirement

When the maintainer merges Agents 01-03, Agent 04 must merge the new maintainer-approved base into this branch, bind concrete implementations only at the composition root, rerun package/iOS/UI verification, and record `docs/evidence/integration-<date>.md`. That integration was intentionally not performed now.
