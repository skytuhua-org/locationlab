# Changelog

## Unreleased: integrated preview (proposed version 0.1.0)

Baseline: [74f6faf](https://github.com/skytuhua-org/locationlab/commit/74f6faf0b75e915f1677446e55aa57e34b0ee833).

### Added

- Bounded local GPX parsing and deterministic recorded replay plus geometry-dependent dynamic generated replay compilation with synthetic red-light-style stops.
- Route normalization, speed/acceleration constraints, traffic estimate interfaces and future suffix compilation.
- Monotonic session control, ordered backend writes, timeout/quarantine handling and explicit clear/recovery outcomes.
- SwiftUI hold, GPX and synthetic drive workflows, observer target, and concrete core/runtime integration.
- Launch gate matrix, installation/signing runbook, four follow-up workstreams and release validation procedures.
- Release-engineering helpers for toolchain capture, deterministic derived-data paths, ephemeral dedicated UI-test simulators, nonzero multi-bundle XCTest validation, pinned XcodeGen installation, app-bundle metadata/debug-hook inspection and redacted release evidence.

### Validation

- Integrated main CI: 259 XCTest cases passed, zero failures; unsigned simulator builds succeeded for LocationLab and LocationObserver ([run 47276972374](https://github.com/skytuhua-org/locationlab/actions/runs/47276972374)).
- Release-engineering validation on the integrated launch branch passed 286/286 package XCTest locally and 22/22 serialized simulator UI plus hosted platform XCTest locally. After subsequent launch integration, merged Launch D head passed 307/307 package XCTest and 29/29 integrated simulator XCTest in CI; exact runs are recorded in `docs/evidence/launch-release.md` and PR #17.
- Native iPhone transport, signed-device installation, physical movement/background support, approved live provider activation and public distribution require separate evidence. Simulator validation does not certify device compatibility.

No release tag or distributable IPA has been produced. The version number is a development baseline, not a public release announcement.
