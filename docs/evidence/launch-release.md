# Launch D release-engineering evidence

Evidence date: December 4, 2026 UTC. Issue: [#13](https://github.com/skytuhua-org/locationlab/issues/13). Branch: `launch/04-release-engineering`.

Accepted launch base: [`273c46358533a364baca0d38655042531c063a04`](https://github.com/skytuhua-org/locationlab/commit/273c46358533a364baca0d38655042531c063a04), created by merged PR [#14](https://github.com/skytuhua-org/locationlab/pull/14). While this branch was in review, accepted main advanced through launch app integration and iPhone-only metadata to [`b4d13388ae01076e1c38e016abb411606f638003`](https://github.com/skytuhua-org/locationlab/commit/b4d13388ae01076e1c38e016abb411606f638003). Launch D incorporated that revision by normal merge; no branch was reset or rewritten.

Validated implementation/integration commit: `3ead6bf8a7d7abc900df4c15b58e34917635dae9` (`Count all simulator test bundles`). It contains the normal merge of accepted main `b4d13388ae01076e1c38e016abb411606f638003`, Launch D implementation, the maintainer artifact-helper/deterministic-test repairs, and the multi-bundle XCTest counting repair. This evidence file was updated in documentation-only commits after that validation; no source or project behavior changes were required for the local merged-revision results below. Final PR-head and post-merge CI evidence is consolidated below. Because a commit cannot contain the result of a future check run on itself, any future documentation-only head still reports its newest check run in its PR body.

## Toolchain actually used locally

| Fact | Recorded value |
|---|---|
| UTC capture | 2026-12-04T08:10:21Z |
| macOS | macOS 26.6.2 build 25G83 |
| Kernel | Darwin 25.6.0 arm64 |
| Xcode | Xcode 26.6, build 17F113 |
| Swift | Apple Swift 6.3.3 (swiftlang-6.3.3.1.3 clang-2100.1.1.101), target arm64-apple-macosx26.0 |
| XcodeGen | 2.49.0 |
| iOS SDKs | iphoneos26.5, iphonesimulator26.5 |
| Simulator runtimes visible | iOS 26.5 (23F73), iOS 27.0 (24A434) |
| UI-test simulator selected by script | temporary dedicated iPhone 18 Pro, iOS 27.0; deleted after the run |

`Scripts/toolchain-report.sh` generated these facts and intentionally does not record Apple accounts, signing identities, physical device identifiers or pairing data.

## Actual local validation results on the integrated revision

| Command/check | Result | Evidence |
|---|---|---|
| Pre-change baseline `Scripts/test.sh` at accepted launch-base content | PASS | 259 XCTest cases, 0 failures; completed before implementation edits |
| `Scripts/validate-release-scripts.sh` | PASS | shell syntax, Python syntax, parser/selector/artifact self-tests, project metadata uniqueness and secret-like filename scan passed |
| Negative parser fixture with `Executed 0 tests` | EXPECTED REJECTION | helper exited nonzero: below required minimum 1 |
| Negative parser fixture with no XCTest execution line | EXPECTED REJECTION | helper exited nonzero rather than accepting a green no-op |
| Post-change `Scripts/test.sh` before merging newer main | PASS | `XCTEST_COUNT_OK label=Swift package XCTest executed=259 failures=0` |
| First post-evidence full `Scripts/test.sh` on `6f25a476906767a07604a1469e9e85f8a82c024a` | FAIL once | `DeviceRuntimeTests.DrivingSpliceTests.testExpiredDuringSpliceConstructionRejected` failed its `XCTAssertTrue(gated)` wait fixture after 0.137 s; no source/test change was made |
| Targeted flaky-test investigation | PASS 3/3 targeted, then PASS 6/6 full-suite reruns before merging newer main | targeted `swift test --filter DrivingSpliceTests.testExpiredDuringSpliceConstructionRejected` passed three times; one full rerun plus five stress runs each passed 259/259 XCTest |
| Integrated-revision `Scripts/validate-release-scripts.sh` | PASS | passed after merging `b4d13388ae01076e1c38e016abb411606f638003` and after the multi-bundle parser repair |
| Integrated-revision `Scripts/test.sh` | PASS | `XCTEST_COUNT_OK label=Swift package XCTest executed=286 failures=0`; count includes merged app-model recovery coverage |
| Maintainer artifact-helper error-path repair | PASS | missing-artifact inspection returns structured errors rather than crashing; self-test covers the regression |
| Maintainer deterministic splice-test repair | PASS | `testExpiredDuringSpliceConstructionRejected` no longer polls scheduler waiter counts; full package suite passed 286/286 after integration |
| Maintainer multi-bundle XCTest counting repair | PASS | integrated simulator validation now sums each `All tests` bundle aggregate instead of reporting only the largest single suite; parser self-test passed |
| Integrated-revision `Scripts/build-ios.sh` (Debug) | PASS | both LocationLab and LocationObserver built unsigned for iphonesimulator26.5; both artifact inspections ended `ARTIFACT_INSPECT_OK` |
| Integrated-revision `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` | PASS | both LocationLab and LocationObserver built unsigned for iphonesimulator26.5; both artifact inspections ended `ARTIFACT_INSPECT_OK` |
| Integrated-revision `Scripts/test-ios-ci.sh` | PASS | temporary dedicated iPhone 18 Pro/iOS 27.0 simulator; `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=22 failures=0`, composed of 12 UI tests plus 10 hosted platform tests; result bundle `.build/test-results/locationlab-ui.2wyQIN/LocationLabUI.xcresult` |
| Startup/recovery/unknown-state regression coverage in integrated package suite | PASS | included in the same 286/286 XCTest run: initial/idle no-start behavior, unavailable-device rejection, persistent unknown stop state, startup recovery not setting a coordinate, failed startup recovery remaining unknown and RecoveryMarker clearing behavior |
| Release artifact strict distribution-signing inspection | EXPECTED REJECTION | unsigned/adhoc simulator app has no distribution team; not a signed candidate |

No test was removed, skipped, quarantined or converted to a tautology. The `swift test` output also contains a Swift Testing line reporting zero tests because the package currently uses XCTest; the release helper validates the nonzero XCTest aggregate rather than treating that zero-count line as failure or success evidence.

## Generated unsigned bundle metadata

Both integrated Debug and Release inspections produced the same relevant metadata:

| Target | Bundle identifier | Version/build | Minimum OS | Platforms | Device family | Architectures | Signing | Entitlements XML | Privacy manifests |
|---|---|---|---|---|---|---|---|---|---|
| LocationLab | `org.skytuhua.locationlab` | 0.1.0 / 1 | 17.0 | iPhoneSimulator | `[1]` (iPhone) | x86_64, arm64 | adhoc, no team | 0 bytes | 0 |
| LocationObserver | `org.skytuhua.locationlab.observer` | 0.1.0 / 1 | 17.0 | iPhoneSimulator | `[1]` (iPhone) | x86_64, arm64 | adhoc, no team | 0 bytes | 0 |

The bundle identifiers are unique. Version/build match `project.yml`. These are unsigned simulator `.app` bundles, not IPAs, not signed release candidates and not distribution evidence. No release-artifact checksum is recorded because no signed release artifact exists; hashing mutable local simulator build directories would not identify a distributable candidate.

Static release-scope review: no `.entitlements` or `PrivacyInfo.xcprivacy` files are present; `project.yml`, `App`, `Observer` and `Sources` contain no `UIBackgroundModes` or `com.apple.developer` entries. The only location usage string is the observer's when-in-use explanation. UI-test-only arguments and the unknown-clear fake are inside `#if DEBUG` in `App/PreviewComposition.swift`; current-main Release artifact inspection reports zero entitlements XML bytes and `debug_hook_marker_count=0`. This is a preliminary unsigned-bundle review, not a signed-archive or Xcode privacy-report certification.

## Redacted validation support matrix for this revision

| Environment | Result for this revision | Not established |
|---|---|---|
| Local macOS 26.6.2, Xcode 26.6, Swift 6.3.3, iPhoneSimulator SDK 26.5 | integrated revision passed 286/286 package XCTest and unsigned Debug/Release simulator builds; integrated UI plus hosted platform validation passed 22/22 on temporary iPhone 18 Pro/iOS 27.0 | not a signed-device or distribution result |
| GitHub macOS 15.8.2, Xcode 16.4, Swift 6.1.2, XcodeGen 2.49.0 | final PR #17 head passed 286/286 package XCTest plus 22/22 integrated simulator XCTest; final merged PR #37 head `d5e98b20ca9f439b88f81567ddb1bc3b124dc903` passed 307/307 package XCTest plus 29/29 integrated simulator XCTest; exact run/job links are in the CI evidence below | not a signed-device or distribution result |
| Physical iPhone | NOT RUN/BLOCKED: no authorized device, signing identity, team or provisioning input | no hardware/OS compatibility, background behavior or native-transport claim |
| Live network/provider routing | NOT RUN/BLOCKED: no owner-approved provider terms, credential or regional validation | no live-traffic or provider compatibility claim |

## Product asset, privacy and licensing inventory

| Item | Status on audited main | Required decision/evidence |
|---|---|---|
| App icon and visual assets | MISSING/BLOCKED | Owner-approved product identity and artwork; no placeholder or fabricated owner asset was added |
| Screenshots and public description | NOT PREPARED/BLOCKED | Owner-approved scope, channel and privacy review; screenshots must not expose private locations/traces |
| Support URL/contact and privacy URL/disclosures | MISSING/BLOCKED | Owner-controlled public support/privacy destinations and accurate data-handling statements |
| App-review notes and age-rating answers | NOT PREPARED/BLOCKED | Channel selection plus owner-approved feature scope and supported device matrix |
| Repository source license/contributor terms | MISSING/BLOCKED | Explicit owner decision; public visibility is not a license grant |
| Privacy manifest/required-reason review | PARTIAL static review only | No `PrivacyInfo.xcprivacy` or third-party SDK is present in the unsigned simulator build. A preliminary source scan for common required-reason symbols (`stat`/`fstat`/`getattrlist`, file timestamp attributes, `mach_absolute_time`, `sysctl`, disk-capacity keys, active keyboard APIs and `UserDefaults`) found no app/observer/package-source matches; exact signed candidate still requires Xcode privacy-report/review because static search is not a compliance certification |
| Release notes and rollback procedure | TEMPLATE/PROCEDURE PRESENT | `docs/RELEASE-NOTES-TEMPLATE.md` and the rollback runbook exist; exact candidate scope/known issues still require owner approval |
| Observer distribution scope | NOT APPROVED | Observer remains a development validation tool, not automatically a second public app |

## Apple/platform policy review

Apple public documentation was rechecked on December 4, 2026 UTC:

- App Store Connect uploads currently require Xcode 26 or later and an iOS 26 or later SDK since April 28, 2026; uploaded iOS/iPadOS apps must target iOS 13 or later since September 9, 2026. The project deployment target is iOS 17.0, but that is only a compile floor.
- App Review Guidelines 2.1, 2.5.1, 2.5.4, 2.5.19, 5.1 and 5.2.2 remain applicable to completeness, public API intended use, background services, hidden features, privacy/location and third-party content permission.
- Required-reason API/privacy-manifest rules apply to app and third-party SDK code. This candidate has no remote SwiftPM packages or bundled third-party SDKs and artifact inspection found zero privacy manifests; final distribution still requires Xcode privacy-report/review on the exact signed candidate.

Conclusion: distribution eligibility is **not established**. No channel has been owner-approved, no signed artifact exists, physical behavior is unvalidated, live-provider permission is absent, product/privacy assets are incomplete and public API/entitlement eligibility cannot be confirmed for a native transport that has not been approved or integrated.

## Gate status for this Launch D revision

| Gate | Status for this revision | Evidence/gap |
|---|---|---|
| G0 baseline | PASS offline regression only | 307/307 XCTest passed on current audited main plus the Launch D diff; branch protection requires `package-tests` and `ios-build` with strict linear history |
| G1 GPX core | PASS offline regression only | Included in the 307/307 merged package XCTest run; no private GPX used |
| G2 drive core | PASS offline regression only | Included in the 307/307 merged package XCTest run; synthetic fixture only |
| G3 runtime core | PASS offline regression only | Included in the 307/307 merged package XCTest run; fake/preview transport only |
| G4 integrated preview | PASS offline/simulator only | unsigned Debug/Release simulator builds pass; integrated simulator validation passes 16/16 UI plus 13/13 hosted platform tests; no physical claim |
| G5 real set/hold/clear | BLOCKED | no approved native transport, no physical iPhone, no Apple team/provisioning/signing evidence |
| G6 physical movement/background | BLOCKED | depends on G5 plus authorized physical scenarios |
| G7 live traffic | BLOCKED | no provider terms/permission, credential, budget or regional validation |
| G8 public release | BLOCKED | no owner-approved channel/scope/artifact/license/privacy/assets; no signed candidate; no physical/provider evidence |

## External blockers and required owner/maintainer inputs

1. **Physical signing/install validation: BLOCKED.** Local inspection found only simulated devices through `devicectl` and zero codesigning identities in the current keychain. No physical authorized iPhone, Apple team, provisioning profile or account credential is available to this worker/CI.
2. **Distribution channel: BLOCKED on owner.** No development/ad-hoc/TestFlight/App Store/preview-only product decision or reviewer is recorded.
3. **Repository/binary license and contributor policy: BLOCKED on owner.** Inventory documents the missing decision; no license was selected by this worker.
4. **Product assets/support/privacy disclosures: BLOCKED on owner.** Product icon/screenshots, accurate public description, support/privacy URLs, data disclosures, review notes and age-rating answers cannot be fabricated.
5. **Native transport and entitlements: BLOCKED on A/maintainer/owner.** No approved transport, dependency, entitlement or physical evidence exists.
6. **Live routing/provider rights: BLOCKED on B/owner.** No approved provider terms, restricted credential, budget or regional validation exists.
7. **XcodeGen reproducibility limitation: RESOLVED in this continuation.** CI and release generation use the pinned upstream XcodeGen 2.49.0 zip installed by `Scripts/install-xcodegen.sh` with SHA-256 verification. An unpinned system generator is not used unless explicitly enabled for non-release local experimentation.

## Continuation validation on audited main plus the Launch D diff

The continuation initially audited main `c58dae77e0aa08d87335b71542c982c43d4ba50b`. During the continuation, main advanced first to `7ea4b4cb69a7e97f32f25eff6a3ead6cae2dc1b1` through maintainer PR [#33](https://github.com/skytuhua-org/locationlab/pull/33), then to `d29ac10ff6c147abcbbd4e4f3895dae21a890331` through maintainer PR [#36](https://github.com/skytuhua-org/locationlab/pull/36), to `ad16d4ce76c0fe8983313aed808798303b4e5943` through maintainer PR [#40](https://github.com/skytuhua-org/locationlab/pull/40), and to `741ba3a9a78a7875820d0f6911cb5f072a4cfd61` through maintainer PR [#32](https://github.com/skytuhua-org/locationlab/pull/32); the branch incorporated those revisions by normal merge/fast-forward without resetting or rewriting work. The validation below ran on that current main tree plus only the Launch D-owned script/CI/documentation diff in the continuation PR. After the final PR #40 integration, `Scripts/test.sh` was rerun locally and passed 307/307; full simulator build/UI validation of the exact final head is supplied by the final PR checks rather than falsely backdated to the earlier local run; those final checks passed 29/29 integrated simulator XCTest. The branch was squash-merged as `98d0c9514690107a210a9a0ce279a3ebc6805de6`. The final commit SHA and post-push check-run URLs were initially recorded in the PR body because a commit cannot contain its own future check-run result; this post-merge evidence correction now records those exact results here as well.

| Command/check | Result | Evidence |
|---|---|---|
| `Scripts/install-xcodegen.sh` | PASS | downloaded/cached pinned XcodeGen 2.49.0; zip SHA-256 `ae5598b33a19ad1e23e775d6648f97375c3529c970905f489358a21055b65e53` verified before installation |
| `Scripts/generate-xcode.sh` | PASS | generated project using pinned XcodeGen 2.49.0 rather than an unpinned Homebrew installation |
| `Scripts/toolchain-report.sh` | PASS | reported `xcodegen=Version: 2.49.0 pinned=2.49.0`; local toolchain remained macOS 26.6.2, Xcode 26.6 build 17F113, Swift 6.3.3, iPhoneSimulator SDK 26.5 |
| `Scripts/validate-release-scripts.sh` | PASS | shell/Python syntax, helper self-tests, project metadata validation and secret-like filename scan passed |
| `Scripts/test.sh` | PASS | `XCTEST_COUNT_OK label=Swift package XCTest executed=307 failures=0` |
| `Scripts/build-ios.sh` (Debug) | PASS | both app targets built unsigned; artifact inspection passed; debug-hook scanning is explicitly reported as not scanned unless requested |
| `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` | PASS | both app targets built unsigned; artifact inspection passed and Release executables reported `debug_hook_marker_count=0` |
| `Scripts/test-ios-ci.sh` | PASS | final PR #37 CI passed `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=29 failures=0`, composed of 16 UI tests plus 13 hosted platform tests. Separately, earlier pre-PR40 local validation passed 26/26 on a temporary dedicated iPhone 18 Pro/iOS 27.0 simulator; result bundle `.build/test-results/locationlab-ui.Ei6QXy/LocationLabUI.xcresult`; temporary simulator deletion verified afterward |
| Startup/recovery/unknown-state coverage | PASS | included in the final 307/307 package and 29/29 simulator validation, including startup recovery/interrupted transport behavior and the UI unknown-stop/fake-clear scenario |
| Pinned-installer negative control | EXPECTED REJECTION | a deliberately corrupted copy of `Scripts/xcodegen-pin.env` caused `Scripts/install-xcodegen.sh` to exit nonzero on SHA-256 mismatch before installation |
| Unpinned-generator negative control | EXPECTED REJECTION | without the pinned installation or explicit `XCODEGEN_ALLOW_SYSTEM=1`, `Scripts/generate-xcode.sh` exited nonzero instead of silently using an unpinned system generator |
| Strict distribution-signing inspection | EXPECTED REJECTION | the unsigned/adhoc Release simulator app exits nonzero with `--require-distribution-signature`; it is not misreported as a signed candidate |
| Manual independent observer simulator validation | PASS WITH KNOWN UI STATUS ISSUE | dedicated temporary iPhone 18 Pro/iOS 27.0 simulator; unsigned Debug LocationObserver installed/launched; when-in-use permission granted through the normal prompt; initial receiver sample reported `simulated=true, accessory=false`; a short non-private simulator location scenario increased bounded local samples to 13; Stop restored Start/Stop state; Clear Local Samples reset the count to 0; the temporary simulator was deleted. No raw coordinates or private traces were recorded or published. A transient `Location updates failed. Recording state is unchanged.` status remained visible even while later samples continued to arrive; because Observer is Launch A-owned, Launch D documents this as an owner/maintainer-coordinated observer status/display issue rather than editing it here |

These results validate the offline/simulator release-engineering gates only. They do not change any G5-G8 blocker and do not produce a signed artifact checksum because no signed release artifact exists. Simulator Core Location samples are not physical-device evidence; the observer source metadata correctly reported software simulation. The stale observer failure-status text after transient location errors is a documented Launch A/maintainer UX-status follow-up, not evidence of a physical observer failure or success.

## CI evidence

Historical validated implementation commit CI evidence before the final integration/evidence update:

| Check/workflow evidence | Result | Exact facts |
|---|---|---|
| Pull-request workflow run | SUCCESS | [run 47292655534](https://github.com/skytuhua-org/locationlab/actions/runs/47292655534), validated implementation commit `c1b28e3e21446a587bfe01e25edeb923c3695ffa` |
| Required `package-tests` job | SUCCESS | [job 144905430758](https://github.com/skytuhua-org/locationlab/actions/runs/47292655534/job/144905430758); `RELEASE_SCRIPT_VALIDATION_OK`; `XCTEST_COUNT_OK label=Swift package XCTest executed=265 failures=0` |
| Required `ios-build` job | SUCCESS | [job 144905431341](https://github.com/skytuhua-org/locationlab/actions/runs/47292655534/job/144905431341); `RELEASE_SCRIPT_VALIDATION_OK`; unsigned Debug and Release builds succeeded; four artifact inspections ended `ARTIFACT_INSPECT_OK` with `device_family=1`; UI tests `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=10 failures=0` |
| CI toolchain recorded by job | RECORDED | macOS 15.8.2 build 24H232; Xcode 16.4 build 16F6; Swift 6.1.2; XcodeGen 2.49.0; dedicated CI simulator iPhone 17/iOS 26.2 |
| Earlier pre-repair pull-request run | SUCCESS but superseded | [run 47288064746](https://github.com/skytuhua-org/locationlab/actions/runs/47288064746), head `3e3925bbdeba0ee208163a45a3b5bcd879ef4a89`; superseded by maintainer fixes and newer runs |
| Intermediate evidence-only head runs | CANCELLED by branch concurrency | heads `d88610981082756241b9dcfb59e73ae03afea696` runs [47291638702](https://github.com/skytuhua-org/locationlab/actions/runs/47291638702) and [47291633457](https://github.com/skytuhua-org/locationlab/actions/runs/47291633457) were cancelled when newer head `c1b28e3e21446a587bfe01e25edeb923c3695ffa` was pushed; no failure was observed |

Required check names `package-tests` and `ios-build` are preserved. CI still uses no secrets, signing materials, hardware, provider credentials or upload permission.

### Final Launch D pull-request evidence

| Check/workflow evidence | Result | Exact facts |
|---|---|---|
| Pull-request workflow run | SUCCESS | [run 47298385375](https://github.com/skytuhua-org/locationlab/actions/runs/47298385375), final PR #17 head `aa2315a96f34c447e93b365ad09cb51d97d72fd0` |
| Required `package-tests` job | SUCCESS | [job 144924842964](https://github.com/skytuhua-org/locationlab/actions/runs/47298385375/job/144924842964); `XCTEST_COUNT_OK label=Swift package XCTest executed=286 failures=0` |
| Required `ios-build` job | SUCCESS | [job 144924843449](https://github.com/skytuhua-org/locationlab/actions/runs/47298385375/job/144924843449); unsigned Debug/Release builds passed; `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=22 failures=0` |
| Merge result | MERGED BY MAINTAINER | PR [#17](https://github.com/skytuhua-org/locationlab/pull/17) merged as `a440f585e843cfaa369a9f68c84fdeb37e1e4644`; this worker did not merge it |

### Continuation pull-request CI evidence before the latest main integration

PR [#37](https://github.com/skytuhua-org/locationlab/pull/37) head `9bae2191345760331e1e9ed308a56805bd07968e` was validated after the pinned-installer, artifact-inspector, CI-trigger and documentation changes but before maintainer PR #36 was incorporated:

| Check/workflow evidence | Result | Exact facts |
|---|---|---|
| Pull-request workflow run | SUCCESS | [run 47356208512](https://github.com/skytuhua-org/locationlab/actions/runs/47356208512), head `9bae2191345760331e1e9ed308a56805bd07968e` |
| Required `package-tests` job | SUCCESS | [job 145121309704](https://github.com/skytuhua-org/locationlab/actions/runs/47356208512/job/145121309704); `RELEASE_SCRIPT_VALIDATION_OK`; `XCTEST_COUNT_OK label=Swift package XCTest executed=303 failures=0` |
| Required `ios-build` job | SUCCESS | [job 145121306897](https://github.com/skytuhua-org/locationlab/actions/runs/47356208512/job/145121306897); `XCODEGEN_INSTALL_OK version=2.49.0` with pinned zip SHA-256 verification; `xcodegen=Version: 2.49.0 pinned=2.49.0`; unsigned Debug/Release builds passed; Debug inspections explicitly reported `debug_hook_marker_count=not_scanned`; Release scans reported `debug_hook_marker_count=0`; dedicated iPhone 17/iOS 26.2 simulator; `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=26 failures=0` |

### Current audited main evidence

Main advanced after PR #17 through other launch workers and maintainer repairs. The first continuation audit revision was [`c58dae77e0aa08d87335b71542c982c43d4ba50b`](https://github.com/skytuhua-org/locationlab/commit/c58dae77e0aa08d87335b71542c982c43d4ba50b), created by PR [#31](https://github.com/skytuhua-org/locationlab/pull/31). It advanced through maintainer PRs [#33](https://github.com/skytuhua-org/locationlab/pull/33), [#36](https://github.com/skytuhua-org/locationlab/pull/36), [#40](https://github.com/skytuhua-org/locationlab/pull/40) and [#32](https://github.com/skytuhua-org/locationlab/pull/32). The final integrated PR #37 head was `d5e98b20ca9f439b88f81567ddb1bc3b124dc903`, merged to main as squash commit `98d0c9514690107a210a9a0ce279a3ebc6805de6`.

| Check/workflow evidence | Result | Exact facts |
|---|---|---|

| Final merged PR #37 workflow run | SUCCESS | [run 47368078015](https://github.com/skytuhua-org/locationlab/actions/runs/47368078015), head `d5e98b20ca9f439b88f81567ddb1bc3b124dc903`; squash merge commit `98d0c9514690107a210a9a0ce279a3ebc6805de6` |
| Final merged PR #37 `package-tests` job | SUCCESS | [job 145163238089](https://github.com/skytuhua-org/locationlab/actions/runs/47368078015/job/145163238089); `XCTEST_COUNT_OK label=Swift package XCTest executed=307 failures=0` |
| Final merged PR #37 `ios-build` job | SUCCESS | [job 145163237305](https://github.com/skytuhua-org/locationlab/actions/runs/47368078015/job/145163237305); pinned XcodeGen validated; unsigned Debug/Release builds passed; Debug inspections explicitly reported `debug_hook_marker_count=not_scanned`; Release scans reported `debug_hook_marker_count=0`; `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=29 failures=0` |
| PR #33 main workflow run | SUCCESS | [run 47350988384](https://github.com/skytuhua-org/locationlab/actions/runs/47350988384), head `7ea4b4cb69a7e97f32f25eff6a3ead6cae2dc1b1`; package job passed 303/303 and integrated simulator job passed 26/26 |
| PR #36/pre-PR40 main workflow run | SUCCESS | [run 47356337674](https://github.com/skytuhua-org/locationlab/actions/runs/47356337674), head `d29ac10ff6c147abcbbd4e4f3895dae21a890331` |
| Required `package-tests` job on pre-PR40 main | SUCCESS | [job 145121762812](https://github.com/skytuhua-org/locationlab/actions/runs/47356337674/job/145121762812); `XCTEST_COUNT_OK label=Swift package XCTest executed=304 failures=0` |
| Required `ios-build` job on pre-PR40 main | SUCCESS | [job 145121762166](https://github.com/skytuhua-org/locationlab/actions/runs/47356337674/job/145121762166); unsigned Debug/Release builds passed; artifact inspections ended `ARTIFACT_INSPECT_OK`; Release scans reported `debug_hook_marker_count=0`; dedicated simulator; `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=26 failures=0` |
| CI toolchain recorded by pre-PR40 main job | RECORDED | macOS 15.8.2 build 24H232; Xcode 16.4 build 16F6; Swift 6.1.2; XcodeGen 2.49.0; this main run predates the pinned-installer continuation, while PR #37 CI separately validated the pinned installer |
| Local signing/device prerequisites rechecked | STILL BLOCKED | On December 4, 2026 the release machine still exposes only simulated devices, zero valid codesigning identities and zero provisioning profiles. Exact simulator identifiers are not published. |

The count changed from 286/286 package plus 22/22 simulator tests at PR #17 to 307/307 plus 29/29 because Launch A/B/C maintainer PRs added routing execution, UI cancellation/replay, interrupted-transport recovery, recovery-marker regression coverage and three additional hosted platform tests. Release artifact inspection now also rejects UI-test/debug hook activation markers in Release executables. The continuation repaired the inspector so an unscanned Debug artifact reports `not_scanned` rather than a misleading zero count.

## Release decision

No tag, archive upload, IPA, TestFlight upload or App Store submission is authorized or performed. This revision is a release-engineering readiness improvement, not a release certificate. G8 remains BLOCKED.
