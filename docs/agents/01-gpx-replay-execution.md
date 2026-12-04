# Agent 01 execution specification: GPX and replay

> **Phase 1 archived.** Historical initial-phase instructions, retained for provenance and applicable technical requirements. The four original implementation PRs have merged. Do not dispatch or republish from this archived plan; follow the current [release readiness](../RELEASE-READINESS.md) and launch workstreams instead.

**Applies to:** [01-gpx-replay.md](01-gpx-replay.md), tasks A01-A06.
**Goal:** Remove remaining implementation choices that affect interoperability or correctness.
**Spec:** [plan review and precedence](../PLAN-REVIEW.md), [shared contracts](../CONTRACTS.md), and the original Agent 01 plan.
**Status:** Required implementation work, not completed functionality. Read this file after the original plan. The explicit corrections below supersede the corresponding ambiguous instructions; all other original requirements remain.

## 1. Preflight and work sequence

- [ ] Confirm the assigned branch and clean worktree. Read the current `AGENTS.md` and the accepted planning revision before changing code.
- [ ] Run `Scripts/test.sh`. The original scaffold has ten tests, including deliberately unavailable implementations. Passing those tests does not complete A01-A06.
- [ ] Implement A01, A02, A03, A04, A05, A06 in that order. For each task, first add the named failing assertions, run the exact filtered suite, implement the smallest complete behavior, run the filtered suite and full package suite, then commit only owned paths.
- [ ] Replace the obsolete parser-stub expectation when the parser becomes functional. Retain tests that assert unavailable external services fail closed.

The public boundary remains `GPXImporter.parse(_:)`, `RecordedTrackCompiler.compile(_:gapPolicy:)`, and `compileConstantSpeed(_:metersPerSecond:gapPolicy:)`. No network, file reads, new dependencies, or changes to `LocationContracts` are needed inside these methods.

## 2. A01-A03: bounded parsing without rejecting normal long tracks

### Correction: aggregate repetitive diagnostics

The original instructions combine per-point missing-timestamp warnings with a 10,000-diagnostic limit. Implementing that literally would reject an otherwise valid untimed track with 10,001 points. Do not implement that combination.

Emit at most one diagnostic for each `(code, trackIndex, segmentIndex)` combination. For point-related codes, retain the earliest offending zero-based `pointIndex`. For `segmentGap` and `emptySegment`, use `pointIndex: nil`. A diagnostic identifies the first occurrence, not the total count. The UI must not describe the number of diagnostics as the number of defective points.

Within each track and segment, sort diagnostic codes in this exact order: `segmentGap`, `emptySegment`, `missingTimestamp`, `invalidElevation`, `nonMonotonicTimestamp`, `equalTimeConflict`, `sparseSamples`, `extremeJump`. Tracks and segments retain document order. If two occurrences have the same code, retain the smallest applicable point index. Boundary backwards-time diagnostics belong to the following segment, point zero when that segment has a first point.

Keep the 10,000 limit on the resulting aggregated diagnostics. Keep the original 25 MiB and 250,000-point limits. Add caps of 1,024 combined tracks/routes and 4,096 total segments, including empty segments. Reject before appending the item that exceeds a cap. This bounds documents containing many empty containers as well as point-heavy documents. Test limits through internal configurable test limits; the public defaults are fixed.

During parsing, retain only the earliest invalid-elevation index per segment. Do not allocate an unbounded temporary diagnostic array and aggregate afterward. During validation, scan each segment once and update a fixed-size per-code accumulator. Final diagnostic order must not depend on Dictionary iteration order.

### XML decisions

Require the root local name `gpx` and version `1.0` or `1.1`. Accept the corresponding GPX namespace, or an absent namespace. Reject an explicitly mismatched version/GPX-namespace combination. Match the namespace at every recognized element, not only at the root. A foreign namespace containing a local name `trkpt` is not a GPX point. Ignore an extension subtree as a whole.

Accept XML text delivered through normal character callbacks or CDATA callbacks for recognized scalar elements. Apply the same UTF-8 byte cap to both. Parse only after the matching close tag. Reject duplicate `time`, duplicate `ele`, or duplicate direct track/route `name` fields as `invalidStructure`; do not silently select the last value. Explicitly test fragmented callbacks rather than assuming XMLParser splits text in a particular way.

Timestamp text must include a timezone and a valid calendar date. Accepted fractional seconds are interpreted consistently across supported platforms. Invalid syntax is `invalidTimestamp`, even when the user might later select generated timing. Missing timestamps and syntactically valid but nonmonotonic timestamps may be imported and diagnosed. Generated compilation can ignore those recorded intervals. It does not make malformed XML or malformed timestamp text acceptable.

The SHA-256 digest covers the original bytes, including any BOM and whitespace. Parser normalization must never change the digest input. Cancellation must stop hashing, parsing, validation, and compilation without returning a partially successful result.

## 3. A04: recorded-time compilation decisions

### Correction: do not manufacture moving speed during a dwell

For recorded GPX timelines, set `modeledSpeedMPS: nil` on every knot in v1. Set knot `modeledCourseDegrees: nil`; the shared interpolator may derive an intermediate bearing from geometry, which remains modeled rather than measured. Do not change `TimelineLeg.frame(at:)`.

