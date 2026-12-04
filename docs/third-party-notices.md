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

`DeviceServiceBackend` remains absent from production device-mode composition; the iOS app has no embedded native device library. Launch A now includes a development-only host validation helper in `tools/location-helper`, outside the iOS app binary. That helper directly uses jkcoxson/idevice at exact revision `49e95846aede47a819177fcd51fcfbf92f1087a1` (crate version 0.1.68, MIT), plus `plist`, `tokio`, `mdns-sd` and `sha2` (MIT or MIT/Apache-2.0-licensed direct dependencies), with immutable `Cargo.lock` and `rust-toolchain.toml` pins. Cargo metadata for the locked helper graph contains 232 packages; recorded license expressions are permissive or multi-license permissive alternatives, with the only LGPL mention being the permissive alternative expression `MIT OR Apache-2.0 OR LGPL-2.1-or-later` on two `r-efi` versions. This mechanical metadata review is not legal approval or distribution approval. The helper is not validated against hardware, is not an app runtime dependency, and must not be distributed as evidence of device support. Anole and StikDebug remain research references; no GPL/AGPL source has been imported. Before any binary distribution or production activation, D must rerun complete transitive license/notice, provenance, privacy and entitlement review on the immutable candidate.

Provider adapters are not a grant of provider data rights. See [provider policy review](provider-policy-review.md).

## Build and CI tooling

| Tool | Current use | Pin/reproducibility status |
|---|---|---|
| XcodeGen | Generates `LocationLab.xcodeproj` from `project.yml` | MIT license. Project generation uses the pinned upstream 2.49.0 zip installed by `Scripts/install-xcodegen.sh`; SHA-256 `ae5598b33a19ad1e23e775d6648f97375c3529c970905f489358a21055b65e53`. Its SwiftPM transitive dependencies are compiled into the upstream executable and are not runtime dependencies of LocationLab; the upstream license is retained inside the pinned archive installation. |
| GitHub Actions `actions/checkout@v4` | CI source checkout | Major-version workflow reference, not an application dependency; exact runner/toolchain facts are in CI logs. |
| GitHub `macos-15` runner image | CI macOS/Xcode host | Image is provider-managed; exact Xcode/SDK/Swift facts are printed by `Scripts/toolchain-report.sh` for each run. |
| Python 3 standard library | Release-helper scripts and log validation | Uses the macOS/Xcode-provided Python 3 runtime; no third-party Python package installed or bundled. |
| Rust toolchain and Cargo crates | Development-only physical validation host helper | `tools/location-helper/rust-toolchain.toml` pins Rust 1.100.1; `tools/location-helper/Cargo.toml` pins idevice by exact git revision and `Cargo.lock` pins the transitive graph. Helper binary artifacts are local build outputs and are not committed or distributed. |

### Pinned XcodeGen upstream package inventory

XcodeGen is a build-time generator only; these packages are not LocationLab application runtime dependencies and are not embedded in the iOS app. Versions below are from upstream XcodeGen 2.49.0 `Package.resolved` at the pinned release. Spectre is upstream-test-only and ArtifactBundleGen is upstream release-packaging tooling, not a dependency of the `xcodegen` executable target; the remaining direct/transitive packages may be linked into the build tool.

| Package | Version | License | Role |
|---|---|---|---|
| AEXML | 4.7.4 | MIT | transitive XML dependency |
| ArtifactBundleGen | 0.0.8 | MIT | upstream release-packaging tool only |
| JSONUtilities | 4.3.0 | MIT | project-spec parsing support |
| PathKit | 1.0.1 | BSD-2-Clause | path handling |
| Rainbow | 4.0.1 | MIT | terminal formatting |
| Spectre | 0.10.1 | BSD-2-Clause | upstream tests only |
| SwiftCLI | 6.0.3 | MIT | command-line interface |
| Version | 2.0.0 | Apache-2.0 | semantic-version handling |
| xcode-project-format | 0.1.0 | Apache-2.0 | transitive Xcode project format support |
| XcodeProj | 9.17.8 | MIT | Xcode project model/writer |
| Yams | 5.0.1 | MIT | YAML parsing |

No signing certificate, private key, provisioning profile, Apple account credential, provider token or native binary is stored in the repository.

## Repository and binary license

Repository license: **owner decision required**. Public visibility does not authorize an assistant or contributors to select the author's license. Before inviting outside contributions or distributing a binary, the owner must establish the applicable source license, contributor terms, binary notices and third-party rights. Do not claim LocationLab itself is MIT-licensed merely because a proposed dependency is MIT.

Before distribution approval, update this document with exact dependency versions/pins, license texts/notice requirements, source provenance, privacy manifests and transitive dependency inventory for the immutable candidate SHA.
