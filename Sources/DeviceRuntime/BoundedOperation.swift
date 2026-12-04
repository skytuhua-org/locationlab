import Foundation
import LocationContracts

private actor RaceFinish {
    private var claimed = false

    func claim() -> Bool {
        guard !claimed else { return false }
        claimed = true
        return true
    }
}

private actor RaceTasks {
    private var operationTask: Task<Void, Never>?
    private var timerTask: Task<Void, Never>?
    private var operationCancellationRequested = false
    private var timerCancellationRequested = false

    func setOperation(_ task: Task<Void, Never>) {
        operationTask = task
        if operationCancellationRequested { task.cancel() }
    }

    func setTimer(_ task: Task<Void, Never>) {
        timerTask = task
        if timerCancellationRequested { task.cancel() }
    }

    func cancelOperation() {
        operationCancellationRequested = true
        operationTask?.cancel()
    }

    func cancelTimer() {
        timerCancellationRequested = true
        timerTask?.cancel()
    }

    func cancelAll() {
        cancelOperation()
        cancelTimer()
    }
}

/// Races an operation against the injected monotonic clock. A timed-out operation is cancelled
/// and its backend/channel must be quarantined by the caller; this function does not reuse it.
func boundedOperation<Success: Sendable>(
    clock: any MonotonicClock,
    timeoutNanoseconds: UInt64,
    operation: @escaping @Sendable () async throws -> Success
) async throws -> Success {
    let start = await clock.nowNanoseconds()
    let deadline = SessionTiming.clampedAdd(start, timeoutNanoseconds)
    let finish = RaceFinish()
    let tasks = RaceTasks()

    return try await withTaskCancellationHandler {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Success, Error>) in
            let operationTask = Task {
                do {
                    let value = try await operation()
                    if await finish.claim() {
                        await tasks.cancelTimer()
                        continuation.resume(returning: value)
                    }
                } catch {
                    if await finish.claim() {
                        await tasks.cancelTimer()
                        continuation.resume(throwing: error)
                    }
                }
            }
            let timerTask = Task {
                do {
                    try await clock.sleep(untilNanoseconds: deadline)
                    if await finish.claim() {
                        await tasks.cancelOperation()
                        continuation.resume(throwing: ContractError.timedOut)
                    }
                } catch {
                    // Cancellation after a winner is normal and has no result.
                }
            }
            Task { await tasks.setOperation(operationTask) }
            Task { await tasks.setTimer(timerTask) }
        }
    } onCancel: {
        Task { await tasks.cancelAll() }
    }
}
