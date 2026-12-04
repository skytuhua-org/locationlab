# Agent 01: GPX import and timeline compilation

> **Phase 1 archived.** Historical initial-phase instructions, retained for provenance and applicable technical requirements. The four original implementation PRs have merged. Do not dispatch or republish from this archived plan; follow the current [release readiness](../RELEASE-READINESS.md) and launch workstreams instead.

**Branch:** `agent/01-gpx-replay`
**Goal:** Produce a complete, offline GPX parser and deterministic recorded/generated replay compiler.
**Status:** All implementation tasks are open. The starter is intentionally nonfunctional.

Read `AGENTS.md`, `docs/CONTRACTS.md`, `docs/PARALLEL-IMPLEMENTATION.md`, the exact Swift signatures in `Sources/LocationContracts/{Geo,Timeline,Replay}.swift`, and research sections on GPX. Do not read or modify another agent's worktree. Implement independently; no device, API token, map SDK, or other feature module is needed.

## Owned paths and deliverables

| Path | Purpose |
|---|---|
| `Sources/ReplayCore/GPXImporter.swift` | Replace stub; public `GPXImporter: GPXImporting`, keep `init()` |
| `Sources/ReplayCore/GPXParserDelegate.swift` | Private parser state machine, structural validation, bounded input |
| `Sources/ReplayCore/GPXValidation.swift` | Diagnostics and common track validation |
| `Sources/ReplayCore/SHA256.swift` | Portable raw-byte digest (or conditional CryptoKit with tested equivalent fallback) |
| `Sources/ReplayCore/RecordedTrackCompiler.swift` | Move compiler stub into own file and implement `RecordedTrackCompiling` |
| `Sources/ReplayCore/ReplayError.swift` | Stable typed parser/compiler errors, no filename or personal data in errors |
| `Tests/ReplayCoreTests/GPXImporterTests.swift` | Valid/malformed files, limits, XML security, diagnostic ordering |
| `Tests/ReplayCoreTests/SHA256Tests.swift` | Known digest vectors |
| `Tests/ReplayCoreTests/RecordedTrackCompilerTests.swift` | Exact timing, gaps, duplicates, constant speed and geometry |
| `Tests/ReplayCoreTests/Fixtures.swift` | Local test builders; no network or shared test target |
| `Fixtures/GPX/` | Small synthetic fixtures only |
| `docs/evidence/agent-01.md` | Per-task evidence and final handoff |

The `StarterTests.swift` stub assertion must be replaced, not left failing when import works. Do not change frozen `GPXDocument`, `Timeline`, `Coordinate`, `GapPolicy`, `Package.swift` or the app. All Swift public signatures already exist. `GPXImporter.parse` and both compiler methods are synchronous, deterministic, and thread-safe value-type operations. Do not access disk or network in these methods.

## Fixed product decisions

- Input cap: 25 MiB (`25 * 1024 * 1024` bytes). Total point cap: 250,000, including independent waypoints, route points and track points. Limit XML nesting to 64 and captured `name`, `time`, `ele` text to 4,096 UTF-8 bytes each; bound total diagnostics to 10,000 with a typed resource-limit error rather than silently truncating.
- GPX 1.0/1.1, UTF-8 with optional BOM, default namespace or prefixed namespace, namespace-free GPX allowed. Reject invalid UTF-8 or non-UTF-8 encoding declarations in v1. Be conservative: reject any literal XML DOCTYPE or ENTITY declarations, even in comments, before parsing. No external entities, external schema fetch, XInclude, or remote URLs. This is a documented v1 compatibility restriction.
- Preserve input order of tracks and routes; a route is `GPXTrack(kind: .route, segments: [one segment])`. Isolated `wpt` points stay in `waypoints`. Never implicitly form an itinerary from waypoints. Nested extensions may be ignored, never interpreted as actual trackpoints.
- Every segment boundary is a user-confirmed boundary in `.pauseAtBoundary`, even when coordinates are equal. `.reject` refuses tracks with multiple segments. If both endpoint timestamps are available and ordered, retain source gap seconds on next leg; gap duration is not counted as playable duration. A decreasing timestamp across segments causes recorded compilation rejection. Empty segment is diagnosed; compilation rejects it. Never invent a straight connecting edge.
- Recorded replay: all timestamps needed; parse ISO 8601 timezone-bearing timestamps with optional fractional seconds. Missing timestamp is a diagnostic; malformed timestamp is an import error. Exact duplicate coordinate+timestamp may collapse for compilation only. Repeated coordinate with later timestamp is a dwell. Distinct coordinates with identical timestamp or backwards time reject. No sorting, smoothing, traffic lookup or rescaling in recorded mode.
- A moving interval >30 s yields `.sparseSamples`, not a claim of road recovery. A calculated movement >100 m/s emits `.extremeJump` and recorded compilation rejects it (proposed vehicle/foot scope). Long dwell is not an extreme jump. Optional non-finite/bad elevation on a track point is removed and diagnosed; bad elevation on independent waypoints rejects with a typed error rather than losing its warning. Keep raw import metadata and source digest separate from compiled timeline.
- Generated GPX mode: user explicitly selects a constant speed in m/s, finite `> 0` and `<= 100`; ignore timing for movement only, do not mutate the source document. No provider or map matching. Collapse consecutive equal coordinates, preserve one-knot legs, retain known nonnegative boundary gap as metadata if available. Label `.generatedGPX`, never recorded replay.

