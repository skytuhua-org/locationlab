# Launch A device validation evidence

Status date: December 5, 2026 UTC. Issue: #10. This record covers the A1 feasibility review, offline adapter hardening, simulator development validation, observer evidence, host-controlled transport implementation, and the first controlled physical-device validation. Physical validation is limited to one authorized manually paired iPhone and does not establish broad device support, lifecycle behavior, app signing/distribution readiness, or observer-app Core Location metrics.

## A1 feasibility review

Candidate low-level library reviewed from public source: `jkcoxson/idevice` at revision `49e95846aede47a819177fcd51fcfbf92f1087a1`.

Facts verified by reading that exact source revision:

- License: MIT, copyright Jackson Coxson, in `LICENSE.txt`. The license text must be included if the library is distributed.
- Location service: `idevice/src/services/dvt/location_simulation.rs` opens `com.apple.instruments.server.services.LocationSimulation`, sends `simulateLocationWithLatitude:longitude:`, and implements `stopLocationSimulation`.
- The service client exposes latitude/longitude only. It does not expose speed, course, altitude, horizontal accuracy or vertical accuracy injection. LocationLab may model those values internally but must not claim they are written to Core Location fields.
- The upstream documentation states that a connection must be maintained to keep location simulated.
- The FFI layer exposes opaque handles and synchronous `run_sync` calls for `location_simulation_new`, `set`, `clear`, and `free`; it has no explicit per-call cancellation token or completion-generation API.
- Remote-server internals have close/closed-notification handling and abort the reader task when the client is dropped, but the exact cancellation behavior of an in-flight blocking FFI `set`/`clear` call is not established by this review.
- The source tree does not contain a ready-made `IDevice.xcframework`; its `justfile` creates one from Rust static libraries using Apple targets. Build provenance, reproducibility, exact Rust transitive dependencies, binary hashes and notice inventory are therefore not yet established.
- StikDebug at `63713ea2100660dc7066ee0e8d962858026f97aa` is an AGPL-licensed architectural reference for pairing-file handling and persistent location-service handles. No StikDebug source was copied. Its use of background audio/location modes is incompatible with LocationLab's no-hidden-background-workaround constraint and is not a design input.

## Interface and activation decision

Conditional interface choice: a narrow LocationLab-owned adapter around the pinned idevice FFI is the only currently plausible candidate, behind existing `DeveloperTransport`, with PreviewBackend retained as default and UnavailableBackend retained whenever pairing, consent, entitlement, signing or device evidence is absent.

Decision: **release activation remains limited.** One authorized physical device model and exact iOS build are now known, and controlled USB host validation has passed for narrow scenarios. The following exact prerequisites are still missing before ordinary release activation or broad support claims:

1. Signing method and development-signed app installation for that device.
2. Documented entitlement/network-extension requirement, if any, for the chosen tunnel transport.
3. Complete reproducible Rust/Xcode build provenance and notice inventory for distribution.
4. Observer-app timestamped Core Location metrics, post-clear recovery evidence and lifecycle/background validation.
5. User-supplied pairing material at runtime only; no credential or UDID in Git.

Until those prerequisites exist, no native transport may be enabled in ordinary Release, and no compatibility matrix row may be marked supported. Compilation alone is not activation evidence.

## Compile and ABI validation actually performed

In a disposable upstream checkout at the reviewed revision, using macOS 26.6 arm64, Xcode 26.6 (17F113), and rustc 1.99.0, the following feature set was checked and built without modifying upstream source:

```sh
cargo check -p idevice-ffi --target aarch64-apple-ios \
  --no-default-features --features 'dvt,location_simulation,rsd,remote_pairing,tunnel_tcp_stack,rustcrypto'
cargo check -p idevice-ffi --target aarch64-apple-ios-sim \
  --no-default-features --features 'dvt,location_simulation,rsd,remote_pairing,tunnel_tcp_stack,rustcrypto'
cargo build -p idevice-ffi --release --target aarch64-apple-ios \
  --no-default-features --features 'dvt,location_simulation,rsd,remote_pairing,tunnel_tcp_stack,rustcrypto'
cargo build -p idevice-ffi --release --target aarch64-apple-ios-sim \
  --no-default-features --features 'dvt,location_simulation,rsd,remote_pairing,tunnel_tcp_stack,rustcrypto'
```

