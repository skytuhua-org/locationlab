# Agent 02 execution specification: routing and driving

> **Phase 1 archived.** Historical initial-phase instructions, retained for provenance and applicable technical requirements. The four original implementation PRs have merged. Do not dispatch or republish from this archived plan; follow the current [release readiness](../RELEASE-READINESS.md) and launch workstreams instead.

**Applies to:** [02-driving-traffic.md](02-driving-traffic.md), tasks B01-B07.
**Goal:** Make route normalization, motion limits, traffic refresh and failure behavior implementable without inventing algorithms or provider permissions.
**Spec:** [plan review](../PLAN-REVIEW.md), [shared contracts](../CONTRACTS.md), and the original Agent 02 plan.
**Status:** Implementation requirements, not completed live traffic. The corrections below supersede ambiguous choices in the original plan; its other requirements remain.

## 1. Work sequence and exact boundaries

Implement B01 validation, B02 fixture normalization, B03 gated HTTP provider, B04 speed planning, B05 timeline integration, B06 suffix compilation, then B07 evidence. Each task requires red assertions, a filtered run that actually executes those tests, implementation, green filtered/full runs, and an owned-path commit.

Keep `DrivingCompiler.init()`, `compile(route:profile:)`, `compileRemaining(route:profile:anchor:)`, and `UnavailableRoutingProvider.init()` unchanged. `VehicleProfile()` is throwing: examples and callers must use `try VehicleProfile()`. Do not add routing calls to either compiler method.

Internal helper names and signatures to implement:

```swift
RouteValidator.validate(_ route: RoutePlan) throws -> PathGeometry
RouteNormalizer.normalize(data: Data, retrievedAt: Date,
                          policy: RouteContentPolicy) throws -> RoutePlan
RouteGeometryVersion.make(vertices: [Coordinate]) -> String
```

`RouteNormalizer` handles the single v1 driving-traffic response shape. It does not infer a profile from congestion values. A future nontraffic provider requires a separate explicit adapter rather than reusing this decoder and claiming live provenance.

## 2. B01-B03: normalization and transport decisions

### Stable identity

Use FNV-1a 64-bit, initial value 14695981039346656037, multiplier 1099511628211, wrapping multiplication. Feed an unsigned 64-bit vertex count in big-endian order, then each latitude and longitude's IEEE-754 Double bit pattern, also big-endian. Normalize either sign of zero to positive zero first. Render `fnv64-v1-` followed by exactly 16 lowercase hexadecimal digits. Empty input may have an identity but is still an invalid driving route. Identity is not authentication; compare exact vertex arrays before refresh.

### First route and annotation shape

Use `routes[0]` only. An invalid first route is an error; do not quietly choose a later alternative. Require response code `Ok`, GeoJSON LineString geometry, finite coordinates, and complete aligned distance/duration arrays. Unknown optional annotations remain unknown; do not manufacture speed limits. Reject a present optional array with the wrong length.

The request uses the driving-traffic profile, full GeoJSON geometry, and `distance,duration,speed,congestion,maxspeed,closure` annotations. Limit requests to 2...25 coordinates, including endpoints. This is a request-shape specification, not permission to activate the service.

Parse `legs[].closures` and any reported `incidents[].closed == true` before compiling. For v1, reject a response containing a reported closure instead of driving across it or treating it as ordinary slow traffic. The closure list is not an edge-length annotation array. Unknown fields may be ignored; malformed known fields reject. The normalizer must not silently discard closure evidence because the normalized v1 RoutePlan has no closure field.