## A01. Bounded parser input and SHA-256

**Files:** `GPXImporter.swift`, `ReplayError.swift`, `SHA256.swift`, `SHA256Tests.swift`, `GPXImporterTests.swift`.

1. [ ] Write failing tests `testEmptyInputRejected`, `testOversizeRejectedBeforeParsing`, `testRejectsNonUTF8`, `testRejectsDTDAndEntities`, `testSHA256KnownVectors`. Assert typed stable errors (choose `ReplayError` cases `emptyInput`, `resourceLimit`, `unsupportedEncoding`, `unsafeXML`, `malformedXML`, `invalidStructure`, `invalidPoint`, `invalidTimestamp`, `invalidTrack`, `missingTimestamp`, `nonMonotonicTimestamp`, `equalTimeConflict`, `extremeJump`, `invalidSpeed`, `multipleSegments`, `cancelled`). Use `Data(repeating: 0, count: maxBytes + 1)` for cap test. Vectors: SHA256 of empty bytes `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855`; SHA256 of UTF-8 `abc` is `ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad`. Test non-ASCII raw bytes against a precomputed known vector (use `shasum -a 256` locally during fixture preparation; no shell in production).
2. [ ] Run `swift test --filter SHA256Tests` and `swift test --filter GPXImporterTests` after adding testable entry points; record failures before implementing. Compile failures due to new symbols count as initial red only, not final proof.
3. [ ] Implement byte cap, nonempty, UTF-8 validation, optional BOM removal for parser precheck only (hash original Data), XML encoding declaration validation, DTD/entity rejection before invoking XMLParser. Do not use regex requiring exponential backtracking. `Task.isCancelled` checks at start and periodically in parsing loops; return `.cancelled`, never partial document. XMLParser handles well-formedness; disable `shouldResolveExternalEntities` and set `externalEntityResolvingPolicy = .never` where supported, delegate refuses external entity resolution. FoundationXML conditional import for Linux.
4. [ ] Implement digest: prefer available CryptoKit, with a dependency-free portable SHA-256 implementation if needed on Linux. If implementing SHA-256, use 32-bit wrapping addition, standard SHA-256 initial constants/64 round constants, big-endian 512-bit blocks, `0x80` padding and 64-bit message bit length, rotate-right operations. Cite FIPS 180-4, do not copy unlicensed implementation. Use known-vector and chunk/padding boundary tests (55/56/64-byte inputs). Hash is integrity metadata, not authorization or encryption.
5. [ ] Green tests; full `Scripts/test.sh`; commit `feat(replay): bound GPX input and hash original bytes`.

## A02. XML state machine and structural correctness

**Files:** `GPXParserDelegate.swift`, `GPXImporter.swift`, `GPXImporterTests.swift`, `Fixtures/GPX/`.

