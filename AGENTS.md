# Agent operating contract

## Current phase

The initial implementation workstreams are merged on main. Read README.md, [release readiness](docs/RELEASE-READINESS.md), [launch coordination](docs/launch/README.md), the assigned launch plan, and docs/CONTRACTS.md plus the actual shared Swift sources. The original docs/PARALLEL-IMPLEMENTATION.md, PLAN-REVIEW.md, docs/agents/** and old evidence are historical/reference material, not new dispatch assignments. Their applicable contract and safety requirements remain in force.

| Worker | Branch | Assignment |
|---|---|---|
| A | launch/01-device-validation | [Device validation](docs/launch/01-device-validation.md) |
| B | launch/02-routing | [Routing](docs/launch/02-routing.md) |
| C | launch/03-app-integration | [App integration](docs/launch/03-app-integration.md) |
| D | launch/04-release-engineering | [Release engineering](docs/launch/04-release-engineering.md) |

## Authority and workflow

1. Use one separate worktree per assigned branch, four active implementation workers maximum. Check clean status, branch and accepted launch base before work. Update from accepted main by normal merge or fast-forward without resetting/overwriting existing work.
2. Read the owned-path table in launch coordination. No unowned-file edits, direct main push, force-push, branch reset, destructive cleanup or self-merge. Shared manifest, contracts, shared tests, project.yml, dependency pins, entitlements and release decisions require maintainer approval. Submit exact proposed diff, reason, affected consumers and tests for shared changes; maintainer lands and broadcasts revision.
3. Each task: failing regression where feasible, implementation, targeted tests with nonzero test count, full Scripts/test.sh, owned diff, commit and factual evidence. If a test cannot execute, state NOT RUN with reason. Never remove/skip assertions to obtain green status. Never infer native or provider success from fakes.
4. On macOS run Debug/Release simulator builds and applicable UI/hosted tests. CI uses synthetic data, no hardware/account/signing/provider credentials. Do not claim a simulator build is a signed IPA.
5. Keep preview default and real capabilities unavailable until explicitly authorized and validated. A development-only validation composition requires consent and must not bypass the production gate or appear in Release. C integrates A/B only after approved interfaces land. D qualifies the exact candidate; only maintainer merges.
6. Open a draft PR linked to assigned issue; record precise test commands/counts, exact SHA, changed APIs, external prerequisites and blocked gates. Stop at handoff, do not publish a release or launch extra workers.

## Code rules

Swift tools 6.0 and Swift 6 concurrency checking. Foundation-only shared contracts, SI units, WGS84 degrees in latitude/longitude order; explicitly convert provider longitude/latitude arrays. Immutable Sendable values and actors for mutable runtime state. No unchecked Sendable escape hatch on mutable production objects; justify narrowly scoped test-only use. No forced unwrap of untrusted input, swallowed errors that return fake success, arbitrary sleep as timeline authority, unbounded resources, or unredacted transport errors. Cap resources, cancel operations, preserve generation/revision/operation invariants, and test failures. No unapproved dependency or license change.

## Safety and privacy

Authorized device testing only. No jailbreak requirement, integrity-check circumvention, simulated-source suppression, deceptive presence claims, silent-audio/hidden background workaround or universal compatibility promise. Distinguish planned coordinates, service acknowledgements and independently observed samples. Uncertain clear requires explicit recovery, not replay of a prior coordinate. No live provider data or derived export without approved terms; never upload private GPX for exact replay. No hardcoded credentials, raw private traces, UDIDs, pairing records, signing materials or real provider responses in public GitHub. No release tag, upload or App Store claim until owner approves exact candidate and scope.
