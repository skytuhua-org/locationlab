import Foundation
import AppModel
import DeviceRuntime
import LocationContracts

enum DeviceSessionComposition {
    /// Recovery-only construction for future approved device validation. An unreadable marker fails closed.
    static func makeRecoveryAwareRunner(clock: any MonotonicClock, backend: any LocationBackend, recoveryStore: any RecoveryMarkerPersisting) -> SessionRunner {
        let required = (try? recoveryStore.isRecoveryRequired()) ?? true
        return SessionRunner(clock: clock, backend: backend, recoveryRequired: required)
    }
}