These schema details were checked against the official [Mapbox Directions documentation](https://docs.mapbox.com/api/navigation/directions/) and [API overview](https://docs.mapbox.com/api/) during this audit. Request `closure` is singular; the route-leg response property is `closures`. Recheck supported fields before live activation. This check does not approve licensing, billing, geographic coverage or a live token.

### Resolve distance disagreement consistently

Let `g` be positive geometric edge length, `p` optional provider distance, and `t` optional duration. If t is supplied, require t > 0 for a moving edge.

- When p is positive and `abs(p-g)/g <= 0.10`, reference pace is p/t.
- When p is absent, zero on a moving edge, or differs by more than 10%, use g/t and emit one static distance-mismatch warning where appropriate.
- When t is absent, use the profile fallback and label the result modeled.
- A zero-geometric-length edge with positive t represents a dwell only when p is nil or zero. Contradictory positive p on that edge rejects rather than inventing travel.

The actual motion grid always uses g. The original B04 instruction to prefer any positive p/t is narrowed by the rule above. Never add another congestion delay on top of the chosen duration-derived pace.

### Bounded HTTP

Use a Sendable response value with statusCode and Data, rather than leaking a raw transport error into the app. HTTP client and configuration are module-owned. Constructor dependency injection must permit a fake client and fixed response-completion Date.

The production adapter must enforce a 20 MiB decompressed-body cap while receiving data, before accumulating more than cap + 1 bytes. Checking only after `URLSession.data(for:)` completes does not satisfy this requirement. Use a bounded streaming/delegate implementation, or leave the production transport explicitly unavailable until one is implemented. A fake-client-only adapter is not a completed HTTP adapter.

Use HTTPS, an explicit approved host, no disk cache, no credential persistence, no automatic retries, and reject all redirects in v1. Proposed limits: 15 seconds for request timeout and 20 seconds total resource deadline. Cancellation must close the request and discard its body. Never put the URL, token, response body, coordinate list or raw HTTP error in a public error message. A 429 response makes the current refresh fail visibly; it does not authorize a retry burst.

## 3. B04-B05: one deterministic motion algorithm

Construct the ordered distance grid with original vertices and <=5 m moving cells. Preserve a mapping to original edge indices. Each positive-length run between forced zero-speed nodes needs at least one interior node. If a short span would otherwise have a positive-distance 0-to-0 cell, insert its midpoint and rerun planning. Do this for spans between dwell/turn stops, not just the overall route. Enforce the knot cap before allocation and after subdivision.

Separate hard ceilings from soft traffic pace. Hard ceilings are profile maximum, known speed limit, curve approximation, dwell stops, and final stop. Soft pace is the duration-derived traffic reference. Treat curvature as a model of a mapped centerline, not proof of physically exact lane-level steering through a geometric kink.

Use the following procedure for both full routes and remaining suffixes:

1. Compute hard ceiling h[i] and soft pace p[i] at every node; final speed and dwell-node speed are zero.
2. Propagate the hard braking envelope backward: H[last] = h[last]; H[i] = min(h[i], sqrt(H[i+1]^2 + 2*b*ds[i])).
3. Set T[i] = min(p[i], H[i]); propagate T backward using the same braking relation. This anticipates future soft slowdowns.
4. Fix v[0] to zero for a full route, or to the exact supplied anchor speed for a suffix. Reject if that fixed speed exceeds H[0] beyond numeric tolerance.
5. For each next node, lower = sqrt(max(0, v[i-1]^2 - 2*b*ds)); upper = min(H[i], sqrt(v[i-1]^2 + 2*a*ds)); reject if lower > upper beyond tolerance. Choose v[i] = min(upper, max(T[i], lower)).
6. Verify every speed is finite/nonnegative and every acceleration, braking and hard-ceiling inequality holds. Never repair a real violation with a large epsilon. A slower traffic target may be exceeded temporarily only to preserve bounded braking from the fixed anchor.

This replaces the optional 'one approach' wording in B06. It preserves the initial speed rather than instantly forcing the car to a newly reduced traffic target. The final speed remains zero because the backward hard envelope makes that stopping condition reachable.

For each positive-distance cell, require v0+v1 > 0, compute dt = 2*ds/(v0+v1), and use constant-acceleration distance inside the cell. Emit <=0.25-second time subdivisions plus the exact cell endpoint. A dwell emits the same coordinate at later time and adds its duration once. Use actual remainder lengths and preserve exact original coordinates at vertices. Never integrate by simply adding one fixed distance for each timer callback.

## 4. B06: suffix input, tolerances and failure semantics

Require a finite anchor time/distance/speed, 0 < distance < totalMeters, and a coordinate within 0.01 m of the unchanged path at that absolute distance. Reject speed=nil and an anchor at or beyond the destination. Require positive anchor speed for v1 traffic refresh; a stopped/dwell anchor is not enough to identify remaining dwell time. Retry only after the caller obtains a moving anchor. Do not replay an already consumed dwell.

The first suffix knot is exactly the supplied coordinate and distance, at elapsed zero, with exactly the supplied speed. Every later knot uses absolute cumulative distance, not distance relative to the suffix. The final coordinate and distance equal the original destination and total distance. Preserve partial-edge annotations. The caller, not this compiler, proves unchanged original geometry using version plus exact vertices.

On infeasible hard limits, changed shape, closure, cancellation, oversized output or invalid anchor, throw a typed static error and return no partial suffix. The old session remains authoritative. Do not reset speed, silently snap the anchor, teleport, or change the destination.

## 5. Additional required test oracles

| Test | Required assertion |
|---|---|
| `testGeometryDigestByteOrderAndSignedZero` | Equivalent +0/-0 vertices produce the same version; reversed vertices differ; a golden digest is checked against a separately prepared vector. |
| `testInvalidFirstAlternativeIsNotSilentlySkipped` | A malformed routes[0] followed by a valid routes[1] still rejects. |
| `testClosureRequestAndResponseNamesDiffer` | Request contains closure; a fixture with legs[].closures is rejected before any timeline is returned. |
| `testDistanceMismatchUsesGeometricPace` | g=100, p=200, t=10 gives reference 10 m/s and a warning, not 20 m/s. |
| `testZeroDistanceDelayNotDoubleCounted` | A zero-distance, five-second dwell adds exactly five seconds once and forces zero speed. |
| `testShortSpanBetweenStopsGetsInteriorNode` | Two positive short spans separated by a dwell both produce positive finite travel time, not a 0-to-0 division. |
| `testKnownAccelerationCell` | ds=3 m, v0=0, v1=3 m/s yields dt=2 s; x(1)=0.75 m, speed(1)=1.5 m/s before dense interpolation. |
| `testSuffixDeceleratesInsteadOfResetting` | Anchor speed 20 m/s, first ds=5 m, b=2 and soft pace 5: next speed must be >=sqrt(380), not 5. Provide enough remaining road to stop. |
| `testInfeasibleAnchorIsRejected` | 20 m/s with b=2 and only 10 m to the mandatory final stop rejects; it does not teleport or overshoot. |
| `testResponseCapAppliedBeforeFullAccumulation` | A fake stream exceeds cap by one byte; consumer cancels and does not append the rest of the stream. |
| `testRedirectNeverForwardsCredential` | Redirect response triggers failure; the fake records no second-host request. |
| `testCancellationStopsLongGridBuild` | A canceled compilation returns cancelled before completing an intentionally large bounded fixture. |

Use 1e-8 for speed-squared inequality roundoff, 0.01 m for path/anchor comparisons, and the original <0.1 m dense-interpolation acceptance bound. Reject nonfinite values before doing arithmetic. Test caps before converting Double to Int.

## 6. Handoff and verification

Run `swift test --filter RouteNormalizationTests`, `swift test --filter RoutePolicyTests`, `swift test --filter DrivingCompilerTests`, `swift test --filter DrivingSuffixTests`, `Scripts/test.sh`, and `git diff --check`. Every filtered run must execute at least one test. Load invented fixtures from test-local Data or a #filePath-based repository-root helper; Bundle.module is unavailable without a separately approved manifest change.

Provide Agent 04 the geometry-version format, public optional-provider initializer signature actually implemented, static warning vocabulary, nil/unknown behavior, closure rejection, source provenance and authorization status. Provide Agent 03 the suffix invariants and exact first/last-knot tests. No token, raw provider response, or private location belongs in evidence. Passing synthetic tests completes only G2, not G7.
