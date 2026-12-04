# Launch A: authorized device transport and physical validation

Issue #10. Branch launch/01-device-validation. Read [coordination](README.md), [release gates](../RELEASE-READINESS.md), [contracts](../CONTRACTS.md), initial [device plan](../agents/03-device-runtime.md) and [execution specification](../agents/03-device-runtime-execution.md). This phase closes deferred physical gates, not reimplements the already merged runtime.

## Starting point and constraints

`LocationBackend`, `DeveloperTransport`, `DeviceServiceBackend`, `PairingStore`, `BackendHealthReporting`, `SessionRunner` and the independent observer exist. DeviceServiceBackend requires a real DeveloperTransport and does not itself connect to a device. InMemoryPairingStore is a test implementation. PreviewBackend remains the default app composition. UnavailableBackend refuses device work. No native library is integrated, no device is supported yet, and iOS 17 is only the compile floor.

Use documented/authorized development access and exact-device consent. Do not circumvent pairing, Developer Mode, platform integrity, source flags, background restrictions or third-party anti-abuse checks. No production release with unsupported/private interfaces; if no permitted path exists, document the blocker and retain the unavailable backend. No unreviewed binary/dependency, credential or raw trace in Git. Do not copy GPL/AGPL prior art without owner/license review.

## A1. Native feasibility decision (before transport implementation)

- [ ] Record authorized model and exact OS build, available development Mac/Xcode version, signing method and documented applicable developer-service interface. Do not store UDID.
- [ ] Review upstream source, exact revision, supported OS/device statements, license/transitive notices, ABI/architectures, cancellation and connection-close semantics for any proposed library. Record what was actually validated vs research. Update `docs/third-party-notices.md` and `docs/device-matrix.md`; do not treat a research anchor as a dependency pin.
- [ ] Submit maintainer review of permitted device-test scope, interface choice, entitlement need, signing and reproducible native build proposal. Include a no-op/offline fallback. If unavailable, mark A2-A4 BLOCKED and retain preview.
- [ ] Evidence: `docs/evidence/launch-device.md` with decision, public references, review approval and exact revision. No activation merely because compilation succeeds.

## A2. Contract implementation and controlled failure

Files: proposed `Sources/DeviceRuntime/AuthorizedDeveloperTransport.swift`, module-owned connection/credential helper(s), `Tests/DeviceRuntimeTests/AuthorizedDeveloperTransportTests.swift`. Exact dependency/build glue follows separately approved A1 proposal. Do not edit shared protocols without maintainer approval.

Consumes current `DeveloperTransport`: `prepare() async throws -> DeviceTransportPreparation`, `setCoordinate(_:operationID:) async throws -> DeviceTransportAcknowledgement`, `clear() async throws -> DeviceTransportAcknowledgement`, `close() async`. Compose through existing DeviceServiceBackend. Health reporting uses newest-event bounded AsyncStream. Preserve runtime semantics: 15 s prepare, 3 s set/clear, 2 s disconnect; uncertain timeout quarantines the channel. Only a genuine service response may be acknowledged.

- [ ] Add failing synthetic tests: prepare unauthorized/unavailable; transport error redaction; duplicate/stale operation; cancellation before/after receipt; late callback after close; close during prepare/write; clear missing/negative receipt; health loss; retry after explicit recovery. Assert no acknowledged receipt for an unverified response and no extra write after stop or generation replacement.
- [ ] Implement the reviewed adapter, one in-flight operation and bounded I/O. Own native resources for a single authorized session; close and quarantine uncertain sessions. No automatic reconnect that emits a previous coordinate.
- [ ] Implement platform-protected credential storage conforming to `PairingStore` only after A1 approval. Test malformed/oversized input, replace/delete, device mismatch and restart. Redact errors; no credential export or logs; do not use InMemoryPairingStore as production persistence.
- [ ] Run `swift test --filter DeviceRuntimeTests`, `Scripts/test.sh`, and applicable platform tests; record exact results. Coordinate the gated validation composition with C. Shared build glue must be landed by maintainer.

## A3. Independently establish set/hold/clear (G5)

Use `docs/evidence/device-report-template.md` and the observer target. C's consented validation composition must be present in a development-only build and absent from ordinary Release until qualified.

- [ ] Run preview and observer baseline without device writes. Establish normal current samples and permission state locally.
- [ ] Test prepare/authorization refusal and explicit stop without an active session. Verify no unrequested write.
- [ ] On an authorized physical device, use known synthetic A/B locations with clear between sessions; collect timestamped independent Core Location observations. Report set latency, observed sample count/deviation, source flags and whether updates persist across foreground app switch. Keep exact coordinates and raw traces local.
- [ ] Test clear after successful hold, repeated stop, unavailable/failed clear and explicit recovery. Record service acknowledgement separately from observed physical recovery; if restoration cannot be independently established, state UNKNOWN and stop testing.
- [ ] Pass only the tested device model/OS/build/transport revision and signing mode. Record explicit evidence and limitations in matrix; do not extrapolate to another iOS build.

## A4. Movement, lifecycle and recovery (G6)

Depends on verified G5; coordinate with B/C for approved route inputs. Use recorded multi-segment GPX and synthetic driving data before live provider data.

- [ ] Record intended vs observer timestamps and aggregate error for a one-hour controlled run. Measure sample counts, median/P95 interval, maximum gap, missed/late updates, distance deviation, final endpoint and clear outcome. Define acceptance thresholds before the run with maintainer based on intended cadence; do not choose thresholds after seeing results.
- [ ] Verify pause/resume, singleton/zero-distance segment, boundary confirmation, stop during prepare/write and no late movement after stop.
- [ ] Test app switching, lock/screen-off, permission changes, tunnel/network loss, low power, process termination, restart and clear-only recovery. Record each scenario PASS/FAIL/UNKNOWN/NOT RUN; never use silent audio or unrelated background services.
- [ ] Restrict the supported feature matrix to demonstrated behavior; if background continuation is unsupported, make that limitation visible. An unresolved clear requires explicit recovery, not a new simulation.
- [ ] Hand off exact approved transport revision, capabilities/limits and state mapping to C. Attach redacted evidence and full CI links in PR. Do not mark G6 passed without physical evidence.
