# Agent 01 evidence: GPX import and replay compiler

> **Phase 1 archived.** Historical agent report for the initial implementation. Subsequent maintainer corrections and integrated CI are recorded in [integrated-preview.md](integrated-preview.md). This report does not establish current release readiness.

Date: 2026-12-03. Branch: `agent/01-gpx-replay`. Worktree: one isolated clone at `/Users/devin/repos/locationlab-agent1`.

## Scope verification

- Initial branch/base check: clean worktree, common base and `HEAD` were `eae97635ec80dadc64f5fc47480c6f1907b8df7a`; `git merge-base main HEAD` matched that commit before implementation.
- Owned paths changed only: `Sources/ReplayCore/**`, `Tests/ReplayCoreTests/**`, `Fixtures/GPX/**`, and this evidence file.
- No hardware, network routing, provider credentials, user GPX, private trace, UDID, signing identity, or secret was used.
- Baseline before edits: `Scripts/test.sh` PASS, 10 XCTest cases, 0 failures.

## Implementation commits

| Task | Commit | Result |
|---|---|---|
| A01 bounded input and SHA-256 | `339a95ea5c98a647922e549bdb921af41fd6d7f8` | Red compile failures for missing `ReplayError`/`SHA256`; green filtered tests; full suite 18/18 PASS |
| A02 bounded XML parser | `66bd4aff0b18e07d0a74ed875170fa9b45a8fee7` | Red compile failures for missing internal limits/constants; green filtered tests; full suite 29/29 PASS |
| A03 ordered diagnostics | `8f304b7bf1cff7f5f9b1ae5168ef1565a7929294` | Red assertions showed empty diagnostics; green filtered tests; full suite 37/37 PASS |
| A04 recorded compiler | `e99d2a232fc046d33acd6f88a4b52b055246d23a` | Red failures were `notImplemented`/missing typed errors; green compiler tests; full suite 53/53 PASS |
| A05 generated constant-speed compiler | `79977cf000bb46d0cc93848e29db9982fdfa30a4` | Red failures were `notImplemented`/missing typed errors; green compiler tests; full suite 63/63 PASS |
| A06 regression corpus and cancellation hardening | `6d129e8a29f0b90160058bb443dae704aaec0618` | Full suite 70/70 PASS before commit |
| Exact equal-time conflict precision fix | `7a97279a8474e31d6a88164cfdc31b38b46e9104` | Red filters failed once each for distinct subnormal coordinates at equal time; green filters passed after exact-coordinate comparison; full suite 71/71 PASS |

The evidence file itself is committed after those implementation commits; it does not change production or test code.

## Final validation commands and results

| Command | Result |
|---|---|
| `swift test --filter SHA256Tests` | PASS, 4/4 tests (empty, `abc`, non-ASCII, 55/56/64-byte padding, cancellation) |
| `swift test --filter GPXImporterTests` | PASS, 24/24 tests |
| `swift test --filter RecordedTrackCompilerTests` | PASS, 27/27 tests |
| `swift test --filter ReplayRegressionTests` | PASS, 6/6 tests |
| `Scripts/test.sh` | PASS, 71 XCTest cases, 0 failures; Swift Testing runner also passed with 0 additional tests |
| `/usr/bin/time -l swift test --filter ReplayRegressionTests.testParsesGeneratedFiftyThousandPointFile` | PASS: generated 50,000-point timed track parsed in 3.684 s test time; whole filtered test process measured 4.33 s real, 4.07 s user, maximum resident set 60,538,880 bytes. This is one local measurement of the test process, not a performance guarantee |
| `Scripts/build-ios.sh` | PASS on macOS with Xcode 26.6 and XcodeGen 2.49.0; unsigned `LocationLab` and `LocationObserver` simulator builds both ended `BUILD SUCCEEDED` |
| `git diff --check` | PASS, no whitespace errors |
| `rg -n "notImplemented" Sources/ReplayCore` | PASS, no production matches |

Environment for final validation: Apple Swift 6.3.3 (`swiftlang-6.3.3.1.3`), target `arm64-apple-macosx26.0`; Xcode 26.6 build 17F113.

## Parser behavior and restrictions

Implemented behavior:

