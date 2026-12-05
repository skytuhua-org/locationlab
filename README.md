# LocationLab

Native Swift iPhone location-simulation research and development for authorized testing on devices you own or administer.

**Current milestone: integrated preview with owner-approved Apple Maps routing and initial host-controlled physical validation.** The GPX importer, recorded/generated timeline compiler, driving compiler, monotonic session runtime, SwiftUI application, host-controlled device transport helper and independent observer are merged. The application runs the actual shared Swift modules through a preview backend by default; when explicitly configured, the token-authenticated Mac host relay can control an authorized paired iPhone through the host helper. Initial hold, short GPX movement and short Apple-MapKit-routed drive validation succeeded on one physical device, but this is not yet broad device/release support. Drive geometry uses Apple Maps directions where available; automated tests use deterministic synthetic routing, and no live-traffic claim is approved.

[![CI](https://github.com/skytuhua-org/locationlab/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/skytuhua-org/locationlab/actions/workflows/ci.yml)

## Start here

| Document | Purpose |
|---|---|
| [Release readiness](docs/RELEASE-READINESS.md) | Current gate status, launch scope and owner decisions |
| [iOS installation and signing](docs/IOS-INSTALLATION.md) | Build and run the preview on a Mac or authorized iPhone; distribution prerequisites |
| [Launch workstreams](docs/launch/README.md) | Four parallel assignments, branch boundaries, integration order |
| [Agent operating contract](AGENTS.md) | Rules for all implementation workers |
| [Shared contracts](docs/CONTRACTS.md) | Swift interfaces, invariants and validation |
| [Maintainer integration evidence](docs/evidence/integrated-preview.md) | Merged implementation PRs and verified CI |
| [Changelog](CHANGELOG.md) | Changes and remaining limitations |

## Current capabilities

- **Hold:** select a coordinate and run a preview session.
- **GPX:** local file import, strict recorded timing or explicitly selected geometry-dependent dynamic generated speed with synthetic red-light-style stops, segment-boundary confirmation, pause/resume and clear.
- **Drive:** street-following Apple Maps route geometry where available plus constrained motion/timeline generation; traffic remains modeled/not live. Refresh orchestration and suffix validation exist but live-traffic activation is blocked.
- **Device:** bounded transport contracts, a persistent host-controlled helper, token-authenticated iPhone-to-Mac relay client/server path and independent observer are implemented. Initial controlled physical hold/GPX/drive validation succeeded on one authorized iPhone, with an independent user-visible confirmation for hold; full observer metrics, lifecycle recovery, signing and distribution remain external blockers.

Main-branch CI runs the Swift package tests, unsigned Debug/Release simulator builds, reusable test-product build, hosted platform tests and sharded simulator UI tests. Exact release-candidate evidence must be recorded for the immutable candidate SHA rather than inferred from this overview. Green CI is not a physical-device or release certification.

## Build locally

Requires macOS, Swift 6, a compatible Xcode installation and the pinned XcodeGen generator installed by `Scripts/install-xcodegen.sh`.

```sh
git clone https://github.com/skytuhua-org/locationlab.git
cd locationlab
Scripts/test.sh
Scripts/install-xcodegen.sh
Scripts/generate-xcode.sh
open LocationLab.xcodeproj
Scripts/build-ios.sh
BUILD_CONFIGURATION=Release Scripts/build-ios.sh
# On a dedicated simulator or CI machine:
Scripts/test-ios-ci.sh
```

The Xcode project is generated and intentionally not committed. The iOS 17.0 deployment target is a compile floor, not a physical compatibility claim. Use Xcode 26+ for the current App Store Connect SDK requirements; select a toolchain that supports the device's exact OS. See [installation](docs/IOS-INSTALLATION.md) for signing and Developer Mode.

## Launch status

Initial implementation workstreams are merged. Remaining release risk is concentrated in physical hardware validation, signing/distribution approval, and any optional live-traffic scope. Use [release readiness](docs/RELEASE-READINESS.md) as the current gate source rather than the historical workstream table.

## Safety and distribution

Use only authorized devices and approved provider content. Do not defeat integrity checks, misrepresent software-generated locations as physical presence, or publish private traces, credentials or pairing data. No real-device compatibility or live-traffic claim is approved. The first intended physical milestone is a development-signed validation build, not a public App Store release. See [device matrix](docs/device-matrix.md), [provider policy review](docs/provider-policy-review.md), [security](SECURITY.md) and [license inventory](docs/third-party-notices.md).

The public GitHub repository is already established. Do not rerun the historical publication script. Public visibility is not an open-source license; repository licensing and binary distribution remain owner decisions.
