# Agent 02 evidence: traffic-aware driving compilation

> **Phase 1 archived.** Historical agent report for the initial implementation. Subsequent maintainer corrections and integrated CI are recorded in [integrated-preview.md](integrated-preview.md). This report does not establish current release readiness.

Date: 2026-12-03  
Branch: `agent/02-driving-traffic`  
Required base: `eae97635ec80dadc64f5fc47480c6f1907b8df7a`

## Worktree and ownership verification

- `git branch --show-current` -> `agent/02-driving-traffic`
- `git merge-base origin/main HEAD` before starting -> `eae97635ec80dadc64f5fc47480c6f1907b8df7a`
- `git rev-parse HEAD` before starting -> `eae97635ec80dadc64f5fc47480c6f1907b8df7a`
- Initial `git status --short` -> clean
- Owned paths touched only: `Sources/DrivingCore/**`, `Tests/DrivingCoreTests/**`, `Fixtures/Routes/**`, `docs/provider-policy-review.md`, `docs/evidence/agent-02.md`
- Unowned/shared files changed: none
- Extra implementation agents launched: none

## Commits

- `83abdde8edec4fa297ec03f5c910fe91539db92f` — `feat(driving): compile constrained traffic-aware routes`
- `cb9dc2d8ffcc4d46c1d7c8f21bd955ab38ec58a9` — `fix(driving): preserve provider provenance and timeout taxonomy`
- `fd44400d6a3b90d401159b6719b0ed4d9b6f475b` — initial evidence/provider documentation
- `7e7eea2b41b5bd8d6927864168127ae72e664ed9` — `fix(driving): harden transport and geometry edge cases`
- Evidence refresh commit: recorded in the branch tip after this file is updated.

## Commands and actual results

| Time/order | Command | Result |
|---|---|---|
| Baseline | `Scripts/test.sh` | PASS, 10 tests, 0 failures |
| Red | `swift test --filter DrivingCoreTests` | FAIL to compile as expected before implementation; missing `DrivingError`, `DrivingWarning`, `MapboxConfiguration`, `MapboxRoutingProvider` |
| Green after implementation | `swift test --filter DrivingCoreTests` | PASS, 62 selected tests, 0 failures |
| Final full package | `Scripts/test.sh` | PASS, 71 tests, 0 failures; Swift Testing runner also passed with 0 additional tests |
| Whitespace | `git diff --check` | PASS, exit 0, no output |
| iOS unsigned build | `Scripts/build-ios.sh` | PASS, Xcode project generated with XcodeGen 2.49.0 and both simulator app targets built; `** BUILD SUCCEEDED **` |
| iOS UI tests | `SIMULATOR_ID=<uuid> Scripts/test-ios.sh` | NOT RUN; Agent 04 owns UI/integration evidence and no Agent 02 UI behavior exists |
| Live provider request | none | NOT RUN / BLOCKED; no owner authorization or credential |
| Physical/background playback | none | NOT RUN / BLOCKED; hardware and runtime evidence belong to gated Agents 03/04 work |

## Task status

| Task | Status | Evidence |
|---|---|---|
| B01 route validation and stable geometry identity | COMPLETE | `RouteValidator`, deterministic FNV-1a `RouteGeometryVersion`, 22 normalization/validation tests including golden digest, duplicate vertices, negative zero, malformed legs/ranges/numeric fields, antipodal/empty/zero-distance/unauthorized routes |
| B02 fixture normalization and transport boundary | COMPLETE | Mapbox-Directions-like offline DTO, lon/lat conversion, two-leg boundary alignment, mph/km/h conversion, unknown speed handling, exact annotation lengths, malformed/no-route/oversize rejection, bounded streaming HTTP abstraction |
| B03 policy-gated provider implementation | COMPLETE OFFLINE; ACTIVATION BLOCKED | Zero requests when unauthorized or credential absent, HTTPS/query construction with fake client, status/cancellation/timeout mapping, token-free static errors. Real use remains NOT APPROVED in `docs/provider-policy-review.md` |
| B04 distance grid, congestion and constrained speeds | COMPLETE | Original vertices preserved, <=5 m grid intervals, duplicate-edge dwell, per-edge traffic pace, hard speed limits, acceleration/braking verification, planar curvature approximation, long synthetic stress route |
| B05 timeline integration and numerical invariants | COMPLETE | Dense <=0.25 s moving-cell knots, strict time ordering, endpoint exactness, kinematic trapezoid checks, dwell counted once, deterministic output, provider ETA warning without forcing ETA |
| B06 continuity-preserving suffix | COMPLETE | Exact anchor coordinate/distance/speed, absolute remaining distance, same destination, off-path/past-end/missing-speed/infeasible-anchor rejection, gradual braking into slower traffic, deterministic output |
| B07 evidence and live activation gate | COMPLETE OFFLINE; G7 BLOCKED | Evidence recorded here; synthetic fixtures added; production default remains `UnavailableRoutingProvider`; no token, private trace, raw provider response, live request, or unsupported live-traffic claim |

