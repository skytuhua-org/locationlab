import Foundation
import LocationContracts

enum ManualClockError: Error, Equatable {
    case backwards
    case overflow
}

/// Deterministic monotonic clock used only by tests. It never waits in real time.
actor ManualClock: MonotonicClock {
    private struct Waiter {
        let deadline: UInt64
        let box: CancellationContinuationBox<Void>
    }

    private var currentTime: UInt64
    private var waiters: [UUID: Waiter] = [:]
    private var nowRequestsPaused = false
    private var nowWaiters: [UUID: CancellationContinuationBox<Void>] = [:]

    init(startingAtNanoseconds start: UInt64 = 0) {
        currentTime = start
    }

    func nowNanoseconds() async -> UInt64 {
        if nowRequestsPaused {
            try? await waitForNowResume()
        }
        return currentTime
    }

    func pauseNowRequests() {
        nowRequestsPaused = true
    }

    func resumeNowRequests() {
        nowRequestsPaused = false
        let waiting = nowWaiters
        nowWaiters.removeAll()
        for box in waiting.values { box.succeed(()) }
    }

    func nowWaiterCount() -> Int {
        nowWaiters.count
    }

    func sleep(untilNanoseconds deadline: UInt64) async throws {
        if Task.isCancelled { throw CancellationError() }
        if deadline <= currentTime { return }

        let id = UUID()
        let box = CancellationContinuationBox<Void>()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                switch box.register(continuation) {
                case .waiting:
                    registerWaiter(id: id, deadline: deadline, box: box)
                case .alreadyCancelled:
                    continuation.resume(throwing: CancellationError())
                }
            }
        } onCancel: {
            box.cancel()
            Task { await self.removeWaiter(id: id) }
        }
    }

    func advance(by nanoseconds: UInt64) throws {
        let result = currentTime.addingReportingOverflow(nanoseconds)
        guard !result.overflow else { throw ManualClockError.overflow }
        try advance(to: result.partialValue)
    }

    func advance(to target: UInt64) throws {
        guard target >= currentTime else { throw ManualClockError.backwards }
        currentTime = target
        let due = waiters.filter { $0.value.deadline <= target }
        for (id, waiter) in due {
            waiters.removeValue(forKey: id)
            waiter.box.succeed(())
        }
    }

    func waiterCount() -> Int {
        waiters.count
    }

    func registeredDeadlines() -> [UInt64] {
        waiters.values.map(\.deadline).sorted()
    }

    private func waitForNowResume() async throws {
        let id = UUID()
        let box = CancellationContinuationBox<Void>()
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                switch box.register(continuation) {
                case .waiting:
                    nowWaiters[id] = box
                case .alreadyCancelled:
                    continuation.resume(throwing: CancellationError())
                }
            }
        } onCancel: {
            box.cancel()
            Task { await self.removeNowWaiter(id: id) }
        }
    }

    private func removeNowWaiter(id: UUID) {
        nowWaiters.removeValue(forKey: id)
    }

    private func registerWaiter(id: UUID, deadline: UInt64, box: CancellationContinuationBox<Void>) {
        if box.isCancelled { return }
        if deadline <= currentTime {
            box.succeed(())
        } else {
            waiters[id] = Waiter(deadline: deadline, box: box)
        }
    }

    private func removeWaiter(id: UUID) {
        waiters.removeValue(forKey: id)
    }
}
