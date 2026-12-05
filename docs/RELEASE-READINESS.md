# iOS launch readiness

Status updated December 5, 2026 UTC. This document is the source of truth for the next development phase. It supersedes launch-status statements in the archived scaffold and initial agent plans.

## Current baseline

- Repository: skytuhua-org/locationlab; protected main; four implementation PRs merged.
- Current main includes Apple MapKit street-following drive geometry, compact map-first controls, dynamic GPX speed/red-light-style synthetic stops, the persistent host-controlled transport helper, a token-authenticated iPhone-to-Mac relay control path and the local development-IPA packaging helper.
- Exact candidate CI evidence must be attached for the immutable release-candidate SHA. Do not rely on this document as a substitute for the candidate run.
- Product state: native SwiftUI preview, actual Swift core modules, Apple MapKit street-following drive geometry where available, deterministic synthetic routing in automated UI tests, preview backend by default, and an explicitly configured token-authenticated Mac host relay control path. Initial host-controlled hold, short GPX movement and short drive validation succeeded on one authorized physical iPhone; a user-visible Apple Maps check independently confirmed the held public test coordinate. Full observer-app Core Location metrics and lifecycle/background evidence are still missing.

## Release scope and gates

Use PASS only for the stated scope and exact tested revision. PARTIAL means some required evidence is missing. BLOCKED means an external prerequisite or implementation is absent. NOT RUN means no execution evidence. A green mock test cannot satisfy a physical or legal gate.

| Gate | Status | Required remaining evidence | Owner |
|---|---|---|---|
| G0 baseline | PASS on integrated baseline | rerun on each candidate SHA; preserve branch protection | maintainer/D |
| G1 GPX core | PASS offline | rerun fixture/security/timing tests on candidate | C |
| G2 drive core | PASS offline | rerun geometry, speed, closure and splice tests on candidate | B |
| G3 runtime core | PASS offline | rerun lifecycle/timeout/recovery tests; native transport separately G5 | A |
| G4 integrated preview | PASS offline/simulator only | rerun integrated simulator UI, hosted platform tests and unsigned builds on each candidate; no physical claim | C/D |
| G5 real set/hold/clear | PARTIAL on one authorized physical iPhone | observer-app Core Location metrics, post-clear independent recovery evidence, exact signed app/distribution scope | A |
| G6 physical movement/background | PARTIAL on one authorized physical iPhone | measured longer GPX/drive runs with observer metrics, pause/resume, interruption, lock/background, network-loss and restore scenarios | A/C |
| G7 live traffic | BLOCKED | provider permission, approved restricted credentials/budget, authorized regional test and refresh validation | B/C |
| G8 public release | BLOCKED | approved distribution channel, exact release artifact, all claims scoped to tested gates, license/privacy/security/review sign-off | D/owner |

For the first personal-development milestone, an owner may explicitly accept a limited scope (e.g. hold and local GPX on one validated hardware/OS combination, without live traffic estimation). Record excluded modes in UI and release notes. This does not satisfy G7 or certify broader release. Unsupported modes fail closed rather than silently reverting to a misleading live simulation.

## Distribution decision

The first practical target is **a development-signed build installed through Xcode on an iPhone owned/authorized by the operator**, controlled by the Mac host helper and independently observed where required. Do not assume an App Store app can set system-wide location through ordinary Core Location APIs. Initial host transport validation exists on one physical device, but it is controlled validation evidence only; do not claim broad supported-device compatibility until observer, lifecycle and exact-candidate evidence is complete.

TestFlight/App Store distribution is a separate product/policy gate, not the next automatic step after a simulator build. Apple requires public APIs used for their intended purposes, complete device-tested functionality and appropriate background services. If a proposed implementation depends on developer-only or private services or unapproved entitlements, do not submit or hide it. A genuinely preview-only public app is a different explicitly scoped product decision.

Apple sources checked December 3, 2026:
- [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/), especially 2.1, 2.5.1, 2.5.4, 2.5.19, 5.1 and 5.2.2.
- [SDK minimum requirements](https://developer.apple.com/support/upcoming-requirements/): since April 28, 2026, App Store Connect submissions require Xcode 26 or later and iOS 26 SDK or later. Recheck at submission time.
- [Developer Mode](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device).
- [App Store Connect workflow](https://developer.apple.com/help/app-store-connect/get-started/app-store-connect-workflow).

## Owner inputs (keep sensitive information out of GitHub)

| Input | Needed for |
|---|---|
| Authorized physical iPhone, exact iOS version/build and Mac/Xcode access | A, C, D |
| Apple developer team/signing availability and chosen distribution channel | A, D |
| Explicit approval of native development transport/dependency/entitlement scope | A |
| Provider terms/use permission, account/billing and restricted token delivery | B |
| Product name/icon, license/contributor policy, support contact/privacy disclosures | D |
| Target feature scope and written acceptance of any unsupported modes | maintainer |

Do not post Apple account information, team credentials, certificates, provisioning profiles, device IDs, pairing records, API tokens, raw GPS traces, private GPX or real provider responses in GitHub. Store only redacted aggregate evidence.

## Launch workstreams

- [A: Device validation](launch/01-device-validation.md), [#10](https://github.com/skytuhua-org/locationlab/issues/10)
- [B: Routing](launch/02-routing.md), [#11](https://github.com/skytuhua-org/locationlab/issues/11)
- [C: App integration](launch/03-app-integration.md), [#12](https://github.com/skytuhua-org/locationlab/issues/12)
- [D: Release engineering](launch/04-release-engineering.md), [#13](https://github.com/skytuhua-org/locationlab/issues/13)

See [coordination](launch/README.md) and [iOS runbook](IOS-INSTALLATION.md). These are the next-phase assignments, not tasks already completed.

## Release candidate checklist

- [ ] Accepted immutable commit; all required CI checks and integrated hosted/UI tests pass.
- [ ] Exact supported device/OS/build, signing and distribution scope recorded.
- [ ] No fake real-device or live-data labels; unavailable capabilities clearly disabled.
- [ ] Device transport and stop/clear/recovery independently validated for every claimed supported combination.
- [ ] Background/termination behavior characterized; no unsupported keepalive technique.
- [ ] Live routing permission and regional testing complete, or live mode visibly excluded.
- [ ] Privacy/disclosures, dependency inventory, license, security, app assets and version/build reviewed.
- [ ] Candidate archive, signing, entitlements and install test reviewed by owner; local sensitive artifacts kept private.
- [ ] Owner approves exact artifact, scope, release notes and distribution action.
- [ ] Release monitoring, known limitations and rollback procedure documented.

No check is complete just because a corresponding issue or plan exists. Record evidence URLs, SHA, commands, date, toolchain, result and reviewer for each checked item. A failed required gate blocks publication.
