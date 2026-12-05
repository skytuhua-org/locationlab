# Build, install and distribute on iOS

## 1. Build the current preview

Use a Mac with Swift 6, Xcode compatible with your installed iOS SDK and Xcode command-line tools. On first use open Xcode and finish its installation prompts; choose the correct toolchain with Xcode settings or the normal macOS developer-tool selector. Install the pinned project generator with `Scripts/install-xcodegen.sh`; a system XcodeGen is accepted only when `XCODEGEN_ALLOW_SYSTEM=1` is set for non-release local experimentation.

```sh
git clone https://github.com/skytuhua-org/locationlab.git
cd locationlab
git switch main
git pull --ff-only
git rev-parse HEAD
xcodebuild -version
xcodebuild -showsdks
swift --version
xcodegen version
Scripts/test.sh
Scripts/generate-xcode.sh
open LocationLab.xcodeproj
```

Choose LocationLab and an installed iPhone simulator, then Run in Xcode. Repeat using the LocationObserver scheme if testing observer UI. Use only synthetic fixtures. In preview, selecting Hold, GPX or Drive changes the planned preview state, not iOS location.

Command-line checks:

```sh
Scripts/build-ios.sh
BUILD_CONFIGURATION=Release Scripts/build-ios.sh
# Automatically select an available iPhone simulator on a dedicated test Mac:
Scripts/test-ios-ci.sh
# Or explicitly choose the simulator:
xcrun simctl list devices available
SIMULATOR_ID=<simulator-UUID> Scripts/test-ios.sh
```

All automated builds are unsigned simulator builds; they are not an IPA or an App Store archive. The generated project and local signing changes are ignored by Git. Do not run the old publish script on this repository.

For release evidence, first record the exact toolchain and validate the release helpers:

```sh
Scripts/install-xcodegen.sh
Scripts/validate-release-scripts.sh
Scripts/toolchain-report.sh
```

`Scripts/test.sh` and `Scripts/test-ios.sh` fail if their logs do not prove a nonzero XCTest count. `Scripts/test-ios-ci.sh` creates a temporary dedicated iPhone simulator unless the operator explicitly supplies `SIMULATOR_ID`. Build products use `.build/xcode` by default so the generated app bundles can be inspected consistently:

```sh
python3 Scripts/inspect_ios_artifact.py \
  .build/xcode/Build/Products/Release-iphonesimulator/LocationLab.app \
  --project-file project.yml --target LocationLab --forbid-debug-hooks
python3 Scripts/inspect_ios_artifact.py \
  .build/xcode/Build/Products/Release-iphonesimulator/LocationObserver.app \
  --project-file project.yml --target LocationObserver --forbid-debug-hooks
```

The inspection reports bundle identifiers, version/build, deployment target, platforms, device family, architectures, signing state, entitlement output, privacy manifests and, when requested for Release, UI-test/debug activation markers. It does not certify signing, physical-device behavior or distribution eligibility. See [release engineering](RELEASE-ENGINEERING.md) before any signed archive or distribution decision.

## 2. Install a development-signed preview

This validates ordinary installation, not real simulation.

1. Open Xcode > Settings > Accounts and sign in with your own Apple account/team. Confirm the team can provision the intended physical device and bundle identifiers.
2. Connect an authorized iPhone to the Mac using Xcode's normal device-management workflow. Accept trust/pairing prompts only on that device.
3. In the generated project, inspect Signing & Capabilities for LocationLab and LocationObserver. Choose your development team and automatic signing as appropriate. Default bundle identifiers are `org.skytuhua.locationlab` and `org.skytuhua.locationlab.observer`. If not available to your team, use a locally assigned identifier in the untracked project; do not change the shared IDs or commit account-specific signing settings without maintainer approval.
4. Enable Developer Mode using the official [Apple procedure](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device) when requested; the device owner must approve the security change and restart. Do not bypass prompts or use another person's credentials.
5. Select the physical iPhone as the run destination and run each target. The observer requests location permission only when needed by its documented workflow.
6. Record exact app commit, device model, OS version/build and Xcode version; keep serial numbers, UDID and signing artifacts private. Confirm that preview labels are accurate, the app is usable and no real-device write is attempted.

The current release composition uses PreviewBackend. Successful installation does not establish system-wide location control. A real device validation build requires the approved transport in [Launch A](launch/01-device-validation.md) and the gated app composition in [Launch C](launch/03-app-integration.md).


### Host-controlled relay validation

After the iPhone is paired/trusted and the host helper is built, the Mac can expose the already-reviewed device-control session to the iOS app through a token-authenticated local relay:

```sh
Scripts/build-location-helper.sh
swift build -c release --product locationlab-host

.build/release/locationlab-host serve usb   tools/location-helper/target/release/locationlab-location-helper

# Or, after successful remote pairing:
.build/release/locationlab-host serve rp   tools/location-helper/target/release/locationlab-location-helper   <device-ip> <pairing-file>
```

