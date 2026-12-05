import Foundation
@preconcurrency import Network
import LocationContracts

final class ResumeGuard: @unchecked Sendable {
    private let lock = NSLock()
    private var resumed = false

    func claim() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !resumed else { return false }
        resumed = true
        return true
    }
}

extension NWConnection {
    func startAndWait(timeoutSeconds: TimeInterval? = nil) async throws {
        let guardBox = ResumeGuard()
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            if let timeoutSeconds {
                let item = DispatchWorkItem { [weak self] in
                    guard let self, guardBox.claim() else { return }
                    self.stateUpdateHandler = nil
                    self.cancel()
                    continuation.resume(throwing: ContractError.timedOut)
                }
                DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + timeoutSeconds, execute: item)
            }
            stateUpdateHandler = { state in
                switch state {
                case .ready:
                    if guardBox.claim() {
                        self.stateUpdateHandler = nil
                        continuation.resume()
                    }
                case .failed(let error):
                    if guardBox.claim() {
                        self.stateUpdateHandler = nil
                        continuation.resume(throwing: error)
                    }
                case .cancelled:
                    if guardBox.claim() {
                        self.stateUpdateHandler = nil
                        continuation.resume(throwing: NWError.posix(.ECONNABORTED))
                    }
                default:
                    break
                }
            }
            start(queue: .global(qos: .userInitiated))
        }
    }

    func sendData(_ data: Data, timeoutSeconds: TimeInterval? = nil) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            let guardBox = ResumeGuard()
            if let timeoutSeconds {
                let item = DispatchWorkItem { [weak self] in
                    guard let self, guardBox.claim() else { return }
                    self.cancel()
                    continuation.resume(throwing: ContractError.timedOut)
                }
                DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + timeoutSeconds, execute: item)
            }
            send(content: data, contentContext: .defaultMessage, isComplete: true, completion: .contentProcessed { error in
                guard guardBox.claim() else { return }
                if let error {
                    continuation.resume(throwing: error)
                } else {
                    continuation.resume()
                }
            })
        }
    }

    func receiveChunk(maximumLength: Int = 65_536, timeoutSeconds: TimeInterval? = nil) async throws -> Data {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
            let guardBox = ResumeGuard()
            if let timeoutSeconds {
                let item = DispatchWorkItem { [weak self] in
                    guard let self, guardBox.claim() else { return }
                    self.cancel()
                    continuation.resume(throwing: ContractError.timedOut)
                }
                DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + timeoutSeconds, execute: item)
            }
            receive(minimumIncompleteLength: 1, maximumLength: maximumLength) { data, _, isComplete, error in
                guard guardBox.claim() else { return }
                if let error {
                    continuation.resume(throwing: error)
                } else if let data, !data.isEmpty {
                    continuation.resume(returning: data)
                } else if isComplete {
                    continuation.resume(throwing: NWError.posix(.ECONNRESET))
                } else {
                    continuation.resume(throwing: NWError.posix(.EIO))
                }
            }
        }
    }
}

extension NWListener {
    func startAndWait() async throws {
        let guardBox = ResumeGuard()
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            stateUpdateHandler = { state in
                switch state {
                case .ready:
                    if guardBox.claim() {
                        self.stateUpdateHandler = nil
                        continuation.resume()
                    }
                case .failed(let error):
                    if guardBox.claim() {
                        self.stateUpdateHandler = nil
                        continuation.resume(throwing: error)
                    }
                case .cancelled:
                    if guardBox.claim() {
                        self.stateUpdateHandler = nil
                        continuation.resume(throwing: NWError.posix(.ECONNABORTED))
                    }
                default:
                    break
                }
            }
            start(queue: .global(qos: .userInitiated))
        }
    }
}
