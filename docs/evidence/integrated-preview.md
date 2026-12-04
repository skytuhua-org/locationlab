# Integrated preview evidence

Baseline main commit: [74f6faf0b75e915f1677446e55aa57e34b0ee833](https://github.com/skytuhua-org/locationlab/commit/74f6faf0b75e915f1677446e55aa57e34b0ee833). Verified December 3, 2026 local date.

| PR | Integrated scope |
|---|---|
| [#5](https://github.com/skytuhua-org/locationlab/pull/5) | plan corrections and execution specifications |
| [#7](https://github.com/skytuhua-org/locationlab/pull/7) | GPX importer/compiler with diagnostic/resource/dwell corrections |
| [#6](https://github.com/skytuhua-org/locationlab/pull/6) | driving core with closures, geometry, cancellation and suffix corrections |
| [#9](https://github.com/skytuhua-org/locationlab/pull/9) | runtime with serialized startup/boundary/stop, timeout and quarantine corrections |
| [#8](https://github.com/skytuhua-org/locationlab/pull/8) | concrete app composition, lifecycle/refresh fixes, integration tests |

Verified [integrated PR CI](https://github.com/skytuhua-org/locationlab/actions/runs/47276578366) and [merged main push CI](https://github.com/skytuhua-org/locationlab/actions/runs/47276972374): 259 XCTest cases, zero failures, unsigned simulator build succeeded for LocationLab and LocationObserver. Main remained protected.

This evidence qualifies offline GPX, driving and runtime core plus integrated package-level preview. It does not qualify post-integration simulator UI/hosted tests, signed installation, native location writes, physical observation, live traffic or distribution. The older agent reports describe their own pre-integration revisions and remain historical. Current launch gates and new evidence requirements are in [release readiness](../RELEASE-READINESS.md).