Results: both `cargo check` commands passed. Both release builds passed and produced arm64 `libidevice_ffi.a` artifacts of approximately 81 MB before linker dead-stripping. Both release builds also emitted a local rustup warning that `rust-objcopy` could not load `libLLVM.dylib` while still exiting zero; a reproducible integration build must eliminate or explicitly account for that toolchain warning. No XCFramework, linked app, signed binary, device connection, pairing, service acknowledgement or physical observation was produced.

Cargo metadata for the reviewed feature set reported 227 reachable normal dependency packages including the root crate. Most licenses are MIT/Apache-2.0-compatible or otherwise permissive. Notable review items are the root `idevice-ffi` crate's missing license metadata despite the repository-level MIT license, one MPL-2.0 build-time-only `cbindgen` package in the full metadata graph, and `r-efi` license expressions that include an LGPL alternative alongside MIT/Apache options. This is a mechanical metadata review, not legal approval.

Additional source inspection after the first evidence commit found that the DVT location client reads one reply for set/clear but discards its contents. An integration must therefore validate reply semantics before reporting `serviceAcknowledged`; transport completion alone is not a genuine acknowledgement. The public FFI also blocks calling threads through `run_sync`/`run_sync_local` and has no per-operation cancellation or location-write deadline, so it cannot satisfy the LocationLab bounded-operation contract without a reviewed shim or upstream change.

## Offline adapter hardening in this continuation

No physical-device write was performed. The existing `DeviceServiceBackend` adapter was hardened so that closing the transport while prepare or a coordinate write is in flight quarantines that backend; the service-side effect of the interrupted operation is unknown, so reuse could otherwise hide a stale write. Synthetic tests cover close-during-prepare and close-during-write behavior. These tests validate adapter failure semantics only and are not native transport evidence.

## Simulator development transport added in this continuation

`SimctlDeveloperTransport` is a host-side development transport for Apple simulators only. It uses `/usr/bin/xcrun simctl` to verify a booted simulator, set a fixed latitude/longitude, and clear the simulated location. It does not run inside an iOS app process and cannot prove physical hardware behavior. It exists to exercise the real backend contracts and recovery semantics against Apple tooling while the physical iPhone transport remains blocked.

The process-backed runner applies a 2.5 second watchdog and terminates the child process when the calling task is cancelled. Synthetic tests cover booted/shutdown preparation, exact set/clear arguments, nonzero command failure, invalid device identifier rejection, and a live booted-simulator integration path. The live path is opt-in through `LIVE_SIMCTL_DEVICE_ID` and uses only a synthetic coordinate.

## Persistent physical-device host helper added in this continuation

The one-shot C operator probe is superseded and must not be used as a transport. Its reconnect-per-command shape conflicted with the upstream requirement that the location-simulation connection remain open.

`tools/location-helper` now contains a pinned Rust host helper using upstream `idevice` directly at revision `49e95846aede47a819177fcd51fcfbf92f1087a1`. The helper keeps the CoreDeviceProxy tunnel, RSD connection, remote-server client, and LocationSimulation channel open for the lifetime of one operator-controlled process. USB mode uses usbmuxd-provided pairing records and intentionally does not print a device identifier. It requires exactly one USB-connected authorized device and fails closed when zero or multiple USB devices are present; it never falls back to a network device. TCP mode remains available for an explicitly supplied network address and classic pairing file. Remote-pairing mode uses an operator-generated `RpPairingFile`, discovers the target device `_remotepairing` service port through Bonjour when visible, and falls back to the operator/default port 49152; the cable-free pairing subcommand can advertise this Mac as a pairable host for iOS/iPadOS 27+ device-initiated pairing. Pairing output is a credential, must remain local/private, and is never committed. It is built with `Scripts/build-location-helper.sh`; `Cargo.lock` and `rust-toolchain.toml` are committed for dependency/toolchain reproducibility. The helper does not embed pairing material, device identifiers, credentials or private traces.

