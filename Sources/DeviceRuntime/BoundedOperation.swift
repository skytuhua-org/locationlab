import Foundation
import LocationContracts

private actor RaceOutcome<Success: Sendable> {
    private var continuation: CheckedContinuation<Success, Error>?
    private var result: Result<Success, Error>?

    func register(_ continuation: CheckedContinuation<Success, Error>) {
        if let result {
            continuation.resume(with: result)
        } else {
            self.continuation = continuation
        }
    }

    func finish(with result: Result<Success, Error>) {
        guard self.result == nil else { return }
        self.result = result
        guard let continuation else { return }
        self.continuation = nil
        continuation.resume(with: result)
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
    try Task.checkCancellation()
    let start = await clock.nowNanoseconds()
    try Task.checkCancellation()
    let deadline = SessionTiming.clampedAdd(start, timeoutNanoseconds)
    let outcome = RaceOutcome<Success>()
    let tasks = RaceTasks()

    return try await withTaskCancellationHandler {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Success, Error>) in
            Task { await outcome.register(continuation) }
            let operationTask = Task {
                do {
                    try Task.checkCancellation()
                    let value = try await operation()
                    let completedAt = await clock.nowNanoseconds()
                    if completedAt > deadline {
                        await outcome.finish(with: .failure(ContractError.timedOut))
                    } else {
                        await outcome.finish(with: .success(value))
                    }
                    await tasks.cancelTimer()
                } catch {
                    await outcome.finish(with: .failure(error))
                    await tasks.cancelTimer()
                }
            }
            let timerTask = Task {
                do {
                    try await clock.sleep(untilNanoseconds: deadline)
                    await outcome.finish(with: .failure(ContractError.timedOut))
                    await tasks.cancelOperation()
                } catch {
                    // Cancellation after a winner is normal and has no result.
                }
            }
            Task { await tasks.setOperation(operationTask) }
            Task { await tasks.setTimer(timerTask) }
        }
    } onCancel: {
        // Cancellation requests operation cancellation, but the original monotonic deadline
        // remains authoritative. The caller is entitled to learn whether the operation
        // acknowledged cancellation, succeeded, failed, or timed out.
        Task { await tasks.cancelOperation() }
    }
}
