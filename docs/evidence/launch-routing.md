# Launch B routing evidence

Evidence date: December 4, 2026 UTC. Issue: [#11](https://github.com/skytuhua-org/locationlab/issues/11). Branch: `launch/02-routing`.

Current integrated branch head before this final evidence update: `8ad97634fa6f59afe1b556f3a5dfecdc647d7ef4`, a normal merge of accepted main `7ea4b4cb69a7e97f32f25eff6a3ead6cae2dc1b1` into `launch/02-routing`. Accepted worktree base: `c58dae77e0aa08d87335b71542c982c43d4ba50b`. Compared with current main, the cumulative branch changes regression tests and owned routing documentation only; it does not change production behavior. This documentation commit follows the validated integrated head and does not change behavior.

Earlier merged qualification evidence remains relevant below; it validated commit `ab4280b0eb489baa691b15c3cdba64030645dd32` and PR [#20](https://github.com/skytuhua-org/locationlab/pull/20).

## Current offline qualification results

| Command/check | Result | Evidence |
|---|---|---|
| Baseline `Scripts/test.sh` before follow-up changes | PASS | 301/301 package XCTest cases, 0 failures |
| Incident oracle correction before finalization | RED then GREEN | `testOpenIncidentDoesNotRejectRoute` failed against an overstrict all-incident rejection during review, then passed after restoring the execution specification behavior: closures and closed incidents reject; open incidents do not by themselves make a route unusable |
| `swift test --filter DrivingExecutionRegressionTests` after repair | PASS | 13/13 tests, 0 failures |
| `swift test --filter DrivingCoreTests` after repair | PASS | 79/79 tests, 0 failures |
| `Scripts/test.sh` after repair | PASS | 306/306 package XCTest cases, 0 failures |
| `swift test --filter RefreshCoordinatorTests` | PASS | 13/13 tests, 0 failures |
| `swift test --filter DrivingSpliceTests` | PASS | 13/13 tests, 0 failures |
| `git diff --check` | PASS | no whitespace errors |
| `Scripts/build-ios.sh` (Debug) | PASS | both app targets built unsigned/adhoc for iPhoneSimulator; artifact inspection passed |
| `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` | PASS | both app targets built unsigned/adhoc for iPhoneSimulator; artifact inspection passed |
| `Scripts/test-ios-ci.sh` | PASS | 26/26 integrated simulator UI/platform XCTest cases, 0 failures |
| `Scripts/test.sh` on integrated head `8ad97634fa6f59afe1b556f3a5dfecdc647d7ef4` | PASS | 308/308 package XCTest cases, 0 failures |
| `Scripts/build-ios.sh` (Debug) on integrated head | PASS | both app targets built unsigned/adhoc for iPhoneSimulator; artifact inspection passed |
| `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` on integrated head | PASS | both app targets built unsigned/adhoc for iPhoneSimulator; artifact inspection passed; no debug hooks |
| `Scripts/test-ios-ci.sh` on integrated head | PASS | 26/26 integrated simulator UI/platform XCTest cases, 0 failures |
| Live provider request | NOT RUN / BLOCKED | no owner-approved provider use, account, credential, budget, billing approval, intended-use permission or regional validation |

## Required oracle coverage added or confirmed

Current follow-up coverage:

- unexpected host/profile cannot be configured and therefore cannot receive a token;
- malformed or misaligned optional `speed`, `congestion` and `maxspeed` arrays reject instead of silently diverging from edge ordering;
- closures and closed incidents reject, while open incidents do not by themselves make a route unusable under the v1 execution specification;
- normalized zero-length edges compile to exactly one bounded dwell without duplicate stops or timeline reset;
- the committed synthetic fixture verifies original coordinate ordering, stable geometry identity and explicit estimated-traffic provenance.

Coverage confirmed from the merged Launch B/base suites:

- denied policy and missing credentials never issue requests;
- malformed first alternatives reject even when a later alternative is valid;
- invalid coordinates, missing mandatory speed/traffic fields, zero-length provider/geometry mismatches and malformed annotations reject;
- provider-distance mismatch uses geometric pace and emits the static mismatch warning;
- constant-acceleration interpolation matches the required known cell;
- suffix planning preserves the supplied anchor speed and decelerates under bounded braking; infeasible anchors reject;
- stale generation/revision, mismatched anchors and unusable splice proposals reject without mutating active playback;
- refresh waits for the configured interval, avoids catch-up bursts, preserves a safe stale estimate and exposes unavailable state when safety is uncertain;
- cancellation stops long grid construction and generation-aware refresh;
- response accumulation stops at cap+1, redirect completion forwards no request and provider errors do not leak credentials.

## Repair summary

`RouteNormalizer` incident behavior was reviewed against the mandatory execution specification. The cumulative branch preserves the specified behavior: closures and closed incidents reject because they cannot be represented safely in `RoutePlan`; open incidents do not reject by themselves. No live routing is enabled.

The earlier merged Launch B repair remains in force: `SpeedPlanner` applies the execution specification's 1e-8 tolerance to speed-squared inequalities, and `URLSessionHTTPClient` uses bounded streaming accumulation, no retry, no redirect following and explicit cancellation when response handling fails.

## Provider-policy and handoff status

`docs/provider-policy-review.md` now records the exact public Mapbox Product Terms copy reviewed (October 20, 2026, fetched 2026-12-04 UTC), clause-level blockers, technical rate limits, public pricing, geographic fallback behavior, token restrictions and the absence of owner approval. It does not authorize use.

Handoff to Launch C/release integration:

- approved provider composition inputs: **none**;
- production routing state: unavailable or synthetic only;
- visible provenance states already integrated: unavailable, synthetic, estimated with retrieval time, stale and modeled;
- traffic estimates are modeled/provider estimates, never physical observations;
- exact GPX replay must never call a routing provider;
- proposed refresh inputs, if live use is ever approved: HTTPS `api.mapbox.com`, approved driving profiles only, no redirect forwarding, no automatic retry, 120-second default refresh with a 60-second minimum and no catch-up burst;
- attribution, basemap, retention, export, credential, billing, regional coverage and automated-query permission remain unresolved owner decisions.

Provider approval remains **BLOCKED**. No live request was made, no real provider response was read or stored, and no token appears in tests or evidence. Offline closure of these regressions supports G2/core qualification only; it does not close G7 live traffic.
