# Dependency and license inventory

Status date: December 4, 2026 UTC. This inventory is for the integrated offline preview and Launch D validation tooling. It is not owner approval to distribute and does not select a repository license.

## Runtime/application dependencies

| Dependency | Current use | Version/pin evidence | License/notice status |
|---|---|---|---|
| Apple Swift toolchain and iOS SDK | Required platform/toolchain for all app targets | Recorded per candidate by `Scripts/toolchain-report.sh`; local Launch D validation used Apple Swift 6.3.3 and iPhoneSimulator SDK 26.5 | Apple platform/toolchain terms; no separate bundled source |
| Apple frameworks (SwiftUI, Core Location, Foundation, XCTest) | System frameworks used by app/observer/tests | Exact SDK in candidate toolchain report | Apple platform terms; no bundled copy |
| Remote SwiftPM packages | None | `Package.swift` has no remote package dependency | None required |
| Third-party app source, binary frameworks or native device library | None integrated | Verified in integrated preview baseline and unchanged by Launch D | None required |
| Provider SDK/content | None active | Synthetic fixtures only; live provider activation remains blocked | No redistribution or data right granted |

`DeviceServiceBackend` exists but has no integrated native `DeveloperTransport`. Launch A inspected jkcoxson/idevice at exact revision 49e95846aede47a819177fcd51fcfbf92f1087a1 as a candidate: it is MIT-licensed, exposes a DVT latitude/longitude set/clear client, and has no ready-made XCFramework in the source tree. That inspection is not an approved or validated dependency pin; transitive dependencies/notices, reproducible binary provenance, entitlement requirements, cancellation semantics and physical behavior remain unresolved. Anole and StikDebug remain research references; no GPL/AGPL source has been imported. D must re-run this inventory on any candidate containing those changes.

Provider adapters are not a grant of provider data rights. See [provider policy review](provider-policy-review.md).

## Build and CI tooling

| Tool | Current use | Pin/reproducibility status |
|---|---|---|
| XcodeGen | Generates `LocationLab.xcodeproj` from `project.yml` | Project requires 2.42+; local Launch D validation used 2.49.0. CI installs with Homebrew and records the actual version in the toolchain step. Homebrew installation is not hash-pinned, so exact reproduction requires manually installing the recorded version. |
| GitHub Actions `actions/checkout@v4` | CI source checkout | Major-version workflow reference, not an application dependency; exact runner/toolchain facts are in CI logs. |
| GitHub `macos-15` runner image | CI macOS/Xcode host | Image is provider-managed; exact Xcode/SDK/Swift facts are printed by `Scripts/toolchain-report.sh` for each run. |
| Python 3 standard library | Release-helper scripts and log validation | Uses the macOS/Xcode-provided Python 3 runtime; no third-party Python package installed or bundled. |

No signing certificate, private key, provisioning profile, Apple account credential, provider token or native binary is stored in the repository.

## Repository and binary license

Repository license: **owner decision required**. Public visibility does not authorize an assistant or contributors to select the author's license. Before inviting outside contributions or distributing a binary, the owner must establish the applicable source license, contributor terms, binary notices and third-party rights. Do not claim LocationLab itself is MIT-licensed merely because a proposed dependency is MIT.

Before distribution approval, update this document with exact dependency versions/pins, license texts/notice requirements, source provenance, privacy manifests and transitive dependency inventory for the immutable candidate SHA.
