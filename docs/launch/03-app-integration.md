# Launch C: production app composition and product hardening

Issue #12. Branch launch/03-app-integration. Read [coordination](README.md), [readiness](../RELEASE-READINESS.md), [contracts](../CONTRACTS.md), initial [app plan](../agents/04-app-integration.md) and [execution specification](../agents/04-app-integration-execution.md).

## Starting point

App/PreviewComposition.swift creates actual GPXImporter, RecordedTrackCompiler, DrivingCompiler and SessionRunner using PreviewBackend and synthetic PreviewRoutingProvider. The original fake integration is gone. AppModel and SwiftUI modes exist, along with core integration tests and simulator UI tests. Post-integration UI/hosted test evidence and persistent real-device recovery are still missing. Device mode and live provider are not enabled.

Owned paths: App/**, Sources/AppModel/**, Tests/AppModelTests/**, AppUITests/**, new AppPlatformTests/**, integration evidence. Coordinate shared project.yml/Package.swift with maintainer and D. Do not change native adapter or provider module internals.

## C1. Capability-specific composition and honest presentation

- [ ] Add failing AppModel tests for default preview; unavailable device; unavailable/denied live routing; explicit operator consent; loss of capability during active session; no automatic real write on launch. Assert a denied capability does not call a real backend/provider and never presents success.
- [ ] Keep a deterministic preview composition with synthetic inputs. Add a separate development-only, explicitly consented validation composition after A approves the interface. It must not appear in Release or enable a hidden feature. Bind live routing only after B approval. Ordinary Release remains preview/unavailable until an eligible production composition is separately reviewed.
- [ ] Keep mode, route provenance, planned location, acknowledged service coordinate and independent observed data separate. Show stale/unavailable traffic and uncertain device state. Nil recorded speed displays unavailable, not invented movement; segment boundaries remain explicit.
- [ ] Test default composition, gating and source labels through concrete module integration. Ensure no location or network operation occurs merely by opening the app or a screen.
- [ ] Run `swift test --filter AppModelTests` and full suite.

## C2. Recovery and persistence

- [ ] Add failing tests for app restart with unresolved previous session, successful clear, clear failure, cancelled/late clear, duplicate start/stop and inactive/foreground transitions. Assert restart does not re-emit prior coordinates, recovery is clear-only, and unknown outcome remains unresolved.
- [ ] Persist the minimal approved non-sensitive unresolved-session marker; do not persist prior raw coordinates, provider content, pairing credentials or GPX unless explicitly approved for the use. DeviceRuntime remains authoritative for service actions. If persistent marker is present, enter an explicit recovery state before any new device session; clear marker only on appropriate verified outcome.
- [ ] Use existing SessionRunner recovery initializer and session contracts rather than duplicating actor state. Coordinate A's transport lifecycle and health events. No timeout, stale task or view reconstruction may revive stopped playback.
- [ ] Test marker read/write/delete using isolated temporary or test-only defaults/store; process relaunch and platform lifecycle require hosted tests. Report preview and physical test results separately.

## C3. User flow and platform quality

- [ ] Cover hold coordinate validation, map/search selection, local file permission and parsing failures, GPX recorded vs generated timing, segment boundaries, route confirmation, pause/resume/stop and restore messaging.
- [ ] Validate revised route duration/progress after an accepted runtime splice and ensure stale async replies do not replace newer selection/session. On unavailable real routing do not relabel a straight-line synthetic route as a real road.
- [ ] Run VoiceOver/accessibility labels and Dynamic Type checks, safe area/orientation and error states. Add appropriate app assets and privacy-facing descriptions only for actual behavior; coordinate D. Do not claim functionality not accessible in the build.
- [ ] Add AppPlatformTests hosted target for iOS-only composition, persistence/file access and lifecycle tests. Ask maintainer/D to add target/scheme wiring to project.yml in one coordinated change.
- [ ] Run the complete AppUITests suite against integrated modules on a named simulator; use `Scripts/test-ios-ci.sh` or explicit `SIMULATOR_ID`. Keep DEBUG test fixture flags out of Release; test actual Release compilation. Record nonzero executed test counts.

## C4. Integrate approved A/B outputs

- [ ] Merge accepted main containing relevant A/B interfaces into own branch normally. Use actual device adapter/provider only in approved composition; verify unavailable gates stay closed.
- [ ] Execute independent observer plan with A on the exact signed candidate, including restore/unknown handling. Execute permitted routing tests with B only after owner approval. No physical success from mock receipts.
- [ ] Update user instructions and redacted `docs/evidence/launch-integration.md`: exact SHA, commands, passed tests, app/observer build status, platform test results, devices and unresolved gates.
- [ ] Handoff to D after maintainer acceptance. G4 requires integrated UI/hosted evidence; G5-G7 are separate gates. Do not claim App Store readiness.
