import Foundation
import LocationContracts

/// Narrow test-only synchronization for synchronous protocol fakes. Production state remains actor/MainActor isolated.
final class LockedBox<Value>: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Value

    init(_ value: Value) { self.value = value }

    func withValue<T>(_ body: (inout Value) -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return body(&value)
    }
}

actor AsyncGate {
    private var isOpen: Bool
    private var waiters: [CheckedContinuation<Void, Never>] = []

    init(open: Bool = false) { self.isOpen = open }

    func wait() async {
        if isOpen { return }
        await withCheckedContinuation { continuation in
            if isOpen {
                continuation.resume()
            } else {
                waiters.append(continuation)
            }
        }
    }

    func open() {
        isOpen = true
        let pending = waiters
        waiters.removeAll()
        pending.forEach { $0.resume() }
    }

    func close() { isOpen = false }
}


final class BlockingGate: @unchecked Sendable {
    private let semaphore = DispatchSemaphore(value: 0)
    private let enabled = LockedBox(true)

    func wait() {
        guard enabled.withValue({ $0 }) else { return }
        semaphore.wait()
    }

    func open() {
        let wasEnabled = enabled.withValue { value -> Bool in
            defer { value = false }
            return value
        }
        if wasEnabled { semaphore.signal() }
    }
}

actor FakeSession: SessionControlling {
    private var snapshotValue = SessionSnapshot()
    private var generation: UInt64 = 0
    private var holdCoordinates: [Coordinate] = []
    private var starts: [(timeline: Timeline, rate: Double)] = []
    private var pauseCount = 0
    private var resumeCount = 0
    private var confirmCount = 0
    private var stopCount = 0
    private var anchorCount = 0
    private var replacements: [(anchor: DrivingSpliceAnchor, suffix: TimelineLeg)] = []
    private var holdError: Error?
    private var startError: Error?
    private var resumeError: Error?
    private var confirmError: Error?
    private var anchorErrors: [Error] = []
    private var replacementErrors: [Error] = []
    private var stopOutcomeValue: StopOutcome = .previewStopped
    private var holdGate: AsyncGate?
    private var startGate: AsyncGate?
    private var snapshotGate: AsyncGate?
    private var snapshotCalls = 0
    private var nextAnchor: DrivingSpliceAnchor?

    func setSnapshot(_ snapshot: SessionSnapshot) { snapshotValue = snapshot }
    func setHoldError(_ error: Error?) { holdError = error }
    func setStartError(_ error: Error?) { startError = error }
    func setResumeError(_ error: Error?) { resumeError = error }
    func setConfirmError(_ error: Error?) { confirmError = error }
    func setStopOutcome(_ outcome: StopOutcome) { stopOutcomeValue = outcome }
    func setHoldGate(_ gate: AsyncGate?) { holdGate = gate }
    func setStartGate(_ gate: AsyncGate?) { startGate = gate }
    func setSnapshotGate(_ gate: AsyncGate?) { snapshotGate = gate }
    func snapshotCallCount() -> Int { snapshotCalls }
    func setAnchor(_ anchor: DrivingSpliceAnchor) { nextAnchor = anchor }
    func pushAnchorError(_ error: Error) { anchorErrors.append(error) }
    func pushReplacementError(_ error: Error) { replacementErrors.append(error) }

    func invocationCounts() -> (hold: Int, start: Int, pause: Int, resume: Int, confirm: Int, stop: Int, anchor: Int, replace: Int) {
        (holdCoordinates.count, starts.count, pauseCount, resumeCount, confirmCount, stopCount, anchorCount, replacements.count)
    }

    func recordedHoldCoordinates() -> [Coordinate] { holdCoordinates }
    func recordedStarts() -> [(timeline: Timeline, rate: Double)] { starts }
    func recordedReplacements() -> [(anchor: DrivingSpliceAnchor, suffix: TimelineLeg)] { replacements }

    func snapshot() async -> SessionSnapshot {
        snapshotCalls += 1
        let value = snapshotValue
        let gate = snapshotGate
        snapshotGate = nil
        if let gate { await gate.wait() }
        return value
    }

    func hold(_ coordinate: Coordinate) async throws {
        holdCoordinates.append(coordinate)
        if let holdGate { await holdGate.wait() }
        if let holdError { throw holdError }
        generation += 1
        snapshotValue = SessionSnapshot(phase: .holding, generation: generation, planned: fixtureFrame(coordinate: coordinate), isPreviewOnly: true)
    }

    func start(_ timeline: Timeline, playbackRate: Double) async throws {
        starts.append((timeline, playbackRate))
        if let startGate { await startGate.wait() }
        if let startError { throw startError }
        generation += 1
        snapshotValue = SessionSnapshot(phase: .running, generation: generation, timelineRevision: 1, planned: timeline.legs[0].frame(at: 0), isPreviewOnly: true)
    }

    func pause() async {
        pauseCount += 1
        snapshotValue.phaseIfAvailable(.paused)
    }

    func resume() async throws {
        resumeCount += 1
        if let resumeError { throw resumeError }
        snapshotValue.phaseIfAvailable(.running)
    }

    func confirmNextLeg() async throws {
        confirmCount += 1
        if let confirmError { throw confirmError }
        snapshotValue.phaseIfAvailable(.running)
    }

    func stopAndClear() async -> StopOutcome {
        stopCount += 1
        generation += 1
        let outcome = stopOutcomeValue
        switch outcome {
        case .unknown:
            snapshotValue = SessionSnapshot(phase: .unknown, generation: generation, isPreviewOnly: snapshotValue.isPreviewOnly, stopOutcome: outcome, message: "Stop state unknown")
        case .serviceAcknowledged, .previewStopped, .notActive:
            snapshotValue = SessionSnapshot(phase: .stopped, generation: generation, isPreviewOnly: snapshotValue.isPreviewOnly, stopOutcome: outcome)
        }
        return outcome
    }

    func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor {
        anchorCount += 1
        if !anchorErrors.isEmpty { throw anchorErrors.removeFirst() }
        if let nextAnchor { return nextAnchor }
        return DrivingSpliceAnchor(generation: generation, revision: snapshotValue.timelineRevision, frame: fixtureFrame(elapsed: 3, distance: 3))
    }

    func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {
        if !replacementErrors.isEmpty { throw replacementErrors.removeFirst() }
        replacements.append((anchor, suffix))
        snapshotValue = SessionSnapshot(phase: snapshotValue.phase, generation: snapshotValue.generation, timelineRevision: snapshotValue.timelineRevision + 1, legIndex: snapshotValue.legIndex, legElapsedSeconds: snapshotValue.legElapsedSeconds, planned: snapshotValue.planned, lastAcknowledgedCoordinate: snapshotValue.lastAcknowledgedCoordinate, lastAcknowledgedSequence: snapshotValue.lastAcknowledgedSequence, isPreviewOnly: snapshotValue.isPreviewOnly, stopOutcome: snapshotValue.stopOutcome, message: snapshotValue.message)
    }
}

