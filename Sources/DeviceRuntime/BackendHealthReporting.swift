import Foundation

public enum BackendHealthEvent: Equatable, Sendable {
    case connectionLost
    case stateUncertain
}

/// Optional module-owned capability for backends with reliable connection-loss reporting.
/// The stream is bounded by implementation convention to the newest event; events never mean recovery.
public protocol BackendHealthReporting: Sendable {
    func healthEvents() async -> AsyncStream<BackendHealthEvent>
}
