# Release engineering runbook

This runbook supports Launch D ([#13](https://github.com/skytuhua-org/locationlab/issues/13)). It does not authorize publication. The owner and maintainer must approve the exact immutable commit, signed artifact, feature scope and channel before any tag, upload, IPA distribution or App Store submission.

## 1. Candidate identity and versioning

A release candidate is an exact clean Git commit plus the artifact produced from it. Never treat a simulator build, a development-signed installation or a green CI check as a public release artifact.

- Marketing version for the initial development baseline: `0.1.0`.
- Initial build number: `1`.
- Before any uploaded or externally distributed candidate, increment `CURRENT_PROJECT_VERSION` to a unique integer that has never been used for that app record/channel. Do not overwrite or reuse an uploaded build number.
- Change shared `project.yml` version/signing settings only through maintainer review. Record the exact proposed diff, affected targets and validation before the maintainer lands it.
- Record `git rev-parse HEAD`, `git status --short`, toolchain report, artifact path, SHA-256 of any exported archive/IPA, version/build, bundle identifiers, signing method and reviewer in release evidence.
- Do not create a release tag from version settings alone. Tags are maintainer actions after owner approval.

Repeatable local inspection:

```sh
Scripts/install-xcodegen.sh
Scripts/validate-release-scripts.sh
Scripts/toolchain-report.sh
Scripts/build-ios.sh
BUILD_CONFIGURATION=Release Scripts/build-ios.sh
python3 Scripts/inspect_ios_artifact.py \
  .build/xcode/Build/Products/Release-iphonesimulator/LocationLab.app \
  --project-file project.yml --target LocationLab --forbid-debug-hooks
python3 Scripts/inspect_ios_artifact.py \
  .build/xcode/Build/Products/Release-iphonesimulator/LocationObserver.app \
  --project-file project.yml --target LocationObserver --forbid-debug-hooks
```

For an approved signed archive or exported app, add `--require-distribution-signature`. For the iPhone-only release scope, add `--require-iphone-only`; maintainer PR #19 landed the required target-level device-family metadata. The unsigned simulator inspection is metadata/build evidence only, not signing or distribution evidence.

## 2. Automated validation gates

Every candidate must run, on the exact candidate commit:

```sh
Scripts/test.sh
Scripts/build-ios.sh
BUILD_CONFIGURATION=Release Scripts/build-ios.sh
Scripts/test-ios-ci.sh
```

Required properties:

- `Scripts/test.sh` fails unless the log contains a nonzero XCTest execution count.
- `Scripts/test-ios.sh` runs serialized UI tests (`-parallel-testing-enabled NO`) and fails unless the xcodebuild log contains a nonzero XCTest execution count.
- `Scripts/test-ios-ci.sh` creates a uniquely named temporary iPhone simulator when `SIMULATOR_ID` is not supplied, uses the newest available iOS runtime/device-type pair reported by `simctl`, and deletes only that simulator afterward. An operator-supplied `SIMULATOR_ID` is never deleted.
- Both app targets build unsigned for Debug and Release. The generated app bundles are inspected for bundle identifier uniqueness, version/build metadata, deployment target, supported platform, device family, architectures, signing state, entitlements output and privacy-manifest count. Release inspection additionally fails if UI-test/debug activation markers are present in the executable.
- Xcode project generation uses the exact pinned XcodeGen release installed by `Scripts/install-xcodegen.sh` (2.49.0, SHA-256 `ae5598b33a19ad1e23e775d6648f97375c3529c970905f489358a21055b65e53` for the upstream zip). An unpinned system generator is allowed only for explicitly opted-in non-release local experimentation.
- CI concurrency is keyed to the same repository/branch for push and pull-request events so duplicate macOS simulator runs cancel instead of wasting parallel runner time. Cancellation of a superseded duplicate is not a validation failure; the surviving required checks on the exact PR head are authoritative.
- CI must use synthetic data only. It has no signing secret, Apple account, provider credential, physical device, pairing record, live traffic token or upload permission.

Hosted platform tests are a Launch C deliverable and are now wired into the generated test scheme. D must run them with the UI tests on the simulator on the same candidate and record nonzero separate/aggregate test counts. D must not silently disable or quarantine failures to obtain a green run.

## 3. Development signing and authorized installation

The first physical milestone is a development-signed preview/validation installation through Xcode on an owner-authorized iPhone. Before that installation:

1. Owner/maintainer selects the development team and confirms registered bundle identifiers outside GitHub.
2. Xcode signs locally with automatic development signing where appropriate. Account identifiers, team credentials, certificates, keys, profiles, UDIDs and pairing records stay out of GitHub.
3. The exact commit is clean and regenerated; verify generated `Info.plist` files and target bundle identifiers.
4. Enable Developer Mode only through Apple's documented user-consented flow.
5. Install and launch LocationLab and LocationObserver separately. Record redacted model, OS version/build, Xcode version/build, signing mode, install/launch result and any entitlement or provisioning failure.
6. State explicitly that installation evidence is not G5/G6 physical location-control evidence.

No physical device, Apple team, provisioning profile or authorized hardware is available to CI. If any of those prerequisites is absent, the corresponding item remains BLOCKED or NOT RUN.

## 4. Distribution eligibility review

Apple requirements were rechecked on December 4, 2026 UTC for this runbook:

- [Apple upcoming requirements](https://developer.apple.com/support/upcoming-requirements/): since April 28, 2026, App Store Connect uploads must be built with Xcode 26 or later using an iOS 26 or later SDK. Since September 9, 2026, uploaded iOS/iPadOS apps must target iOS 13 or later. The project deployment target iOS 17.0 satisfies that minimum, but this does not establish device compatibility.
- [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/): 2.1 requires complete, device-tested, non-crashing functionality; 2.5.1 permits public APIs used for intended purposes; 2.5.4 restricts background services to intended purposes; 2.5.19 prohibits hidden or undocumented features; 5.1 covers privacy/data collection and location use; 5.2.2 requires permission for third-party services/content.
- [Privacy manifests](https://developer.apple.com/documentation/bundleresources/privacy-manifest-files.md) and [required-reason APIs](https://developer.apple.com/documentation/bundleresources/describing-use-of-required-reason-api.md): required-reason API use by app code or third-party SDKs must be declared in `PrivacyInfo.xcprivacy`; third-party SDK data collection and tracking domains must be reviewed.

Current eligibility conclusion: **no public distribution channel is approved or eligible for submission**. The product still lacks validated physical device behavior, an approved native transport, live-provider permission, owner-selected license/privacy/support assets and a signed distribution candidate. A developer-only or private-service implementation must not be submitted as if it were a public app. A preview-only product would be a separate owner product decision with accurate limited metadata.

Recheck Apple requirements again at actual submission time; this section is evidence of a point-in-time review, not permanent legal advice.

## 5. Dependencies, licenses and product assets

Before distribution approval, produce an inventory with exact versions/pins, licenses, notices, source provenance and transitive dependencies for:

- Swift toolchain, Xcode/SDK, XcodeGen, GitHub Actions runner images/actions and scripts used to produce the artifact.
- Every SwiftPM/native/binary dependency and any provider SDK/content. No GPL/AGPL or unreviewed native code may be added without maintainer/owner review.
- App icons, screenshots, product name, description, support URL, privacy URL, data-handling disclosures, review notes, age-rating answers and license/contributor terms.

Do not invent owner assets or select the repository license. Do not publish personal locations, private GPX, raw provider responses or credentials in screenshots/evidence. The observer is a development validation tool and is not automatically a second public app.

## 6. Archive, export and validation procedure after eligibility

Only after the owner/maintainer approve channel, exact scope, signing and feature gates:

1. Start from a clean checkout of the immutable commit; record SHA and toolchain report.
2. Generate the Xcode project; inspect signing, team, bundle IDs, version/build, capabilities and entitlements locally.
3. Build/test the exact commit with all automated gates above and any approved physical/provider evidence.
4. Use Xcode Product > Archive for the intended app and destination, or an equivalently reviewed documented `xcodebuild archive` command. Do not use automatic upload.
5. Inspect the archive/export with the artifact script, Xcode Organizer, `codesign` and `lipo`; verify entitlements, architectures, privacy manifests, bundle metadata and absence of DEBUG-only validation hooks/unapproved capabilities.
6. Validate in Xcode Organizer. Export only for the approved method. Record checksums locally and redacted metadata in evidence.
7. Install the exact signed candidate on authorized hardware before any broader distribution when the channel permits it.
8. Owner explicitly approves the exact artifact, release notes, scope and channel in writing. Maintainer alone tags/uploads/submits through authorized tooling.

Do not attach unsigned simulator `.app` bundles or development-signed builds as a public IPA. Do not submit an app whose hidden validation composition or unsupported live/device features are present but concealed.

## 7. Release notes and rollback

Use [the release notes template](RELEASE-NOTES-TEMPLATE.md). Release notes must state the exact tested scope and excluded modes. Include known issues, supported hardware/OS evidence, installation/clear/recovery instructions, privacy/data notes and rollback impact. Do not imply that an installed iOS app can always be downgraded.

Rollback procedure:

1. Stop further distribution/rollout where the channel supports it.
2. Preserve the artifact, checksums, signing metadata and evidence needed for diagnosis; do not overwrite a released artifact.
3. Communicate the failure and validated user recovery/clear steps.
4. Revert or fix through a reviewed PR, rerun all candidate gates, use a new immutable commit and a new unique build number, then obtain fresh owner approval.

## 8. Shared-file coordination resolution

Initial unsigned simulator inspection showed generated app `UIDeviceFamily` values `[1, 2]` even though the project base setting was iPhone-only (`TARGETED_DEVICE_FAMILY: '1'`). Launch D did not edit shared `project.yml`; it proposed exact target-level additions for maintainer review. Maintainer PR [#19](https://github.com/skytuhua-org/locationlab/pull/19) landed the correction, and regenerated app bundles now report `UIDeviceFamily` `[1]` for both app targets.

Any future shared manifest, signing, entitlement, dependency or device-family change still requires the same maintainer-review process: exact proposed diff, reason, affected consumers/tests, maintainer landing and validation on the immutable candidate. Do not broaden the iPhone-only release scope to iPad unless the owner and maintainer explicitly approve that product change and its required validation.
