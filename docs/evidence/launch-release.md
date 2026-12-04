# Launch D release-engineering evidence

Evidence date: December 4, 2026 UTC. Issue: [#13](https://github.com/skytuhua-org/locationlab/issues/13). Branch: `launch/04-release-engineering`.

Accepted launch base: [`273c46358533a364baca0d38655042531c063a04`](https://github.com/skytuhua-org/locationlab/commit/273c46358533a364baca0d38655042531c063a04), created by merged PR [#14](https://github.com/skytuhua-org/locationlab/pull/14). The isolated worktree was created from that exact `origin/main` revision; `git status --short` was clean before changes and `git merge-base --is-ancestor 273c46358533a364baca0d38655042531c063a04 HEAD` passed. While this branch was in review, maintainer-merged main advanced through [#15](https://github.com/skytuhua-org/locationlab/pull/15) and [#16](https://github.com/skytuhua-org/locationlab/pull/16) to `52736852bcc2168347988c1f17a63d9921c53826`; Launch D incorporated that accepted main revision by normal merge, with no reset or rewrite.

Validated implementation/integration commit: `c1b28e3e21446a587bfe01e25edeb923c3695ffa` (`Harden release validation helpers`). It contains Launch D implementation commit `a170a42b47dd3f15b83c742eb9de2216c799df0c`, accepted main revisions, maintainer-approved iPhone-only metadata from #19, the maintainer's deterministic splice-test repair and the artifact-helper error-path repair. This evidence file is updated in a following documentation-only commit, so the final PR head SHA is newer; no source, script, workflow or project behavior changes after `c1b28e3e21446a587bfe01e25edeb923c3695ffa` are required for the validation results below.

## Toolchain actually used locally

| Fact | Recorded value |
|---|---|
| UTC capture | 2026-12-04T07:02:56Z |
| macOS | macOS 26.6.2 build 25G83 |
| Kernel | Darwin 25.6.0 arm64 |
| Xcode | Xcode 26.6, build 17F113 |
| Swift | Apple Swift 6.3.3 (swiftlang-6.3.3.1.3 clang-2100.1.1.101), target arm64-apple-macosx26.0 |
| XcodeGen | 2.49.0 |
| iOS SDKs | iphoneos26.5, iphonesimulator26.5 |
| Simulator runtimes visible | iOS 26.5 (23F73), iOS 27.0 (24A434) |
| UI-test simulator selected by script | temporary dedicated iPhone 18 Pro, iOS 27.0; deleted after the run |

`Scripts/toolchain-report.sh` generated these facts and intentionally does not record Apple accounts, signing identities, physical device identifiers or pairing data.

## Actual local validation results

| Command/check | Result | Evidence |
|---|---|---|
| Pre-change baseline `Scripts/test.sh` at accepted launch-base content | PASS | 259 XCTest cases, 0 failures; completed before implementation edits |
| `Scripts/validate-release-scripts.sh` | PASS | shell syntax, Python syntax, parser/selector/artifact self-tests, project metadata uniqueness and secret-like filename scan passed |
| Negative parser fixture with `Executed 0 tests` | EXPECTED REJECTION | helper exited nonzero: below required minimum 1 |
| Negative parser fixture with no XCTest execution line | EXPECTED REJECTION | helper exited nonzero rather than accepting a green no-op |
| Post-change `Scripts/test.sh` before merging newer main | PASS | `XCTEST_COUNT_OK label=Swift package XCTest executed=259 failures=0` |
| First post-evidence full `Scripts/test.sh` on `6f25a476906767a07604a1469e9e85f8a82c024a` | FAIL once | `DeviceRuntimeTests.DrivingSpliceTests.testExpiredDuringSpliceConstructionRejected` failed its `XCTAssertTrue(gated)` wait fixture after 0.137 s; no source/test change was made |
| Targeted flaky-test investigation | PASS 3/3 targeted, then PASS 6/6 full-suite reruns before merging newer main | targeted `swift test --filter DrivingSpliceTests.testExpiredDuringSpliceConstructionRejected` passed three times; one full rerun plus five stress runs each passed 259/259 XCTest |
| Merged-revision `Scripts/validate-release-scripts.sh` on `4eccd7d66059d79e30432577378922bb99d7241a` | PASS | shell syntax, Python syntax, parser/selector/artifact self-tests, project metadata uniqueness and secret-like filename scan passed after merging `52736852bcc2168347988c1f17a63d9921c53826` |
| Merged-revision `Scripts/test.sh` on `4eccd7d66059d79e30432577378922bb99d7241a` | PASS | `XCTEST_COUNT_OK label=Swift package XCTest executed=265 failures=0`; the count increased because merged main includes six additional RecoveryMarker XCTest cases |
| Pre-merge `Scripts/build-ios.sh` (Debug) | PASS | both LocationLab and LocationObserver built unsigned for iphonesimulator26.5; artifact inspection passed for both |
| Pre-merge `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` | PASS | both LocationLab and LocationObserver built unsigned for iphonesimulator26.5; artifact inspection passed for both |
| Merged-revision `Scripts/build-ios.sh` (Debug) on `4eccd7d66059d79e30432577378922bb99d7241a` | PASS | both targets built unsigned; both artifact inspections ended `ARTIFACT_INSPECT_OK` with the known device-family warning |
| Merged-revision `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` on `4eccd7d66059d79e30432577378922bb99d7241a` | PASS | both targets built unsigned; both artifact inspections ended `ARTIFACT_INSPECT_OK` with the known device-family warning |
| Pre-merge `Scripts/test-ios-ci.sh` | PASS | temporary dedicated simulator created, serialized UI tests executed, `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=10 failures=0`; temporary simulator was absent from `simctl` afterward |
| Merged-revision `Scripts/test-ios-ci.sh` on `4eccd7d66059d79e30432577378922bb99d7241a` | PASS | temporary dedicated iPhone 18 Pro/iOS 27.0 simulator; serialized UI tests `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=10 failures=0`; result bundle `.build/test-results/locationlab-ui.PiCQgB/LocationLabUI.xcresult` |
| Maintainer artifact-helper error-path repair | PASS | missing-artifact inspection now returns structured errors rather than crashing; self-test covers the regression |
| Maintainer deterministic splice-test repair/full package suite | PASS | `Scripts/test.sh` passed 265/265 XCTest after replacing scheduler-count polling with time advancement while clock reads are paused |
| Maintainer post-#19 Debug/Release unsigned builds | PASS | both targets built in both configurations; four artifact inspections ended `ARTIFACT_INSPECT_OK` |
| Maintainer strict iPhone-only artifact inspection after #19 | PASS | Release `UIDeviceFamily` is `[1]` for LocationLab and LocationObserver |
| Startup/recovery/unknown-state regression coverage in merged package suite | PASS | included in the same 265/265 XCTest run: initial/idle no-start behavior, unavailable-device rejection, persistent unknown stop state, startup recovery not setting a coordinate, failed startup recovery remaining unknown and RecoveryMarker clearing behavior |
| Release artifact strict distribution-signing inspection | EXPECTED REJECTION | unsigned/adhoc simulator app has no distribution team; not a signed candidate |

No test was removed, skipped, quarantined or converted to a tautology. The `swift test` output also contains a Swift Testing line reporting zero tests because the package currently uses XCTest; the release helper validates the nonzero XCTest aggregate rather than treating that zero-count line as failure or success evidence.

## Generated unsigned bundle metadata

Both Debug and Release inspections produced the same relevant metadata:

| Target | Bundle identifier | Version/build | Minimum OS | Platforms | Architectures | Signing | Entitlements XML | Privacy manifests |
|---|---|---|---|---|---|---|---|---|
| LocationLab | `org.skytuhua.locationlab` | 0.1.0 / 1 | 17.0 | iPhoneSimulator | x86_64, arm64 | adhoc, no team | 0 bytes | 0 |
| LocationObserver | `org.skytuhua.locationlab.observer` | 0.1.0 / 1 | 17.0 | iPhoneSimulator | x86_64, arm64 | adhoc, no team | 0 bytes | 0 |

The bundle identifiers are unique. Version/build match `project.yml`. These are unsigned simulator `.app` bundles, not IPAs, not signed release candidates and not distribution evidence.

Generated app `UIDeviceFamily` is now `[1]` for both app targets after maintainer PR #19 added explicit target-level iPhone-only metadata. Strict unsigned-artifact inspection passes for Debug and Release simulator bundles. This is metadata validation only, not distribution evidence.

Static release-scope review: no `.entitlements` or `PrivacyInfo.xcprivacy` files are present; `project.yml`, `App`, `Observer` and `Sources` contain no `UIBackgroundModes` or `com.apple.developer` entries. The only location usage string is the observer's when-in-use explanation. UI-test-only arguments and the unknown-clear fake are inside `#if DEBUG` in `App/PreviewComposition.swift`; Release artifact inspection reported zero entitlements XML bytes. This is a preliminary unsigned-bundle review, not a signed-archive or Xcode privacy-report certification.

## Redacted validation support matrix for this revision

| Environment | Result for this revision | Not established |
|---|---|---|
| Local macOS 26.6.2, Xcode 26.6, Swift 6.3.3, iPhoneSimulator SDK 26.5 | package XCTest and unsigned Debug/Release simulator builds passed on validated pre-repair merged content; local UI passed 10/10 on temporary iPhone 18 Pro/iOS 27.0 | not a signed-device or distribution result |
| GitHub macOS 15.8.2, Xcode 16.4, Swift 6.1.2, XcodeGen 2.49.0 | validated implementation commit `c1b28e3e21446a587bfe01e25edeb923c3695ffa` passed 265/265 package XCTest, unsigned Debug/Release builds and 10/10 UI XCTest on temporary iPhone 17/iOS 26.2 | not a signed-device or distribution result |
| Physical iPhone | NOT RUN/BLOCKED: no authorized device, signing identity, team or provisioning input | no hardware/OS compatibility, background behavior or native-transport claim |
| Live network/provider routing | NOT RUN/BLOCKED: no owner-approved provider terms, credential or regional validation | no live-traffic or provider compatibility claim |

## Apple/platform policy review

Apple public documentation was rechecked on December 4, 2026 UTC:

- App Store Connect uploads currently require Xcode 26 or later and an iOS 26 or later SDK since April 28, 2026; uploaded iOS/iPadOS apps must target iOS 13 or later since September 9, 2026. The project deployment target is iOS 17.0, but that is only a compile floor.
- App Review Guidelines 2.1, 2.5.1, 2.5.4, 2.5.19, 5.1 and 5.2.2 remain applicable to completeness, public API intended use, background services, hidden features, privacy/location and third-party content permission.
- Required-reason API/privacy-manifest rules apply to app and third-party SDK code. This candidate has no remote SwiftPM packages or bundled third-party SDKs and artifact inspection found zero privacy manifests; final distribution still requires Xcode privacy-report/review on the exact signed candidate.

Conclusion: distribution eligibility is **not established**. No channel has been owner-approved, no signed artifact exists, physical behavior is unvalidated, live-provider permission is absent, product/privacy assets are incomplete and public API/entitlement eligibility cannot be confirmed for a native transport that has not been approved or integrated.

## Gate status for this Launch D revision

| Gate | Status for this revision | Evidence/gap |
|---|---|---|
| G0 baseline | PASS offline regression only | 265/265 XCTest passed after the maintainer made the splice expiry test deterministic; branch protection observed as protected, exact rules unreadable with available permission |
| G1 GPX core | PASS offline regression only | Included in 265/265 merged package XCTest run; no private GPX used |
| G2 drive core | PASS offline regression only | Included in 265/265 merged package XCTest run; synthetic fixture only |
| G3 runtime core | PASS offline regression only | Included in 265/265 merged package XCTest run; fake/preview transport only |
| G4 integrated preview | PARTIAL | Unsigned Debug/Release builds pass; integrated UI suite passes 10/10 on a temporary simulator; hosted platform target is not present yet and remains C coordination |
| G5 real set/hold/clear | BLOCKED | no approved native transport, no physical iPhone, no Apple team/provisioning/signing evidence |
| G6 physical movement/background | BLOCKED | depends on G5 plus authorized physical scenarios |
| G7 live traffic | BLOCKED | no provider terms/permission, credential, budget or regional validation |
| G8 public release | BLOCKED | no owner-approved channel/scope/artifact/license/privacy/assets; no signed candidate; no physical/provider evidence |

## External blockers and required owner/maintainer inputs

1. **Physical signing/install validation: BLOCKED.** Local inspection found only simulated devices through `devicectl` and zero codesigning identities in the current keychain. No physical authorized iPhone, Apple team, provisioning profile or account credential is available to this worker/CI.
2. **Hosted platform tests: BLOCKED on C.** `AppPlatformTests/**` and scheme wiring are not present in the accepted base. D cannot implement C-owned app/hosted tests. Once landed, D must run them on the exact candidate and record nonzero counts.
3. **Distribution channel: BLOCKED on owner.** No development/ad-hoc/TestFlight/App Store/preview-only product decision or reviewer is recorded.
4. **Repository/binary license and contributor policy: BLOCKED on owner.** Inventory documents the missing decision; no license was selected by this worker.
5. **Product assets/support/privacy disclosures: BLOCKED on owner.** Product icon/screenshots, accurate public description, support/privacy URLs, data disclosures, review notes and age-rating answers cannot be fabricated.
6. **Native transport and entitlements: BLOCKED on A/maintainer/owner.** No approved transport, dependency, entitlement or physical evidence exists.
7. **Live routing/provider rights: BLOCKED on B/owner.** No approved provider terms, restricted credential, budget or regional validation exists.
8. **XcodeGen reproducibility limitation: PARTIAL.** Version is recorded (2.49.0 locally and in CI logs), but Homebrew CI installation is not hash-pinned. Exact reproduction requires installing the recorded version manually.

## CI evidence

Validated implementation commit CI evidence:

| Check/workflow evidence | Result | Exact facts |
|---|---|---|
| Pull-request workflow run | SUCCESS | [run 47292655534](https://github.com/skytuhua-org/locationlab/actions/runs/47292655534), validated implementation commit `c1b28e3e21446a587bfe01e25edeb923c3695ffa` |
| Required `package-tests` job | SUCCESS | [job 144905430758](https://github.com/skytuhua-org/locationlab/actions/runs/47292655534/job/144905430758); `RELEASE_SCRIPT_VALIDATION_OK`; `XCTEST_COUNT_OK label=Swift package XCTest executed=265 failures=0` |
| Required `ios-build` job | SUCCESS | [job 144905431341](https://github.com/skytuhua-org/locationlab/actions/runs/47292655534/job/144905431341); `RELEASE_SCRIPT_VALIDATION_OK`; unsigned Debug and Release builds succeeded; four artifact inspections ended `ARTIFACT_INSPECT_OK` with `device_family=1`; UI tests `XCTEST_COUNT_OK label=integrated simulator UI XCTest executed=10 failures=0` |
| CI toolchain recorded by job | RECORDED | macOS 15.8.2 build 24H232; Xcode 16.4 build 16F6; Swift 6.1.2; XcodeGen 2.49.0; dedicated CI simulator iPhone 17/iOS 26.2 |
| Earlier pre-repair pull-request run | SUCCESS but superseded | [run 47288064746](https://github.com/skytuhua-org/locationlab/actions/runs/47288064746), head `3e3925bbdeba0ee208163a45a3b5bcd879ef4a89`; it validated pre-repair content merged with then-current main and was superseded by maintainer fixes plus the `c1b28e3e21446a587bfe01e25edeb923c3695ffa` run above |
| Intermediate evidence-only head runs | CANCELLED by branch concurrency | heads `d88610981082756241b9dcfb59e73ae03afea696` runs [47291638702](https://github.com/skytuhua-org/locationlab/actions/runs/47291638702) and [47291633457](https://github.com/skytuhua-org/locationlab/actions/runs/47291633457) were cancelled when the maintainer pushed newer head `c1b28e3e21446a587bfe01e25edeb923c3695ffa`; no failure was observed |

This evidence-file update is documentation-only and therefore creates a newer PR head than the validated implementation commit. Required check names `package-tests` and `ios-build` are preserved. CI still uses no secrets, signing materials, hardware, provider credentials or upload permission.

## Release decision

No tag, archive upload, IPA, TestFlight upload or App Store submission is authorized or performed. This revision is a release-engineering readiness improvement, not a release certificate. G8 remains BLOCKED.
