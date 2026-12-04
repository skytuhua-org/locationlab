import Foundation
import LocationContracts

/// Test-only lock box: production code does not use this unchecked wrapper.
final class CancellationContinuationBox<Success: Sendable>: @unchecked Sendable {
    enum Registration: Equatable {
        case waiting
        case alreadyCancelled
    }

    private let lock = NSLock()
    private var continuation: CheckedContinuation<Success, Error>?
    private var finished = false
    private var cancelRequested = false

    func register(_ continuation: CheckedContinuation<Success, Error>) -> Registration {
        lock.lock()
        if cancelRequested {
            lock.unlock()
            return .alreadyCancelled
        }
        self.continuation = continuation
        lock.unlock()
        return .waiting
    }

    func cancel() {
        lock.lock()
        if finished {
            lock.unlock()
            return
        }
        cancelRequested = true
        guard let continuation else {
            lock.unlock()
            return
        }
        finished = true
        self.continuation = nil
        lock.unlock()
        continuation.resume(throwing: CancellationError())
    }

    func succeed(_ value: Success) {
        lock.lock()
        guard !finished, let continuation else {
            lock.unlock()
            return
        }
        finished = true
        self.continuation = nil
        lock.unlock()
        continuation.resume(returning: value)
    }

    func fail(_ error: Error) {
        lock.lock()
        guard !finished, let continuation else {
            lock.unlock()
            return
        }
        finished = true
        self.continuation = nil
        lock.unlock()
        continuation.resume(throwing: error)
    }

    var isCancelled: Bool {
        lock.lock()
        defer { lock.unlock() }
        return cancelRequested
    }

    var isFinished: Bool {
        lock.lock()
        defer { lock.unlock() }
        return finished
    }
}

func pumpUntil(_ condition: @escaping () async -> Bool, maxYields: Int = 2_000) async -> Bool {
    for _ in 0..<maxYields {
        if await condition() { return true }
        await Task.yield()
    }
    return await condition()
}