1. [ ] Add tests: `testParsesGPX11WithTrackRouteAndWaypoint`, `testGPX10AndPrefixedNamespace`, `testNamespaceFreeInput`, `testPreservesOrderAndMultipleSegments`, `testRejectsInvalidRootAndCoordinate`, `testMalformedXMLDoesNotReturnPartialResult`, `testIgnoresExtensionTrackpoint`, `testDepthAndPointCaps`, `testSplitCharacterCallbacks`. Expected document counts, exact source order, coordinate values, timestamp values and SHA of original fixture. Include `(lat: 0, lon: 179.9)` and `-179.9`; reject `NaN`, infinity, out-of-range, missing attributes, malformed roots and wrong namespace. Point cap test may inject smaller internal limits through an internal initializer or parser helper; verify public constants explicitly, no public tunable cap.
2. [ ] Run filtered tests red. Delegate owns arrays of completed tracks/waypoints plus current track/segment/point builders, element stack and small capture buffer. Set `shouldProcessNamespaces = true`. Check root local name `gpx`, namespace allowed and version supported. Recognize known tags only in correct direct parent: `gpx/trk/trkseg/trkpt`, `gpx/rte/rtept`, `gpx/wpt`; `name` direct child of `trk`/`rte`; `time`/`ele` direct child of point. Ignore other legal children and all extension subtrees; do not accidentally capture nested `name`, `time`, `trkpt` from extensions.
3. [ ] At start of point, read lat/lon strings as locale-independent `Double`, validate via `Coordinate`, increment point counter before allocation. At text callback append to capture buffer; character callbacks can be fragmented, so parse only on closing matching tag. Trim surrounding whitespace, preserve nonempty name (empty becomes nil). Timestamp parsing requires timezone; use ISO8601DateFormatter with/without fractional seconds or equivalent deterministic Foundation parsing. Avoid global mutable formatter; use per-parse instances. Reject duplicate time tags and ambiguous structure. Unknown namespace at a recognized element is not a GPX element. Abort parser on first fatal error; prioritize stored typed error over generic XMLParser error.
4. [ ] On point close append immutable point, on segment close append even empty segment; on track/route close append in order. Detect document end, root close, parser success, no pending builder; never return partial results after an abort. Do not make multiple passes copying entire XML unnecessarily; one validation/hash pass and one parser pass are acceptable. Do not log contents, raw XML, or paths.
5. [ ] Check memory/time behavior on a generated 50,000-point file offline (record local time/memory if measurable; no absolute performance claim). Green tests and full package tests; commit `feat(replay): parse bounded GPX documents`.

## A03. Ordered validation diagnostics

**Files:** `GPXValidation.swift`, `GPXImporter.swift`, `GPXImporterTests.swift`.

1. [ ] Red tests `testDiagnosticsUseZeroBasedIndices`, `testMissingAndInvalidTimestampDiffer`, `testBackwardAndConflictingEqualTime`, `testSparseAndExtremeIntervals`, `testEmptySegmentAndBoundary`, `testDwellNotFlaggedAsJump`, `testInvalidElevationWarning`. Assert specific `ImportDiagnostic.Code` values, indices and stable order (traverse track/segment/point order, emit per-point missing/elevation before interval diagnostics; segment gap before next segment points). Avoid claiming diagnostic for independent waypoints using invented track index.
2. [ ] Implement deterministic validation. Use `previous.timestamp`/`current.timestamp` only when both exist. Compute dt in seconds and geodesic distance. When dt < 0 emit `.nonMonotonicTimestamp`; dt == 0 and coords differ emit `.equalTimeConflict`; dt > 0 and moving: if dt >30 emit `.sparseSamples`, if d/dt >100 emit `.extremeJump`. Duplicate timestamp with identical coordinate is valid. Record `.segmentGap` on each boundary, `.emptySegment` on empty; backwards boundary also `.nonMonotonicTimestamp`. Diagnostic count cap checked before append. The compiler must revalidate independently because consumers can construct a GPXTrack directly, not rely on import diagnostics.
3. [ ] Green tests, `Scripts/test.sh`, commit `feat(replay): report ordered timing diagnostics`.

## A04. Strict recorded-time compiler

**Files:** `RecordedTrackCompiler.swift`, `RecordedTrackCompilerTests.swift`.