Process protocol, one line in and one line out:

```text
locationlab-location-helper serve usb
locationlab-location-helper serve tcp <device-ip> <pairing-file>
locationlab-location-helper serve rp <device-ip> <rp-pairing-file> [port]
locationlab-location-helper pair <rp-pairing-output>
stdout: ready
stdin:  set <latitude> <longitude>
stdout: set-service-acknowledged | set-transport-complete | set-error transport-failed
stdin:  clear
stdout: clear-service-acknowledged | clear-transport-complete | clear-error transport-failed
stdin:  close
stdout: closed
```

The helper treats only an empty DVT method reply as `service-acknowledged`. A nonempty or uninterpreted reply is `transport-complete`, never acknowledgement. This is stricter than the reviewed upstream FFI, which reads but discards the reply. Because no physical device exists in this environment, the exact physical reply shape remains unvalidated and must be confirmed on authorized hardware before release activation. Compilation does not certify device compatibility; the remote-pairing discovery/port behavior, cable-free pairing flow, service reply shape and physical behavior are all unvalidated until authorized hardware is available.

`IdevicePersistentTransport` adapts this persistent process to `DeveloperTransport`. It never converts process completion or transport completion into service acknowledgement. Protocol errors, transport failures and I/O failures invalidate and close the persistent session instead of silently reusing a channel whose service-side state may be uncertain. `ProcessPersistentCommandSession` keeps stdin/stdout open across writes, rejects multiline commands, closes the child on cancellation of the backend operation, and terminates the helper if graceful close does not finish promptly. It must not block indefinitely in `Process.waitUntilExit`; close uses bounded termination/SIGKILL behavior instead. Synthetic process tests prove one process can serve prepare, multiple writes and clear, that USB and remote-pairing modes pass the correct helper arguments, and that repeated prepare/close cycles do not deadlock; they are not physical evidence.

The cable-free pairable-host command now reuses an existing remote-pairing file when present and writes a newly generated host identity before advertising. Its advertised mDNS identity key is derived from the persisted host signing key, so restarting the advertisement does not silently change host identity. The pairing file remains a private local credential and is never committed.

`locationlab-host` is a macOS-only operator validation executable product in the Swift package. It composes `SessionRunner`, `DeviceServiceBackend`, and `IdevicePersistentTransport` without changing release app activation. It supports `hold`, dynamic-GPX and short Apple-Maps-routed drive validation over USB or remote-pairing helper modes, requires bounded coordinates/durations/rates, waits for acknowledged writes, clears the service afterward, and exits nonzero unless clear is service-acknowledged. It is intended for authorized host-controlled validation only; it is not embedded in or distributed with the iOS app.

## Follow-up remote-pairing hardening

A maintainer audit found that remote-pairing service mode previously called upstream `connect` with a fixed `"000000"` PIN callback. That callback should never have been reachable for a valid already-paired host, but silently falling back to fixed-PIN re-pairing would violate the explicit user-consent boundary if the pairing file were invalid or stale. Service mode now calls `validate_pairing` directly and fails closed instead of re-pairing. The same audit hardened tunnel MTU adaptation against an invalid zero/small MTU instead of allowing arithmetic underflow. These changes compile and pass offline validation; they remain unvalidated against physical hardware.

## Independent observer simulator validation

Simulator-only validation (not physical evidence) was performed on a booted iPhone 17 simulator running iOS 26.5. `LocationObserver` was installed, permission was granted through the UI, fixed and moving `simctl` locations were injected, and receiver samples showed `simulated=true, accessory=false`. Initial validation exposed a stale failure-status defect: the UI kept showing a location-update failure after valid samples resumed. Focused regression of the correction passed: clear reproduced failure, reinjection cleared it, movement produced continuous samples (final observed count 62), Stop prevented further sample growth, and final Stop no longer displayed active-update status. The integrated branch now uses the mainline observer implementation that keeps update failure state separate from permission state and clears it when valid samples arrive or recording stops. Concrete simulator identifiers are redacted.

## Validation performed for this record

