# Launch A device validation evidence

Status date: December 4, 2026 UTC. Issue: #10. This is an A1 feasibility record only. No physical device write was attempted, no pairing credential was used, no native dependency is integrated, and no device is supported yet.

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

Decision: **A2 implementation remains blocked for release activation.** The following exact prerequisites are still missing:

1. Authorized physical device model and exact iOS build.
2. Signing method and development environment for that device.
3. Documented entitlement/network-extension requirement, if any, for the chosen tunnel transport.
4. Maintainer-approved reproducible Rust/Xcode build plan, pinned source artifact, transitive license/notice inventory, and binary provenance.
5. An adapter design proving bounded cancellation, close-during-write, redacted errors, one in-flight operation, and no acknowledgement without a genuine service response.
6. User-supplied pairing material at runtime only; no credential or UDID in Git.

Until those prerequisites exist, no native transport may be enabled in ordinary Release, and no compatibility matrix row may be marked supported. Compilation alone is not activation evidence.

## Validation performed for this record

- Public source inspection only; no package test was required because no LocationLab code changed in this evidence commit.
- Physical/device/provider validation: NOT RUN — no authorized physical device, pairing credential, signing identity or approved native build exists in this environment.