The command prints a port, candidate Mac IPv4 addresses and a one-time operator token. Keep the process running. In LocationLab on the iPhone, open Status & Diagnostics > Mac Host Relay, enter those values and connect. The app stores the settings locally and automatically reconnects once after later launches. Use a trusted network such as the iPhone hotspot. Relay messages are AES-GCM authenticated using the token, but the token still grants control of the host session while the process is running; do not share it or commit it.

For automatic host startup after login, install a per-user launch agent instead:

```sh
Scripts/install-host-relay-agent.sh [port]
```

The installer keeps the relay alive with launchd, stores a locally generated token in the user's private Application Support directory, prints the port/token for the one-time app connection, and writes operational logs to the same local directory. The token and launch agent are host-local secrets/configuration; never commit them.

This path is only a control channel. It does not bypass cable/pairing/Developer Mode/signing prerequisites and does not itself prove that the physical iPhone observed the requested location. Stop and clear before closing or uninstalling the host relay. Physical validation still requires the independent observations described below.

## 3. Validate on a physical iPhone

Follow [device matrix](device-matrix.md) and [physical test report](evidence/device-report-template.md). Record independently observed coordinates, timestamps, accuracy and source information locally; only publish redacted statistics. Begin with hold/clear and known synthetic locations. Do not run movement or leave a session active until clear/recovery is established. A service receipt alone is not proof of observed location. Stop on uncertainty, explain state accurately and follow a validated recovery procedure.

### Host-controlled validation commands

After initial Apple pairing/trust and Developer Mode are established, build the host-side validation executable and native helper on the controlling Mac:

```sh
Scripts/build-location-helper.sh
swift build -c release --product locationlab-host
```

Use only synthetic coordinates and an authorized device. Examples:

```sh
# Hold a synthetic coordinate for 60 seconds over USB, then clear it.
.build/release/locationlab-host hold usb   tools/location-helper/target/release/locationlab-location-helper   37.000000 -122.000000 60

# Replay a synthetic GPX with generated dynamic speed over USB, then clear it.
.build/release/locationlab-host gpx usb   tools/location-helper/target/release/locationlab-location-helper   Fixtures/GPX/timed-dwell.gpx 15 1

# Validate a short Apple-Maps-routed drive over USB, then clear it.
.build/release/locationlab-host drive usb   tools/location-helper/target/release/locationlab-location-helper   36.974100 -122.030800 36.963800 -122.021000
```

Replace the USB mode with the documented remote-pairing arguments only after explicit pairing succeeds. These commands are development validation tools, not the iOS app runtime and not evidence by themselves that physical location was independently observed. They fail unless the session reaches the intended completed state and clear is service-acknowledged.

## 4. Signed candidate and distribution

Choose the distribution channel first. A development-signed test installation is not a public release. The first release candidate must have an explicitly approved feature scope and all matching readiness gates passed.

For an eligible distribution build:
- Confirm the Apple team, registered identifiers, supported entitlements and distribution profile in Xcode. Do not put certificates, private keys, profiles, team credentials or App Store Connect keys into Git.
- Confirm the current required Xcode/SDK and deployment-target rules on [Apple's requirements page](https://developer.apple.com/support/upcoming-requirements/). The checked minimum on December 3, 2026 is Xcode 26/iOS 26 SDK for App Store Connect submissions. The project deployment target is iOS 17.0 as a compilation floor.
- Build from an exact approved clean commit; generate the project, check the intended Release configuration, marketing version and unique build number, and use Xcode's Product > Archive for the intended app target and distribution destination. Review the Organizer validation results, signing identity, entitlements and archived bundle. Export only for the approved method. The independent observer is a development validation tool, not automatically a second public app.
- For TestFlight/App Store only if eligible: create the app record in App Store Connect, prepare app icon/screenshots, accurate metadata, support and privacy URLs, data disclosures, review notes, and applicable privacy manifests. Validate the archive and install the exact candidate. TestFlight is not a way around review or platform rules.
- Do not upload, distribute, tag or publish an IPA until owner approval and [G8 sign-off](RELEASE-READINESS.md).

### Local development IPA helper

After the operator adds their own Apple account in Xcode and knows the 10-character team identifier, a local development archive/IPA can be produced without writing account-specific values into the repository:

```sh
DEVELOPMENT_TEAM=ABCDE12345 Scripts/archive-development-ipa.sh LocationLab
```

The helper performs a physical-device Release archive, exports a development IPA under `.build/ipa-development-LocationLab`, and runs the repository artifact inspection. It refuses to overwrite existing output paths. `ARCHIVE_PATH` and `EXPORT_PATH` may be set to alternate local paths. The script does not bypass Apple signing, register a device by itself, install the IPA, validate physical behavior or make the artifact suitable for public distribution. A development IPA can install only on devices registered to the selected team and must be installed through Apple-authorized tooling. Keep `.xcarchive`, `.ipa`, provisioning profiles, certificates and keys out of Git.

No signed archive, provisioning setup or upload has been completed by the integrated preview milestone. Automated CI has no signing secrets and never submits apps.
