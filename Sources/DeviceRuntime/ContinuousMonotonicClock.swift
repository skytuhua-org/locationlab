import Foundation
import LocationContracts

/// Production monotonic clock backed by Swift ContinuousClock; never wall-clock Date.
public struct ContinuousMonotonicClock: MonotonicClock {
    private let clock: ContinuousClock
    private let origin: ContinuousClock.Instant

    public init() {
        let clock = ContinuousClock()
        self.clock = clock
        origin = clock.now
    }

    public func nowNanoseconds() async -> UInt64 {
        SessionTiming.nanoseconds(fromDuration: origin.duration(to: clock.now))
    }

    public func sleep(untilNanoseconds deadline: UInt64) async throws {
        let now = await nowNanoseconds()
        guard deadline > now else { return }
        guard let duration = SessionTiming.duration(forNanosecondsSinceOrigin: deadline) else {
            throw ContractError.invalidInput
        }
        try await clock.sleep(until: origin.advanced(by: duration), tolerance: nil)
    }
}
