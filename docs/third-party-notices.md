# Dependency and license inventory

Starter status: no third-party source code, binary frameworks, or remote SwiftPM dependencies are bundled. Swift and Apple system SDKs are tooling/platform dependencies. GitHub Actions checkout and XcodeGen are build tooling, not app code. Verify their pinned versions before release.

Current implementation status: no `idevice` bridge is integrated. `DeviceServiceBackend` is tested only against fake transports. Proposed app dependency: `jkcoxson/idevice` (MIT according to upstream research), research anchor `49e95846aede47a819177fcd51fcfbf92f1087a1`. Agent 03 must verify the exact integrated commit, all transitive licenses and notices, reproducible artifact construction, symbols, and platform support. The anchor is not a validated dependency pin. No GPL/AGPL project source has been imported; Anole and StikDebug are prior-art references only.

Repository license: OWNER DECISION REQUIRED. Public visibility is not permission to license the author's work on their behalf. No blanket open-source license has been added. Before distributing a binary or inviting third-party code contributions, choose a license and establish applicable contributor terms; do not claim MIT licensing merely because one proposed library is MIT.