Reason: the shared interpolator linearly interpolates adjacent speed fields. Assigning each knot its next interval's speed can show a positive speed halfway through a stationary dwell. A probe against the current shared source produced 5.559754 m/s at t=5 while its coordinate remained unchanged. Unknown speed is preferable to that false value. This policy does not change coordinates, timestamps, duration, or original GPX data. Precise recorded speed display can be designed separately without blocking v1 replay.

For identical coordinate/timestamp duplicates, retain the first point for compilation. Differences in optional elevation do not change the replay path. The imported document retains every original point. Never collapse repeated coordinates with increasing timestamps.

Reject a track with no segments and any selected empty segment as `invalidTrack`. A singleton segment with a valid timestamp becomes one knot at local time zero. Later legs begin with the previous leg's final cumulative distance. Do not count the spatial separation or source wall-clock gap between segments as traveled distance or playable time.

Before producing a Timeline, independently validate directly constructed tracks. The compiler cannot assume that every caller used GPXImporter. Enforce finite date intervals and resource limits in both compiler entry points. Reject ambiguous near-antipodal motion using PathGeometry. No sorting, repairing, road snapping, filtering, or interpolation across segment boundaries is permitted.

## 4. A05: generated timing decisions

Reject speed unless finite and in `(0, 100]` m/s. Remove only consecutive equal coordinates for compilation. Each retained positive edge adds `distance / chosenSpeed` seconds. Moving knots carry the chosen modeled speed; a singleton zero-distance leg carries zero. This is constant-pace replay, not the constrained car model.

Missing or backwards recorded timestamps do not prevent generated compilation of a directly constructed valid spatial track. Preserve a boundary's source-gap metadata only when both dates exist and the difference is finite and nonnegative. Invalid geometry, empty segments, an invalid gap policy, and resource-limit violations still reject.

Check Task cancellation at entry, between segments, and at least every 256 points or hash blocks in long loops. Do not convert CancellationError into a generic malformed-document error. Use the module's static cancellation case consistently at its public synchronous boundary.

## 5. Required numerical and adversarial oracles

Add these assertions in the existing owned test suites, in addition to the original named tests:

| Test | Input and required result |
|---|---|
| `testLongUntimedTrackHasBoundedDiagnostics` | 10,001 valid untimed points in one segment: import succeeds, one missingTimestamp diagnostic with pointIndex 0, generated compilation succeeds. |
| `testDiagnosticAggregationUsesFirstIndex` | Missing times at points 2 and 9: one missingTimestamp diagnostic at 2. Repeated invalid elevation is likewise one diagnostic per segment. |
| `testContainerCapsIncludeEmptySegments` | At the configured cap parsing succeeds; cap + 1 aborts before allocation of an additional container. |
| `testForeignNamespaceCannotInjectTrackpoint` | A foreign-namespace point inside a valid GPX document never enters the track or changes its point count. |
| `testCDATAUsesSameScalarLimit` | Split CDATA/plain-text callbacks assemble one legal value; a value over 4,096 UTF-8 bytes rejects. |
| `testMalformedTimestampCannotBeRetimedThroughImport` | Malformed time text fails import; missing times import and permit explicit generated mode. |
| `testRecordedDwellHasNoInventedSpeed` | `(0,0)` at 0 and 10 s, `(0,0.001)` at 20 s: t=5 remains `(0,0)` and speed is nil; t=15 is halfway; duration 20 s. |
| `testGeneratedKnownEquatorialDistance` | `(0,0)` to `(0,0.001)` at 10 m/s: distance 111.1950802335 m and duration 11.11950802335 s, each within 1e-6 in the shared spherical model. |
| `testMultipleSegmentsUseActiveNotWallDuration` | Segment intervals 0...20 and 70...80: total active duration 30 s; next source gap 50 s; second leg starts at first leg's ending distance. |
| `testSingletonBoundaryNeverAutoJoins` | Two singleton segments produce two one-knot legs, not a connecting edge. |
| `testCompilerValidatesDirectInput` | Directly constructed missing-time, backwards-time, NaN-date, and empty-segment inputs fail the appropriate recorded compiler checks. |
| `testRawDigestIncludesBOM` | The same parsed XML with/without UTF-8 BOM has different raw digests; parsed coordinates remain equal. |

Use exact equality for source endpoint coordinates and discrete codes. Use 1e-9 seconds for simple integer timestamp offsets, 1e-6 meters for the stated short geodesic calculation, and 0.01 meters for sampled/interpolated positions. Do not use one broad tolerance for every property.

## 6. Fixture loading and final handoff

The Swift package does not declare resource bundles. Do not use `Bundle.module` or silently change Package.swift. Build most fixtures as in-memory Data. To load a checked-in synthetic fixture in tests, derive the repository root from the test helper's `#filePath` by removing the filename, test-target directory, and `Tests` directory, then append `Fixtures/GPX/<name>`. File access belongs only to the test helper, never the parser/compiler.

Required commands: `swift test --filter GPXImporterTests`, `swift test --filter RecordedTrackCompilerTests`, `swift test --filter SHA256Tests`, `Scripts/test.sh`, and `git diff --check`. Inspect the filtered output and require a nonzero test count. An unmatched filter reporting success is not evidence.

The handoff must state diagnostic aggregation, nil recorded speed, all accepted timestamp/namespace forms, actual test counts, measured large-fixture behavior, and any unexecuted platform checks. Agent 04 must display unknown recorded speed rather than substitute the next interval's speed. Do not mark device timing or physical GPS output verified from these tests.