1. [ ] Move the compiler stub out of GPXImporter.swift before adding implementation; preserve exact public init/methods. Add failing tests `testTwentySecondDwellFixture`, `testDurationEqualsRecordedInterval`, `testIrregularTimestampsAndMidpoint`, `testEqualTimeDuplicateCollapses`, `testEqualTimeConflictRejected`, `testBackwardsTimeRejected`, `testMissingTimeRejected`, `testSinglePointLeg`, `testSegmentBoundaryNoInventedDistance`, `testRejectPolicy`, `testNegativeBoundaryGapRejected`, `testExtremeJumpRejected`, `testAntimeridianInterpolation`, `testSourceUnchanged`. In `timed-dwell.gpx`, t=0 and 10 both (0,0), t=20 is (0,0.001); require duration 20, t=5 same coordinate, t=15 approximately 55.6 m from start, endpoint exact. For two segments with final/start timestamps 20 and 70, require `legs[1].sourceGapBeforeSeconds == 50`, total duration equals sum of segment durations and no bridge distance. Tests use direct GPXTrack builders and imported fixture.
2. [ ] Run red. Algorithm per segment: reject zero points; reject missing/invalid dates and bad coordinate geometry; first timestamp establishes local zero. Collapse exact same-coordinate/equal-time consecutive points only. Check ascending times after deduplication and positive finite deltas; reject extreme inferred movement and antipodal ambiguity via `PathGeometry`. Walk retained points once, accumulate geodesic distances, preserving repeats with positive dt. Use cumulative distance across legs, first knot on later leg at previous final distance; do not add distance for the gap. For each knot except end, modeled speed is distance/next dt (zero for dwell), modeled course is bearing to next point or nil; final knot speed is previous interval speed or nil for singleton (do not imply measured speed). `TimelineLeg.frame(at:)` currently interpolates modeled speed when adjacent values exist; this is an estimate, not exact derivative at every moment; coordinate/time correctness is primary. If needed use nil instead of false precision and document. All knots use elapsed seconds since segment start. Source gap metadata from previous segment final to current first; reject negative/nonfinite. `Timeline(source: .recordedGPX, legs: ...)` uses shared validation.
3. [ ] Ensure no adjacent interpolation crosses segment boundary. Do not insert synthetic current timestamps; preserve offset only. The runtime, not compiler, handles pauses/monotonic playback. Guard overflow/NaN for date intervals/distance, never force unwrap user data.
4. [ ] Run green tests + full package tests. Commit `feat(replay): compile exact recorded GPX timelines`.

## A05. Generated constant-speed compiler

**Files:** `RecordedTrackCompiler.swift`, `RecordedTrackCompilerTests.swift`.

1. [ ] Red tests `testUntimedConstantSpeed`, `testGeneratedDoesNotUseRecordedIntervals`, `testZeroNegativeNaNAndExcessSpeedRejected`, `testDuplicateSpatialPointsAndSingleton`, `testGeneratedSegmentGapNoBridge`, `testGeneratedRejectPolicy`, `testGeneratedSourceIsDistinct`, `testCancellationDuringLargeCompilation`. For ~111.195 m equatorial edge at 10 m/s, duration approximately 11.1195 s, endpoint exact. No duplicate time knots. A zero-length leg has one knot at time zero. Source track remains unchanged. Do not require original timestamps to be valid to generate pace, but only keep source gap metadata when finite/nonnegative.
2. [ ] Run red; validate speed and segment constraints. Iterate unique consecutive vertices; `elapsed += distance/speed`, absolute distance accumulates across legs. Course is segment bearing; speed modeled, not measurement. First and last frame can report chosen speed or nil; generated GPX is a constant pace, not physically constrained driving. Reject overflow, invalid geometry, bad gap policy; maintain order and bounds. Check cancellation during long loops, including SHA/parser if needed.
3. [ ] Green tests + full suite; commit `feat(replay): compile explicitly retimed GPX paths`.

## A06. Regression, evidence, handoff

1. [ ] Replace obsolete starter test; verify `swift test --filter ReplayCoreTests` or individual class filters and `Scripts/test.sh`. Test malformed input corpus (nested extension, wrong namespace, empty track/segment, extra `<time>`, entity, truncated input, excessive nesting, duplicate points, Unicode names). Add a deterministic generated random geometry case and assert finite monotonic knots/exact endpoints. No production test calls a network, reads user files, sleeps for duration, or needs iOS.
2. [ ] Public API verification: `GPXImporter()` and `RecordedTrackCompiler()` compile against frozen protocols. Document parser restrictions and supported diagnostics in `docs/evidence/agent-01.md`, including test counts, commands, commit IDs and limitations. Agent 04 receives how to present invalid import vs valid-but-untimed, track vs waypoint selection and source gaps. Do not edit Agent 04 files.
3. [ ] Run `git diff --check` and inspect owned-file list. Check no `notImplemented` in ReplayCore production methods and no copied GPL source. `Scripts/build-ios.sh` if macOS available; otherwise mark NOT RUN, not failed/passed. Open draft PR with title `[Agent 01] GPX parser and replay compiler` and full evidence. Stop on your branch; never merge main.

**Completion gate G1:** Every offline acceptance test passes. Exact recorded duration/segment boundaries are demonstrated, generated timing is explicitly separate, parser rejects unsafe input, source digest correct, no user data/network. Actual device playback is Agent 03/04's gate and remains unproven by these tests.
