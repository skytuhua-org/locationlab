# Launch B routing evidence

Evidence date: December 4, 2026 UTC. Issue: [#11](https://github.com/skytuhua-org/locationlab/issues/11). Branch: `launch/02-routing`.

Validated implementation commit: `ab4280b0eb489baa691b15c3cdba64030645dd32` (`Cancel streaming request when response handling fails`). This evidence file is added in a following documentation-only commit, so the PR head SHA is newer; no behavior changes are required after the validated commit for the results below.

## Offline qualification results

| Command/check | Result | Evidence |
|---|---|---|
| New execution regression suite before the numeric repair | RED as intended | 8 tests executed; `testSuffixDeceleratesInsteadOfResetting` failed with `infeasibleAnchor` because roundoff at the mandatory final stop was compared as an absolute speed difference rather than a speed-squared tolerance |
| `swift test --filter DrivingExecutionRegressionTests` after repair | PASS | 8/8 tests, 0 failures |
| `swift test --filter DrivingCoreTests` after repair | PASS | 74/74 tests, 0 failures |
| `Scripts/test.sh` after repair and streaming cancellation hardening | PASS | 294/294 package XCTest cases, 0 failures |
| `git diff --check` | PASS | no whitespace errors |
| `Scripts/build-ios.sh` (Debug) | PASS | both LocationLab and LocationObserver built unsigned for iphonesimulator26.5 |
| `BUILD_CONFIGURATION=Release Scripts/build-ios.sh` | PASS | both LocationLab and LocationObserver built unsigned for iphonesimulator26.5 |
| Integrated main merge validation | PASS | after merging release-engineering main `a440f585e843cfaa369a9f68c84fdeb37e1e4644`, `RELEASE_SCRIPT_VALIDATION_OK` and `XCTEST_COUNT_OK label=Swift package XCTest executed=294 failures=0` |
| Live provider request | NOT RUN / BLOCKED | no owner-approved provider use, account, credential, budget, billing approval or regional validation |

## Required oracle coverage added or confirmed

- malformed `routes[0]` rejects even when a later alternative is valid;
- provider-distance mismatch uses geometric pace and emits the static mismatch warning;
- zero-distance dwell remains a single bounded stop and short spans between stops receive interior motion nodes;
- constant-acceleration interpolation matches the required known cell (`ds=3 m`, `v0=0`, `v1=3 m/s`: midpoint at 0.75 m and 1.5 m/s after 1 s);
- suffix planning preserves the supplied anchor speed and decelerates under bounded braking instead of resetting instantly to a lower traffic pace;
- infeasible anchors remain rejected;
- response accumulation stops at cap+1 before consuming the rest of an oversized stream;
- redirect completion forwards no request, so credentials are not forwarded to a second host;
- cancellation stops long grid construction;
- closure/request naming, signed-zero digest behavior and malformed alignment remain covered by the existing normalization/policy suites.

## Repair summary

`SpeedPlanner` now applies the execution specification's 1e-8 tolerance to speed-squared inequalities. Previously, exact-boundary suffix braking could produce a tiny positive final speed solely from floating-point roundoff and then reject the anchor as infeasible. The same squared tolerance is used for anchor feasibility and final acceleration/braking verification. No physical-speed constraint was relaxed beyond the specified roundoff tolerance.

`URLSessionHTTPClient` still uses an ephemeral HTTPS-only streaming transport with no retry or redirect following. Its byte accumulation is now a testable bounded helper. The regression coverage proves the cap is enforced before full accumulation, and response-handling failures now explicitly cancel the underlying streaming task so a rejected oversized/error response is abandoned rather than left consuming the body.

## Provider and release status

Provider approval remains **BLOCKED** exactly as documented in `docs/provider-policy-review.md`: no owner-approved terms decision, intended-use permission, credential placement, billing/rate approval, region coverage or attribution/retention authorization exists. No live request was made, no real provider response was read or stored, and no token appears in tests or evidence. Offline closure of these regressions supports G2/core qualification only; it does not close G7 live traffic.
