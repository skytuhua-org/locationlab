import Foundation
import LocationContracts
import DeviceRuntime

enum RecordingBackendFailure: Error, Equatable, Sendable {
    case prepareFailed
    case setFailed
    case clearFailed
}

enum PrepareBehavior: Sendable {
    case succeed
    case fail(RecordingBackendFailure)
    case manual
}

enum SetBehavior: Sendable {
    case acknowledge(serviceAcknowledged: Bool)
    case wrongSequence
    case fail(RecordingBackendFailure)
    case manual
    case manualIgnoringCancellation
}

enum ClearBehavior: Sendable {
    case outcome(StopOutcome)
    case fail(RecordingBackendFailure)
    case manual
}

/// Controllable test backend. It records ordering and supports deterministic delayed/manual completion.
actor RecordingBackend: LocationBackend, BackendHealthReporting {
    enum Call: Equatable, Sendable {
        case prepare
        case set(sequence: UInt64, coordinate: Coordinate)
        case clear
        case disconnect
    }

    private struct PendingSet {
        let id: UUID
        let sequence: UInt64
        let box: CancellationContinuationBox<EmissionReceipt>
    }

    private struct PendingClear {
        let id: UUID
        let box: CancellationContinuationBox<StopOutcome>
    }

    private struct PendingPrepare {
        let id: UUID
        let box: CancellationContinuationBox<BackendCapabilities>
    }

    private var recordedCalls: [Call] = []
    private var capabilities = BackendCapabilities(canSetCoordinate: true, isPreviewOnly: false)
    private var prepareBehavior: PrepareBehavior = .succeed
    private var setBehavior: SetBehavior = .acknowledge(serviceAcknowledged: true)
    private var clearBehavior: ClearBehavior = .outcome(.serviceAcknowledged)
    private var operationClock: ManualClock?
    private var prepareDelayNanoseconds: UInt64 = 0
    private var setDelayNanoseconds: UInt64 = 0
    private var clearDelayNanoseconds: UInt64 = 0
    private var pendingSets: [PendingSet] = []
    private var pendingClears: [PendingClear] = []
    private var pendingPrepares: [PendingPrepare] = []
    private var inFlightWrites = 0
    private var maximumWrites = 0
    private var healthContinuation: AsyncStream<BackendHealthEvent>.Continuation?

    init(clock: ManualClock? = nil) {
        operationClock = clock
    }

    func configure(capabilities: BackendCapabilities? = nil,
                   prepare: PrepareBehavior? = nil,
                   set: SetBehavior? = nil,
                   clear: ClearBehavior? = nil,
                   prepareDelayNanoseconds: UInt64? = nil,
                   setDelayNanoseconds: UInt64? = nil,
                   clearDelayNanoseconds: UInt64? = nil) {
        if let capabilities { self.capabilities = capabilities }
        if let prepare { prepareBehavior = prepare }
        if let set { setBehavior = set }
        if let clear { clearBehavior = clear }
        if let prepareDelayNanoseconds { self.prepareDelayNanoseconds = prepareDelayNanoseconds }
        if let setDelayNanoseconds { self.setDelayNanoseconds = setDelayNanoseconds }
        if let clearDelayNanoseconds { self.clearDelayNanoseconds = clearDelayNanoseconds }
    }

    func prepare() async throws -> BackendCapabilities {
        recordedCalls.append(.prepare)
        try await delayIfNeeded(prepareDelayNanoseconds)
        switch prepareBehavior {
        case .succeed:
            return capabilities
        case .fail(let error):
            throw error
        case .manual:
            let id = UUID()
            let box = CancellationContinuationBox<BackendCapabilities>()
            return try await withTaskCancellationHandler {
                try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<BackendCapabilities, Error>) in
                    switch box.register(continuation) {
                    case .waiting:
                        enqueuePrepare(id: id, box: box)
                    case .alreadyCancelled:
                        continuation.resume(throwing: CancellationError())
                    }
                }
            } onCancel: {
                box.cancel()
                Task { await self.removePendingPrepare(id: id) }
            }
        }
    }

    func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        recordedCalls.append(.set(sequence: sequence, coordinate: coordinate))
        inFlightWrites += 1
        maximumWrites = max(maximumWrites, inFlightWrites)
        defer { inFlightWrites -= 1 }

        try await delayIfNeeded(setDelayNanoseconds)
        switch setBehavior {
        case .acknowledge(let acknowledged):
            return EmissionReceipt(sequence: sequence, serviceAcknowledged: acknowledged)
        case .wrongSequence:
            return EmissionReceipt(sequence: sequence &+ 1, serviceAcknowledged: true)
        case .fail(let error):
            throw error
        case .manual:
            let id = UUID()
            let box = CancellationContinuationBox<EmissionReceipt>()
            return try await withTaskCancellationHandler {
                try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<EmissionReceipt, Error>) in
                    switch box.register(continuation) {
                    case .waiting:
                        enqueueSet(id: id, sequence: sequence, box: box)
                    case .alreadyCancelled:
                        continuation.resume(throwing: CancellationError())
                    }
                }
            } onCancel: {
                box.cancel()
                Task { await self.removePendingSet(id: id) }
            }
        case .manualIgnoringCancellation:
            let box = CancellationContinuationBox<EmissionReceipt>()
            return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<EmissionReceipt, Error>) in
                if box.register(continuation) == .waiting {
                    enqueueSet(id: UUID(), sequence: sequence, box: box)
                } else {
                    continuation.resume(throwing: CancellationError())
                }
            }
        }
    }

    func clear() async throws -> StopOutcome {
        recordedCalls.append(.clear)
        try await delayIfNeeded(clearDelayNanoseconds)
        switch clearBehavior {
        case .outcome(let outcome):
            return outcome
        case .fail(let error):
            throw error
        case .manual:
            let id = UUID()
            let box = CancellationContinuationBox<StopOutcome>()
            return try await withTaskCancellationHandler {
                try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<StopOutcome, Error>) in
                    switch box.register(continuation) {
                    case .waiting:
                        enqueueClear(id: id, box: box)
                    case .alreadyCancelled:
                        continuation.resume(throwing: CancellationError())
                    }
                }
            } onCancel: {
                box.cancel()
                Task { await self.removePendingClear(id: id) }
            }
        }
    }

    func disconnect() async {
        recordedCalls.append(.disconnect)
    }

    func healthEvents() async -> AsyncStream<BackendHealthEvent> {
        let stream = AsyncStream.makeStream(of: BackendHealthEvent.self, bufferingPolicy: .bufferingNewest(1))
        healthContinuation?.finish()
        healthContinuation = stream.continuation
        return stream.stream
    }

    func emitHealthEvent(_ event: BackendHealthEvent) {
        healthContinuation?.yield(event)
    }

    private func storeHealthContinuation(_ continuation: AsyncStream<BackendHealthEvent>.Continuation) {
        healthContinuation = continuation
    }

    func calls() -> [Call] {
        recordedCalls
    }

    func callCount() -> Int {
        recordedCalls.count
    }

    func prepareCallCount() -> Int {
        recordedCalls.filter { $0 == .prepare }.count
    }

    func setCallCount() -> Int {
        recordedCalls.filter { if case .set = $0 { return true }; return false }.count
    }

    func clearCallCount() -> Int {
        recordedCalls.filter { $0 == .clear }.count
    }

    func disconnectCallCount() -> Int {
        recordedCalls.filter { $0 == .disconnect }.count
    }

    func setSequences() -> [UInt64] {
        recordedCalls.compactMap { if case .set(let sequence, _) = $0 { return sequence }; return nil }
    }

    func setCoordinates() -> [Coordinate] {
        recordedCalls.compactMap { if case .set(_, let coordinate) = $0 { return coordinate }; return nil }
    }

    func currentInFlightWrites() -> Int {
        inFlightWrites
    }

    func maximumInFlightWrites() -> Int {
        maximumWrites
    }

    func pendingSetCount() -> Int {
        pendingSets.count
    }

    func pendingClearCount() -> Int {
        pendingClears.count
    }

    func pendingPrepareCount() -> Int {
        pendingPrepares.count
    }

    func completeNextPrepare() -> Bool {
        while !pendingPrepares.isEmpty {
            let pending = pendingPrepares.removeFirst()
            if !pending.box.isFinished {
                pending.box.succeed(capabilities)
                return true
            }
        }
        return false
    }

    func failNextPrepare() -> Bool {
        while !pendingPrepares.isEmpty {
            let pending = pendingPrepares.removeFirst()
            if !pending.box.isFinished {
                pending.box.fail(RecordingBackendFailure.prepareFailed)
                return true
            }
        }
        return false
    }

    func completeNextSet(serviceAcknowledged: Bool = true) -> Bool {
        while !pendingSets.isEmpty {
            let pending = pendingSets.removeFirst()
            if !pending.box.isFinished {
                pending.box.succeed(EmissionReceipt(sequence: pending.sequence, serviceAcknowledged: serviceAcknowledged))
                return true
            }
        }
        return false
    }

    func failNextSet() -> Bool {
        while !pendingSets.isEmpty {
            let pending = pendingSets.removeFirst()
            if !pending.box.isFinished {
                pending.box.fail(RecordingBackendFailure.setFailed)
                return true
            }
        }
        return false
    }

    func completeNextClear(_ outcome: StopOutcome = .serviceAcknowledged) -> Bool {
        while !pendingClears.isEmpty {
            let pending = pendingClears.removeFirst()
            if !pending.box.isFinished {
                pending.box.succeed(outcome)
                return true
            }
        }
        return false
    }

    func failNextClear() -> Bool {
        while !pendingClears.isEmpty {
            let pending = pendingClears.removeFirst()
            if !pending.box.isFinished {
                pending.box.fail(RecordingBackendFailure.clearFailed)
                return true
            }
        }
        return false
    }

    private func delayIfNeeded(_ nanoseconds: UInt64) async throws {
        guard nanoseconds > 0, let operationClock else { return }
        let start = await operationClock.nowNanoseconds()
        let deadline = start.addingReportingOverflow(nanoseconds).partialValue
        try await operationClock.sleep(untilNanoseconds: deadline)
    }

    private func enqueuePrepare(id: UUID, box: CancellationContinuationBox<BackendCapabilities>) {
        if !box.isCancelled {
            pendingPrepares.append(PendingPrepare(id: id, box: box))
        }
    }

    private func enqueueSet(id: UUID, sequence: UInt64, box: CancellationContinuationBox<EmissionReceipt>) {
        if !box.isCancelled {
            pendingSets.append(PendingSet(id: id, sequence: sequence, box: box))
        }
    }

    private func enqueueClear(id: UUID, box: CancellationContinuationBox<StopOutcome>) {
        if !box.isCancelled {
            pendingClears.append(PendingClear(id: id, box: box))
        }
    }

    private func removePendingPrepare(id: UUID) {
        pendingPrepares.removeAll { $0.id == id }
    }

    private func removePendingSet(id: UUID) {
        pendingSets.removeAll { $0.id == id }
    }

    private func removePendingClear(id: UUID) {
        pendingClears.removeAll { $0.id == id }
    }
}
