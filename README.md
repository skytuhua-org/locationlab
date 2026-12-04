# LocationLab

Native Swift iPhone location-simulation research and development for authorized testing on devices you own or administer.

**Current milestone: integrated offline preview.** The GPX importer, recorded/generated timeline compiler, driving compiler, monotonic session runtime, SwiftUI application and independent observer are merged. The application runs the actual shared Swift modules through a preview backend. It does not currently change a physical iPhone's system location. The route shown by the preview is synthetic, not live road routing or traffic.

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
- **GPX:** local file import, strict recorded timing or explicitly selected generated speed, segment-boundary confirmation, pause/resume and clear.
- **Drive:** route normalization and constrained motion/timeline generation with synthetic inputs; refresh orchestration and suffix validation exist but live provider activation is blocked.
- **Device:** bounded transport adapter, health/recovery contracts and independent observer are implemented. No validated native transport or supported physical-device combination is established.

## Preview and recovery instructions

Opening the app never requests location permission, uses a live road/traffic provider, or changes device location. Start each preview explicitly from Hold, Drive, or GPX. A service acknowledgement means only that the service accepted a planned operation; it is not independent physical-location evidence.

If the app displays **Previous device session unresolved**, use **Restore Actual Location** to run the explicit clear path. Preview activity cannot clear that warning. The app persists only a local Boolean recovery marker for this state; it does not persist coordinates, GPX contents, provider data, pairing credentials, or session identifiers, and the marker file is excluded from backup on Apple platforms.

Package tests and unsigned simulator builds passed on the integrated main baseline `74f6faf0b75e915f1677446e55aa57e34b0ee833`: [CI run 47276972374](https://github.com/skytuhua-org/locationlab/actions/runs/47276972374), 259 XCTest cases, zero failures. This is not a physical-device, integrated UI-test or release certification.

## Build locally

Requires macOS, Swift 6, a compatible Xcode installation and XcodeGen 2.42+.

```sh
git clone https://github.com/skytuhua-org/locationlab.git
cd locationlab
Scripts/test.sh
brew install xcodegen
Scripts/generate-xcode.sh
open LocationLab.xcodeproj
Scripts/build-ios.sh
BUILD_CONFIGURATION=Release Scripts/build-ios.sh
# On a dedicated simulator or CI machine:
Scripts/test-ios-ci.sh
```

The Xcode project is generated and intentionally not committed. The iOS 17.0 deployment target is a compile floor, not a physical compatibility claim. Use Xcode 26+ for the current App Store Connect SDK requirements; select a toolchain that supports the device's exact OS. See [installation](docs/IOS-INSTALLATION.md) for signing and Developer Mode.

## Launch backlog

| Workstream | Issue | Plan |
|---|---|---|
| A. Authorized device transport and physical validation | [#10](https://github.com/skytuhua-org/locationlab/issues/10) | [Device validation](docs/launch/01-device-validation.md) |
| B. Real road routing and provider approval | [#11](https://github.com/skytuhua-org/locationlab/issues/11) | [Routing](docs/launch/02-routing.md) |
| C. Production app integration and hardening | [#12](https://github.com/skytuhua-org/locationlab/issues/12) | [App integration](docs/launch/03-app-integration.md) |
| D. Signing, QA and release engineering | [#13](https://github.com/skytuhua-org/locationlab/issues/13) | [Release engineering](docs/launch/04-release-engineering.md) |

Four implementation workers maximum. The original [parallel plan](docs/PARALLEL-IMPLEMENTATION.md) and [plan audit](docs/PLAN-REVIEW.md) are historical records of the merged phase. Do not start a new implementation from the original bootstrap branches. Use the current launch plan.

## Safety and distribution

Use only authorized devices and approved provider content. Do not defeat integrity checks, misrepresent software-generated locations as physical presence, or publish private traces, credentials or pairing data. No real-device compatibility or live-traffic claim is approved. The first intended physical milestone is a development-signed validation build, not a public App Store release. See [device matrix](docs/device-matrix.md), [provider policy review](docs/provider-policy-review.md), [security](SECURITY.md) and [license inventory](docs/third-party-notices.md).

The public GitHub repository is already established. Do not rerun the historical publication script. Public visibility is not an open-source license; repository licensing and binary distribution remain owner decisions.
