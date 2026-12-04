# Launch D: build, signing, QA and release engineering

Issue #13. Branch launch/04-release-engineering. Read [coordination](README.md), [readiness](../RELEASE-READINESS.md), [installation](../IOS-INSTALLATION.md), [security](../../SECURITY.md) and [dependency inventory](../third-party-notices.md). This is release engineering, not authorization to publish or bypass Apple review.

## Starting point

Current main baseline has 259 passing XCTest cases and both unsigned simulator targets build. No verified signed candidate, public distribution, native physical transport or live traffic is established. Existing project.yml generates the app, observer and UI-test targets. GitHub CI uses macOS with no credentials. The repository has no owner-selected license. Keep the existing required checks and branch protection.

Owned paths: Scripts/**, CI, release documentation and evidence. Coordinate project.yml/Package.swift, signing configuration and native dependency integration with maintainer and affected worker. C owns app source/assets and hosted tests; A owns native transport and observer; B owns provider work.

## D1. Reproducible simulator and platform checks

- [ ] Record macOS, Xcode, SDK, Swift, XcodeGen and simulator runtime on each candidate. Check the chosen toolchain supports intended OS. Keep project generated.
- [ ] Ensure `Scripts/test.sh`, Debug and Release unsigned simulator builds of both targets, and integrated `Scripts/test-ios-ci.sh` pass. Use a dedicated simulator, serialized UI tests and explicit failure if no runtime/test execution. Verify nonzero XCTest and UI test counts, not a green no-op command.
- [ ] Coordinate C's hosted test target and scheme wiring; run it on simulator. Do not silently disable or quarantine a failing UI test to achieve green status. Use synthetic data and no signing/traffic secrets in CI.
- [ ] Record exact workflow run/commit, check status, test counts and failures in `docs/evidence/launch-release.md`. Preserve existing required check names; changes to rulesets require owner authorization.

## D2. Signing and versioning

- [ ] Review [iOS installation](../IOS-INSTALLATION.md) with the owner and agree on development-signed first milestone. Verify exact team, registered bundle identifiers, OS compatibility and signing/provisioning locally; do not commit account-specific values.
- [ ] Coordinate version/build settings in project.yml: proposed marketing version 0.1.0, build 1 for initial development baseline; use unique incremented build number for each uploaded candidate if distribution is later approved. Verify actual generated Info.plist and app/observer identifier uniqueness. No release tag based on version settings alone.
- [ ] Install both signed development targets on an authorized iPhone. Record redacted install/launch result and signing method. This is installation evidence, not G5 or G6.
- [ ] For the approved distribution channel, build an exact clean candidate, inspect signing, entitlements, architecture, privacy manifests and bundle metadata. Archive and validate in Xcode only when eligibility is established. No auto-upload; no private certificates, keys or provisioning files in repo.

## D3. Distribution eligibility and product assets

- [ ] Confirm channel-specific Apple rules at time of release. For App Store Connect, current checked SDK minimum is Xcode 26/iOS 26 SDK since April 28, 2026; verify again. Review public API, completeness, background, privacy and third-party-content rules. A developer-only or private-service implementation is not presumed eligible. Record explicit owner decision and reviewer; if blocked, maintain authorized development-only scope or separately approve preview-only product.
- [ ] Inventory dependencies and transitive licenses, versions, notices and reproducible build inputs. Obtain owner-selected repository/binary license and contributor policy. Do not select a license on the owner's behalf.
- [ ] Prepare approved app icon, screenshots from actual candidate, accurate description, support/privacy URLs, data-handling disclosures and review notes. Inspect required privacy manifests/reason APIs based on actual dependencies. Never publish personal locations or credentials.
- [ ] Verify no DEBUG validation hooks or unapproved entitlements/features in a public Release binary. Verify visible disabled/unsupported modes match release scope. Review release notes and rollback steps.

## D4. Candidate review and release authorization (G8)

- [ ] Identify immutable SHA and exact signed artifact; collect integrated CI/UI/hosted evidence and matching physical device/provider evidence. Check [release gate table](../RELEASE-READINESS.md) and every intended feature claim.
- [ ] Run a fresh final regression on exact candidate, including startup/restore/unknown states and real-device support restrictions. Any required gate missing blocks the corresponding release claim. Document intentionally excluded features.
- [ ] Record version/build, toolchain, candidate SHA, artifact checksum, support matrix, privacy/licensing approval, known issues and recovery procedure in redacted release evidence.
- [ ] Owner explicitly approves channel, scope, artifact and publication. Only then may maintainer create a release tag, export/distribute an approved artifact or submit through authorized Apple tools. Do not attach development-signed or unsigned simulator builds as a general public IPA.
- [ ] Document rollback: halt distribution/rollout where supported, communicate known failure, preserve validated clear/recovery guidance, revert via reviewed PR and retest a new signed candidate with a new build number. Do not overwrite a released artifact or imply an installed app can always be downgraded.

Release engineering handoff is a reviewed readiness packet, not a fake release certificate. If signing, physical hardware, provider permission or distribution approval is missing, record BLOCKED.