private extension SessionSnapshot {
    mutating func phaseIfAvailable(_ phase: SessionPhase) {
        self = SessionSnapshot(phase: phase, generation: generation, timelineRevision: timelineRevision, legIndex: legIndex, legElapsedSeconds: legElapsedSeconds, planned: planned, lastAcknowledgedCoordinate: lastAcknowledgedCoordinate, lastAcknowledgedSequence: lastAcknowledgedSequence, isPreviewOnly: isPreviewOnly, stopOutcome: stopOutcome, message: message)
    }
}

final class FakeImporter: GPXImporting, @unchecked Sendable {
    private struct State {
        var result: Result<GPXDocument, Error> = .failure(TestFixtureError.noResponse)
        var data: [Data] = []
        var gate: BlockingGate?
    }
    private let state: LockedBox<State>

    init(result: Result<GPXDocument, Error> = .failure(TestFixtureError.noResponse)) {
        state = LockedBox(State(result: result))
    }

    func setResult(_ result: Result<GPXDocument, Error>) {
        state.withValue { $0.result = result }
    }

    func setGate(_ gate: BlockingGate?) {
        state.withValue { $0.gate = gate }
    }

    func parseCount() -> Int { state.withValue { $0.data.count } }
    func parsedData() -> [Data] { state.withValue { $0.data } }

    func parse(_ data: Data) throws -> GPXDocument {
        let (result, gate) = state.withValue { state -> (Result<GPXDocument, Error>, BlockingGate?) in
            state.data.append(data)
            return (state.result, state.gate)
        }
        gate?.wait()
        return try result.get()
    }
}

final class FakeReplayCompiler: RecordedTrackCompiling, @unchecked Sendable {
    private struct State {
        var recordedResult: Result<Timeline, Error> = .failure(TestFixtureError.noResponse)
        var dynamicResult: Result<Timeline, Error> = .failure(TestFixtureError.noResponse)
        var recordedCalls: [(track: GPXTrack, gapPolicy: GapPolicy)] = []
        var dynamicCalls: [(track: GPXTrack, speed: Double, gapPolicy: GapPolicy)] = []
        var gate: BlockingGate?
    }
    private let state = LockedBox(State())

