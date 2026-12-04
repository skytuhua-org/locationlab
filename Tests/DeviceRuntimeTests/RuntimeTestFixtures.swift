import Foundation
import XCTest
import LocationContracts
import DeviceRuntime

func runtimeCoordinate(meters: Double = 0) throws -> Coordinate {
    try Coordinate(latitude: 37 + meters / 111_000, longitude: -122)
}

func runtimeFrame(elapsed: Double, meters: Double, speed: Double? = nil) throws -> PlaybackFrame {
    PlaybackFrame(
        elapsedSeconds: elapsed,
        coordinate: try runtimeCoordinate(meters: meters),
        distanceMeters: meters,
        modeledSpeedMPS: speed,
        modeledCourseDegrees: speed == nil ? nil : 0
    )
}

func runtimeLeg(duration: Double, distanceMeters: Double, includeSpeed: Bool = false) throws -> TimelineLeg {
    let speed = includeSpeed && duration > 0 ? distanceMeters / duration : nil
    return try TimelineLeg(knots: [
        try runtimeFrame(elapsed: 0, meters: 0, speed: speed),
        try runtimeFrame(elapsed: duration, meters: distanceMeters, speed: includeSpeed ? 0 : nil)
    ])
}

func runtimeTimeline(duration: Double = 600,
                     distanceMeters: Double = 6_000,
                     source: TimelineSource = .recordedGPX) throws -> Timeline {
    try Timeline(source: source, legs: [runtimeLeg(duration: duration, distanceMeters: distanceMeters, includeSpeed: source == .generatedDriving)])
}

func runtimeDrivingTimeline(duration: Double = 600, distanceMeters: Double = 6_000) throws -> Timeline {
    let speed = distanceMeters / duration
    let leg = try TimelineLeg(knots: [
        try runtimeFrame(elapsed: 0, meters: 0, speed: speed),
        try runtimeFrame(elapsed: duration, meters: distanceMeters, speed: 0)
    ])
    return try Timeline(source: .generatedDriving, legs: [leg])
}

func runtimeTwoLegTimeline(firstDuration: Double = 1, secondDuration: Double = 1) throws -> Timeline {
    let first = try runtimeLeg(duration: firstDuration, distanceMeters: 10)
    let secondStart = try runtimeFrame(elapsed: 0, meters: 0, speed: nil)
    let secondEnd = try runtimeFrame(elapsed: secondDuration, meters: 20, speed: nil)
    let second = try TimelineLeg(knots: [secondStart, secondEnd], sourceGapBeforeSeconds: 60)
    return try Timeline(source: .recordedGPX, legs: [first, second])
}

func expectAsyncThrows<T: Sendable>(_ operation: @escaping () async throws -> T,
                                    file: StaticString = #filePath,
                                    line: UInt = #line,
                                    verify: (Error) -> Void = { _ in }) async {
    do {
        _ = try await operation()
        XCTFail("expected error", file: file, line: line)
    } catch {
        verify(error)
    }
}

func startRuntimeWithManualTime(runner: SessionRunner,
                                backend: RecordingBackend,
                                clock: ManualClock,
                                timeline: Timeline,
                                playbackRate: Double = 1,
                                extraNanoseconds: UInt64 = 0) async throws {
    let start = Task { try await runner.start(timeline, playbackRate: playbackRate) }
    let firstWriteRegistered = await pumpUntil { await backend.setCallCount() == 1 }
    if !firstWriteRegistered {
        try await start.value
        return
    }
    if extraNanoseconds > 0 {
        try await clock.advance(by: extraNanoseconds)
    }
    try await start.value
}

func advanceAndSettle(clock: ManualClock, nanoseconds: UInt64) async throws {
    try await clock.advance(by: nanoseconds)
    for _ in 0..<50 { await Task.yield() }
}

func snapshotIsPhase(_ runner: SessionRunner, _ phase: SessionPhase) async -> Bool {
    await runner.snapshot().phase == phase
}

func assertBackendSetCount(_ backend: RecordingBackend, _ expected: Int, file: StaticString = #filePath, line: UInt = #line) async {
    let value = await backend.setCallCount()
    XCTAssertEqual(value, expected, file: file, line: line)
}

func assertBackendClearCount(_ backend: RecordingBackend, _ expected: Int, file: StaticString = #filePath, line: UInt = #line) async {
    let value = await backend.clearCallCount()
    XCTAssertEqual(value, expected, file: file, line: line)
}

func assertBackendPrepareCount(_ backend: RecordingBackend, _ expected: Int, file: StaticString = #filePath, line: UInt = #line) async {
    let value = await backend.prepareCallCount()
    XCTAssertEqual(value, expected, file: file, line: line)
}

func assertBackendDisconnectCount(_ backend: RecordingBackend, _ expected: Int, file: StaticString = #filePath, line: UInt = #line) async {
    let value = await backend.disconnectCallCount()
    XCTAssertEqual(value, expected, file: file, line: line)
}
