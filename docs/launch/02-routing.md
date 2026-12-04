# Launch B: approved real routing and traffic

Issue #11. Branch launch/02-routing. Read [coordination](README.md), [release gates](../RELEASE-READINESS.md), [provider gate](../provider-policy-review.md), [driving plan](../agents/02-driving-traffic.md) and [execution specification](../agents/02-driving-traffic-execution.md).

## Starting point

DrivingCompiler and geometry/speed/timeline validation are merged. MapboxRoutingProvider and RouteNormalizer exist, with HTTP transport and synthetic tests. The app's PreviewRoutingProvider creates a synthetic two-edge route; it does not query a provider. No approved account, token, terms decision or live regional response has been validated. Never label synthetic/model-only data live.

## B1. Provider approval and product contract

- [ ] Complete the decision table in `docs/provider-policy-review.md` with exact provider/product, reviewed terms URL/date/clauses, intended routing-derived simulation use, display/basemap/attribution, retention/export, region coverage, billing, rate limits and owner approval. A public API schema is not a content license. If intended use is not permitted, propose a permitted alternative; do not make live requests.
- [ ] Agree with C on visible provenance states: synthetic, authorized estimated traffic, stale estimate and unavailable. Do not imply traffic estimates are observations.
- [ ] Agree on token handling, approved HTTPS host/profile and budget. Credentials must be scoped and supplied locally/protected, never in source, tests, screenshots, logs, raw errors or public CI. No account purchase or paid request without approval.
- [ ] Evidence in `docs/evidence/launch-routing.md`; blocked approval leaves live activation disabled. Exact GPX replay never uses a route provider.

## B2. Adapter qualification

Owned files: `Sources/DrivingCore/MapboxRoutingProvider.swift`, `RouteNormalizer.swift`, existing HTTP client and compiler, `Tests/DrivingCoreTests/**`, synthetic route fixtures. Preserve frozen RoutingProvider and DrivingCompiler interfaces. If an alternate provider is approved, propose a module-owned adapter with the same contract before changes.

- [ ] Add failing offline regressions for denied policy, missing token, unexpected host/profile, HTTP non-success, cancellation, response size, missing/misaligned edge arrays, invalid coordinates, unsupported closures/incidents, zero-length edges and missing speed/traffic fields. Verify denied policy never issues a request.
- [ ] Verify normalized geometry, per-edge distance/duration/speed limit alignment, provenance and stable identity. Preserve original geometry ordering and explicit units. Never treat missing/invalid speed as measured traffic.
- [ ] Verify typed failures and redacted diagnostics; restrict network requests and avoid automatic retries that create a request storm.
- [ ] Run `swift test --filter DrivingCoreTests` and full package suite. No live requests in CI.
- [ ] Only after B1, perform a bounded authorized regional smoke test on owner-approved account. Keep raw response private; publish redacted status, normalized edge count, provenance, latency and attribution checks. Record unavailable regions explicitly.

## B3. Driving timing and refresh integration

- [ ] Use synthetic test routes containing highway/local segments, congestion transitions, corners, closure and malformed annotation cases. Assert finite monotonic timing, speed/acceleration/braking limits and endpoint invariants, not merely successful compilation.
- [ ] Verify traffic refresh produces a future splice anchor and valid suffix; stale revision/generation, mismatched anchor and unusable closure reject without mutating active route.
- [ ] Verify route recalculation cancellation and no request burst. Preserve previous authorized estimate with explicit stale label only when safe; otherwise make live timing unavailable and require user review.
- [ ] Hand C the approved provider composition inputs, capability/provenance rules, actual refresh limits and attribution/retention restrictions. Do not change UI or app composition yourself.
- [ ] Qualification: G7 requires permitted live use, authorized real-route test, redacted evidence of timing/refresh behavior and integrated UI labels. Offline tests close only the core scope.