- Baseline `Scripts/test.sh` on accepted main `c58dae77e0aa08d87335b71542c982c43d4ba50b`: PASS, 301 tests, 0 failures.
- Red check before hardening: `swift test --filter DeviceServiceBackendTests` executed 13 tests with the two intended failures in `testCloseDuringPrepareQuarantinesChannel` and `testCloseDuringWriteQuarantinesChannel`.
- Green targeted check after hardening: `swift test --filter DeviceServiceBackendTests` PASS, 13 tests, 0 failures.
- Post-change `swift test --filter DeviceRuntimeTests`: PASS, 72 tests, 0 failures.
- Post-change `Scripts/test.sh`: PASS, 303 tests, 0 failures.
- Ten consecutive `swift test --filter DeviceServiceBackendTests` runs: PASS, 10/10 runs, 0 failures.
- Pre-simulator-transport unsigned Debug/Release simulator builds and 26 integrated simulator UI/hosted tests: PASS. Post-simulator-transport unsigned Debug/Release simulator builds: PASS, `BUILD SUCCEEDED`, artifact inspection passed.
- Simulator transport validation before the final main merge: XCTest reported 309 total cases with 1 intentionally skipped opt-in live test and 0 failures, so the validator counts 308 non-skipped executed cases. Maintainer reran the opt-in live test with `LIVE_SIMCTL_DEVICE_ID` set to a booted local simulator identifier; `testLiveBootedSimulatorWhenRequested` passed through `DeviceServiceBackend` set/clear/disconnect. The concrete simulator identifier is intentionally redacted from public evidence.
- Final post-merge validation on commit `3293709921e0e56d9201504c0b106368c5f90c45`: `Scripts/test.sh` PASS with validator-corrected count 317 non-skipped package tests, 0 failures; Debug/Release unsigned simulator builds PASS with artifact inspection.
- Persistent helper compile validation: `cargo check` and `Scripts/build-location-helper.sh` (`cargo build --release --locked` in `tools/location-helper`) pass locally at the pinned upstream revision using Rust/Cargo 1.100.1. Current local helper SHA-256 `570e9e6b22c496157a971fddf0f2ebbf08b3a667c49dad9709c898bc12ab468a`; the binary is not committed. Rust helper unit validation PASS, 3 tests, 0 failures for exactly-one-USB selection, network-only rejection and multiple-USB rejection; `cargo fmt --check` PASS. Swift protocol/process tests pass locally; exact counts are recorded in the PR.
- Session-invalidation correction validation: red `swift test --filter IdevicePersistentTransportTests` executed 7 tests with the two intended close-count failures; green rerun PASS, 7 tests, 0 failures. Final `Scripts/test.sh` PASS with validator-corrected count 332 non-skipped package tests, 0 failures after merging current main; Debug/Release unsigned simulator builds PASS with artifact inspection.
- Host-validation and cable-free continuation validation: `swift test` PASS, 333 reported package tests with 1 intentional skip and 0 failures (332 non-skipped executions); `ProcessPersistentCommandSessionTests` PASS, 4 tests including a 20-cycle close regression; `cargo test --locked` PASS, 3 tests; `Scripts/build-location-helper.sh` PASS; Debug unsigned simulator builds PASS with artifact inspection. The host validation executable was smoke-tested against a synthetic local helper for both hold and dynamic-GPX paths. A follow-up drive command composes the same owner-approved Apple MapKit routing provider and DrivingCompiler for host-controlled route validation; it is compile/package validated but has no physical or live-network evidence yet. These are process/protocol validations only, not physical evidence.
- Follow-up hardening validation on this continuation: `cargo test --locked` PASS, 3 tests, 0 failures; `cargo fmt --check` PASS; `Scripts/test.sh` PASS, 333 reported package tests with 1 intentional skip and 0 failures (332 non-skipped executions). These are compile/protocol regression checks only, not physical evidence.
- Physical validation on December 5, 2026 UTC, using candidate content `0e2417858d49e65514de8cc65e4b68e8f50d678c`: PASS for the narrow controlled host-transport scenarios below on one authorized manually paired iPhone 14 Pro running iOS 27.0.1 (24A446), with Developer Mode enabled and a wired USB connection. Host toolchain: macOS arm64, Xcode 26.6 (17F113), locally built `locationlab-host` and `locationlab-location-helper`. Commands used the documented USB mode with public synthetic test coordinates kept out of this record. Initial direct host validation preceded app signing; later relay validation used personal-team development-signed Debug builds of LocationLab and LocationObserver installed through Xcode/devicectl.
  - Short hold: PASS. Output: `hold-validation outcome=serviceAcknowledged acknowledged-sequence=0`. A separate longer hold also reached the active state; while it was active, the operator independently opened Apple Maps on the iPhone and confirmed that the user-visible blue location indicator matched the held public test coordinate rather than the operator's real position. A follow-up bounded hold/clear command completed with `serviceAcknowledged`.
  - Short dynamic GPX movement: PASS at service level. Output: `gpx-validation outcome=serviceAcknowledged phase=stopped acknowledged=true`. The bounded three-point synthetic GPX used maximum speed 3 m/s and playback rate 4x, completed movement, and cleared with service acknowledgement.
  - Short Apple-MapKit-routed drive: PASS at service level. Output included `drive-validation route-distance-m=461.2976946233047 modeled-duration-s=130.36962775206567` and `drive-validation outcome=serviceAcknowledged phase=stopped acknowledged=true`. The drive used owner-approved Apple MapKit routing over a short public test route, completed movement, and cleared with service acknowledgement.
  - Independent evidence boundary: the Apple Maps observation is independent user-visible consumer evidence for the hold only. It is not timestamped Core Location observer evidence and provides no accuracy/source metadata during the simulated hold. No independent visual or observer-app evidence was collected for the GPX or drive movement.
  - Signed-app installation: PASS. Xcode produced personal-team development-signed Debug builds of LocationLab and LocationObserver for the exact physical device; both installed through `devicectl`. LocationLab initially required the user to trust the development certificate on the device, then launched successfully. No team identifier, certificate, provisioning profile or device identifier is recorded here.
  - Relay-controlled end-to-end hold: PASS for the narrow scenario. The installed LocationLab app connected to the authenticated Mac host relay over the USB/link-local address, started a hold from its real user interface, and the operator independently confirmed in Apple Maps that the blue indicator was at the selected public test location. After restore, direct relay inspection reported `phase=stopped`, `stopOutcome=serviceAcknowledged`; LocationObserver recorded five foreground Core Location samples with `simulated=false` and `accessory=false`, confirming post-clear recovery. During the first restoration check Apple Maps continued to show the stale simulated position even though the service had cleared, so Apple Maps staleness must not be treated as authoritative recovery evidence.
  - Relay-controlled synthetic GPX and drive validation: PASS for the narrow user-visible scenarios. Through the installed app, synthetic GPX replay visibly moved the user-location indicator along the rendered track and restore succeeded. A current-location-origin Apple-MapKit-routed drive visibly followed streets, remained at destination B until explicit restore, and restore returned the user-location indicator to the operator-observed real position. No exact private origin/destination or trace is recorded. These are operator visual confirmations, not timestamped Observer movement metrics.
  - UI defects found and corrected during validation: the Diagnostics sheet did not surface relay connection progress/success/failure; stopped physical sessions could be misread as active; the planned-position marker duplicated the system user-location dot during host control and remained visible after stop; Current Location could accept a stale cached simulated fix after restore. Corrections add explicit feedback, a clear `Location restored` state, a real user-location annotation, hide stale/duplicate planned markers, reject old or simulated post-restore fixes when inactive, and reconnect saved relay settings once on launch. Physical validation also confirmed one blue dot during hold and correct real current-location selection after restore.
  - Not run: app switching, lock/screen-off, permission changes, low power, network loss, tunnel loss, process termination, device restart, long-duration movement, pause/resume physical behavior, background continuation, multi-device matrix coverage and Release-mode signed-app installation. These remain PARTIAL/NOT RUN in the device matrix; none is implied by the controlled passes above.
- Provider validation: live traffic remains NOT RUN/BLOCKED. The drive validation used Apple MapKit route geometry only, not live traffic.

The exact final commit SHA and CI links belong in the pull request because a commit cannot portably contain its own hash.