- Input is bounded to 25 MiB, 250,000 total waypoints/route points/track points, XML depth 64, 4,096 UTF-8 bytes per captured `name`/`time`/`ele` value, and 10,000 diagnostics. Exceeding a cap throws `ReplayError.resourceLimit` instead of silently truncating.
- Input must be nonempty UTF-8, with optional BOM. An XML encoding declaration must be UTF-8; other declarations throw `unsupportedEncoding`.
- GPX 1.0 and 1.1 are accepted in their documented namespaces, including prefixed namespaces. Namespace-free GPX is accepted as a v1 compatibility decision. Wrong roots, wrong root namespaces, and version/namespace mismatches throw `invalidStructure`.
- Literal `<!DOCTYPE` and `<!ENTITY` strings are rejected before parsing, even inside comments, as a conservative v1 restriction. XMLParser external entity resolution is disabled and the delegate never returns external entity data.
- XInclude is not interpreted and no schema location or remote URL is fetched. URL-like strings remain inert XML data. This is offline parsing only.
- Tracks and routes preserve document order in `GPXDocument.tracks`; routes become one-segment `GPXTrack(kind: .route)` values. Waypoints remain independent and are never converted into an itinerary.
- `extensions` subtrees are ignored. Nested `name`, `time`, or point-like elements inside extensions are not imported.
- ISO 8601 timestamps must bear a timezone; fractional seconds are accepted. Malformed timestamps throw `invalidTimestamp`; missing timestamps are diagnostics, not import failure.
- Track/route point bad or non-finite elevation is removed and diagnosed. Bad elevation on an independent waypoint throws `invalidPoint` because there is no track diagnostic location in the frozen contract.
- The original byte SHA-256 is lowercase hex and includes the BOM when present. It is integrity metadata only, not authorization or encryption.
- Cancellation is checked before and during hashing, XML parsing callbacks, validation, and compilation.

Diagnostics are deterministic and use zero-based track/segment/point indices. They cover `missingTimestamp`, `nonMonotonicTimestamp`, `equalTimeConflict`, `sparseSamples`, `segmentGap`, `emptySegment`, `extremeJump`, and `invalidElevation`. A valid but untimed file can therefore import with diagnostics; a very large untimed file can still fail with `resourceLimit` after exceeding the 10,000-diagnostic cap.

## Compiler behavior

Recorded mode (`TimelineSource.recordedGPX`):

- Requires every retained point to have a valid timestamp.
- Collapses only consecutive exact coordinate+timestamp duplicates.
- Rejects distinct-coordinate equal time, backwards time, missing time, empty tracks/segments, ambiguous near-antipodal geometry, and inferred movement above 100 m/s.
- Preserves repeated coordinates with increasing time as dwell.
- Uses leg-relative elapsed time from the first point in each segment and cumulative absolute distance across legs.
- Does not invent a connecting edge or distance across a segment boundary. Positive ordered endpoint gaps are exposed as `sourceGapBeforeSeconds` and are excluded from playable duration.
- Does not sort, smooth, map-match, traffic-adjust, or mutate the source `GPXTrack`.

Generated GPX mode (`TimelineSource.generatedGPX`):

- Requires an explicit finite speed in `(0, 100]` m/s.
- Ignores source timestamps for movement, without mutating the source document.
- Collapses consecutive equal coordinates; a fully zero-length leg remains one knot at elapsed zero.
- Never interpolates across a segment boundary. Known finite nonnegative endpoint gaps are retained only as metadata.
- Uses modeled constant speed/course; these are not measured receiver values.

`TimelineLeg.frame(at:)` linearly interpolates between knots. For sparse recorded input this is an approximation, not recovery of the historical road path. Interpolated modeled speed can blend adjacent knot estimates; coordinate and elapsed-time correctness are the authoritative outputs. Distances use the frozen spherical geodesic contract and are not survey-grade.

## Agent 04 handoff notes

- Catch `ReplayError` for invalid imports. Do not use localized text for control flow; it is static and redacted but the enum case is the stable signal.
- A document can be valid XML but untimed: inspect `ImportDiagnostic.missingTimestamp`. Strict `compile` then throws `missingTimestamp`; offer explicit constant-speed generation instead of calling it recorded-speed replay.
- Select from `GPXDocument.tracks` for tracks/routes. Present `waypoints` only as independent places unless a future product flow intentionally builds an itinerary.
- Multiple segments are separate legs. At each boundary the runtime must require explicit confirmation; `sourceGapBeforeSeconds` is display metadata and is not playable duration.
- `originalSHA256` identifies the exact imported bytes for local integrity/reference only.
- Elevation, modeled speed, and modeled course are not promised device-injection fields.

## Blocked and unsupported gates

| Gate | Status | Reason |
|---|---|---|
| Physical-device injection/playback | BLOCKED / NOT RUN | No physical device, signing, pairing credentials, or authorized transport in Agent 01 scope; Agents 03/04 own those gates |
| Background playback or locked-screen behavior | BLOCKED / NOT RUN | Requires physical runtime/app integration evidence outside this workstream |
| Live routing/provider use | BLOCKED / NOT USED | No provider approval or credentials; GPX implementation is offline and needs neither |
| UI integration and file picker | NOT RUN | Agent 04 owns UI composition after maintainer integration |
| Release or universal device compatibility claims | NOT MADE | Unit tests and unsigned simulator builds do not establish physical behavior |

Completion statement for G1 only: offline parser/compiler acceptance tests pass on this branch. This evidence does not claim device injection, physical movement correctness, background operation, live traffic, UI integration, or release readiness.