## Implemented public API

- `DrivingCompiler: DrivingCompiling`
  - `compile(route:profile:) -> DrivingResult`
  - `compileRemaining(route:profile:anchor:) -> TimelineLeg`
- `UnavailableRoutingProvider` remains public and fail-closed.
- `RouteValidator.validate(_:) -> PathGeometry`
- `RouteGeometryVersion.digest(for:) -> String` (deterministic identity hint only; callers still compare exact vertices before splice)
- `RouteNormalizer.normalize(data:retrievedAt:policy:provenance:) -> RoutePlan`
- `HTTPClient`, `HTTPResponse`, `URLSessionHTTPClient`
- `MapboxConfiguration` and offline-testable `MapboxRoutingProvider`
- Static typed `DrivingError` cases and static coordinate-free `DrivingWarning` strings

## Numeric and geometry notes

- Provider coordinate arrays are decoded as `[longitude, latitude]`; contracts remain latitude-first.
- Geometry distances use the frozen spherical `PathGeometry`; no survey-grade or lane-level claim is made.
- Every original positive-edge endpoint is retained. Positive edges are subdivided into at least two intervals and intervals no longer than 5 m.
- Moving knots are emitted at most 0.25 s apart inside moving cells; exact cell and vertex boundaries are emitted.
- Acceleration and braking use constant-acceleration cell kinematics and the frozen profile constraints. Curvature is a conservative planar circumradius approximation; it is not lane-level behavior.
- Provider distance/geometry mismatch over 10% produces a warning and actual geometry remains authoritative. Missing timing produces a modeled-fallback warning. Generated duration is compared with provider ETA but never forced to match it.
- Positive-duration zero-length edges become dwell exactly once per annotated edge; zero-duration duplicates may collapse without creating motion.
- Planar local curvature calculations wrap longitude across the antimeridian before projecting; this remains an approximation, not geodetic lane geometry.

## Refresh handoff for Agents 03/04

1. Runtime owns generation/revision, pacing, monotonic playback and atomic splice validation.
2. App integration requests a future anchor (planned lead: 3 s), compares both geometry version and exact ordered vertices, and compiles the suffix off the main actor.
3. `compileRemaining` validates only the route and anchor it receives. It does not know the old route, does not mutate the existing timeline, does not schedule refreshes, and does not auto-reroute changed geometry.
4. GPX replay receives no traffic refresh.
5. Cancellation is a transport/provider boundary behavior; compiler work itself is synchronous and deterministic.

## Blocked gates and unsupported claims

- **G2 offline driving gate:** passes locally with synthetic data: 67/67 package tests.
- **G7 live routing gate:** BLOCKED. Missing explicit owner/provider authorization, account/terms approval, attribution and retention decisions, credential restrictions, regional coverage validation, pricing approval, and a redacted live smoke test.
- **Physical device/background playback:** BLOCKED and untouched. No hardware, pairing record, device injection, physical restoration, or background playback evidence exists here.
- No claim is made that live traffic works, that provider use is authorized, that a physical device accepted any coordinate, or that the preview represents observed device behavior.
