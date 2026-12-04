# Dependency and license inventory

Integrated preview baseline 74f6faf: no third-party app source, binary frameworks, native device library or remote SwiftPM dependencies are bundled. Swift and Apple SDKs are platform/tooling dependencies. GitHub Actions checkout, macOS runner image and XcodeGen are build tooling; record actual versions/pins for a candidate.

DeviceServiceBackend exists but has no integrated native DeveloperTransport. Prior research identified jkcoxson/idevice as a possible MIT-licensed candidate (research anchor 49e95846aede47a819177fcd51fcfbf92f1087a1); this is not an approved or validated dependency pin. Anole and StikDebug remain research references; no GPL/AGPL source has been imported. Launch A must review the exact revision, transitive dependencies/licenses, native binary build provenance and supported interfaces before any integration. D verifies candidate inventory.

Provider adapters are not a grant of provider data rights. See [provider policy review](provider-policy-review.md).

Repository license: **owner decision required**. Public visibility does not authorize an assistant or contributors to select the author's license. Before inviting outside contributions or distributing a binary, establish the applicable source license, contributor terms, binary notices and third-party rights. Do not claim LocationLab itself is MIT-licensed merely because a proposed dependency is MIT.