    func setRecordedResult(_ result: Result<Timeline, Error>) { state.withValue { $0.recordedResult = result } }
    func setDynamicResult(_ result: Result<Timeline, Error>) { state.withValue { $0.dynamicResult = result } }
    func setGate(_ gate: BlockingGate?) { state.withValue { $0.gate = gate } }
    func recordedCalls() -> [(track: GPXTrack, gapPolicy: GapPolicy)] { state.withValue { $0.recordedCalls } }
    func dynamicCalls() -> [(track: GPXTrack, speed: Double, gapPolicy: GapPolicy)] { state.withValue { $0.dynamicCalls } }

    func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline {
        let (result, gate) = state.withValue { state -> (Result<Timeline, Error>, BlockingGate?) in
            state.recordedCalls.append((track, gapPolicy))
            return (state.recordedResult, state.gate)
        }
        gate?.wait()
        return try result.get()
    }

    func compileConstantSpeed(_ track: GPXTrack, metersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline {
        try compileDynamicSpeed(track, maximumMetersPerSecond: metersPerSecond, gapPolicy: gapPolicy)
    }

    func compileDynamicSpeed(_ track: GPXTrack, maximumMetersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline {
        let (result, gate) = state.withValue { state -> (Result<Timeline, Error>, BlockingGate?) in
            state.dynamicCalls.append((track, maximumMetersPerSecond, gapPolicy))
            return (state.dynamicResult, state.gate)
        }
        gate?.wait()
        return try result.get()
    }
}

final class FakeDrivingCompiler: DrivingCompiling, @unchecked Sendable {
    private struct State {
        var compileResult: Result<DrivingResult, Error> = .failure(TestFixtureError.noResponse)
        var remainingResult: Result<TimelineLeg, Error> = .failure(TestFixtureError.noResponse)
        var compileCalls: [(route: RoutePlan, profile: VehicleProfile)] = []
        var remainingCalls: [(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame)] = []
    }
    private let state = LockedBox(State())

    func setCompileResult(_ result: Result<DrivingResult, Error>) { state.withValue { $0.compileResult = result } }
    func setRemainingResult(_ result: Result<TimelineLeg, Error>) { state.withValue { $0.remainingResult = result } }
    func compileCalls() -> [(route: RoutePlan, profile: VehicleProfile)] { state.withValue { $0.compileCalls } }
    func remainingCalls() -> [(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame)] { state.withValue { $0.remainingCalls } }

    func compile(route: RoutePlan, profile: VehicleProfile) throws -> DrivingResult {
        let result = state.withValue { state -> Result<DrivingResult, Error> in
            state.compileCalls.append((route, profile))
            return state.compileResult
        }
        return try result.get()
    }

    func compileRemaining(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame) throws -> TimelineLeg {
        let result = state.withValue { state -> Result<TimelineLeg, Error> in
            state.remainingCalls.append((route, profile, anchor))
            return state.remainingResult
        }
        return try result.get()
    }
}

actor FakeRoutingProvider: RoutingProvider {
    private var responses: [Result<RoutePlan, Error>] = []
    private var requests: [RouteRequest] = []
    private var gate: AsyncGate?

    func pushResponse(_ result: Result<RoutePlan, Error>) { responses.append(result) }
    func setGate(_ gate: AsyncGate?) { self.gate = gate }
    func recordedRequests() -> [RouteRequest] { requests }
    func requestCount() -> Int { requests.count }

    func route(_ request: RouteRequest) async throws -> RoutePlan {
        requests.append(request)
        if let gate { await gate.wait() }
        guard !responses.isEmpty else { throw TestFixtureError.noResponse }
        return try responses.removeFirst().get()
    }
}

actor ManualMonotonicClock: MonotonicClock {
    private struct Waiter {
        let id: UInt64
        let deadline: UInt64
        let continuation: CheckedContinuation<Void, Error>
    }

    private var now: UInt64 = 0
    private var nextID: UInt64 = 0
    private var waiters: [Waiter] = []

    func nowNanoseconds() async -> UInt64 { now }

    func pendingDeadline() -> UInt64? {
        waiters.map(\.deadline).min()
    }

    func sleep(untilNanoseconds deadline: UInt64) async throws {
        if now >= deadline { return }
        let id = nextID
        nextID &+= 1
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                if now >= deadline {
                    continuation.resume()
                } else {
                    waiters.append(Waiter(id: id, deadline: deadline, continuation: continuation))
                }
            }
        } onCancel: {
            Task { await self.cancelWaiter(id: id) }
        }
    }

    private func cancelWaiter(id: UInt64) {
        guard let index = waiters.firstIndex(where: { $0.id == id }) else { return }
        let waiter = waiters.remove(at: index)
        waiter.continuation.resume(throwing: CancellationError())
    }

    func advance(by seconds: Double) {
        now &+= UInt64(seconds * 1_000_000_000)
        let ready = waiters.filter { $0.deadline <= now }
        waiters.removeAll { $0.deadline <= now }
        ready.forEach { $0.continuation.resume() }
    }
}
