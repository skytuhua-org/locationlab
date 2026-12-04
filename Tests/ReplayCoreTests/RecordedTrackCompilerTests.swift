import Foundation
import XCTest
import LocationContracts
@testable import ReplayCore

final class RecordedTrackCompilerTests: XCTestCase {
    private let compiler = RecordedTrackCompiler()

    func testTwentySecondDwellFixture() throws {
        let data = ReplayTestFixtures.fixtureData(named: "timed-dwell.gpx")
        let document = try GPXImporter().parse(data)
        let track = try XCTUnwrap(document.tracks.first)

        let timeline = try compiler.compile(track, gapPolicy: .pauseAtBoundary)

        XCTAssertEqual(timeline.source, .recordedGPX)
        XCTAssertEqual(timeline.legs.count, 1)
        XCTAssertEqual(timeline.durationSeconds, 20, accuracy: 0.000_001)
        let leg = timeline.legs[0]
        XCTAssertEqual(leg.frame(at: 0).coordinate, ReplayTestFixtures.coordinate(0, 0))
        XCTAssertEqual(leg.frame(at: 5).coordinate, ReplayTestFixtures.coordinate(0, 0))
        XCTAssertNil(leg.frame(at: 5).modeledSpeedMPS)
        XCTAssertTrue(leg.knots.allSatisfy { $0.modeledSpeedMPS == nil && $0.modeledCourseDegrees == nil })
        XCTAssertEqual(leg.frame(at: 10).coordinate, ReplayTestFixtures.coordinate(0, 0))
        let midpointDistance = leg.frame(at: 15).coordinate.distance(to: ReplayTestFixtures.coordinate(0, 0))
        XCTAssertEqual(midpointDistance, 55.597, accuracy: 0.2)
        XCTAssertEqual(leg.frame(at: 20).coordinate, ReplayTestFixtures.coordinate(0, 0.001))
    }

    func testDurationEqualsRecordedInterval() throws {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(100)),
            ReplayTestFixtures.point(0, 0.001, timestamp: ReplayTestFixtures.date(107)),
            ReplayTestFixtures.point(0, 0.002, timestamp: ReplayTestFixtures.date(119))
        ]])
        let timeline = try compiler.compile(track, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(timeline.durationSeconds, 19, accuracy: 0.000_001)
        XCTAssertEqual(timeline.legs[0].durationSeconds, 19, accuracy: 0.000_001)
    }

    func testIrregularTimestampsAndMidpoint() throws {
        let start = ReplayTestFixtures.coordinate(0, 0)
        let middle = ReplayTestFixtures.coordinate(0, 0.001)
        let end = ReplayTestFixtures.coordinate(0.001, 0.001)
        let track = ReplayTestFixtures.track(segments: [[
            GPXPoint(coordinate: start, timestamp: ReplayTestFixtures.date(0)),
            GPXPoint(coordinate: middle, timestamp: ReplayTestFixtures.date(10)),
            GPXPoint(coordinate: end, timestamp: ReplayTestFixtures.date(25))
        ]])

        let timeline = try compiler.compile(track, gapPolicy: .pauseAtBoundary)
        let frame = timeline.legs[0].frame(at: 5)

        XCTAssertEqual(frame.coordinate, start.interpolated(to: middle, fraction: 0.5))
        XCTAssertEqual(frame.distanceMeters, start.distance(to: middle) / 2, accuracy: 0.000_001)
        XCTAssertNil(timeline.legs[0].knots.first?.modeledSpeedMPS)
        XCTAssertNil(timeline.legs[0].knots.last?.modeledSpeedMPS)
        XCTAssertNil(frame.modeledSpeedMPS)
    }

    func testEqualTimeDuplicateCollapses() throws {
        let timestamp = ReplayTestFixtures.date(0)
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: timestamp),
            ReplayTestFixtures.point(0, 0, timestamp: timestamp),
            ReplayTestFixtures.point(0, 0.001, timestamp: ReplayTestFixtures.date(10))
        ]])
        let timeline = try compiler.compile(track, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(timeline.legs[0].knots.count, 2)
        XCTAssertEqual(timeline.durationSeconds, 10, accuracy: 0.000_001)
    }

    func testEqualTimeConflictRejected() {
        let timestamp = ReplayTestFixtures.date(0)
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: timestamp),
            ReplayTestFixtures.point(0, 0.001, timestamp: timestamp)
        ]])
        assertCompileError(track, expected: .equalTimeConflict)
    }

    func testDistinctSubnormalCoordinatesAtEqualTimeRejected() throws {
        let timestamp = ReplayTestFixtures.date(0)
        let close = try Coordinate(latitude: Double.leastNonzeroMagnitude, longitude: 0)
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: timestamp),
            GPXPoint(coordinate: close, timestamp: timestamp)
        ]])
        assertCompileError(track, expected: .equalTimeConflict)
    }

    func testBackwardsTimeRejected() {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(10)),
            ReplayTestFixtures.point(0, 0.001, timestamp: ReplayTestFixtures.date(0))
        ]])
        assertCompileError(track, expected: .nonMonotonicTimestamp)
    }

    func testMissingTimeRejected() {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0)),
            ReplayTestFixtures.point(0, 0.001)
        ]])
        assertCompileError(track, expected: .missingTimestamp)
    }

    func testSinglePointLeg() throws {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(2, 3, timestamp: ReplayTestFixtures.date(0))
        ]])
        let timeline = try compiler.compile(track, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(timeline.legs.count, 1)
        XCTAssertEqual(timeline.legs[0].knots.count, 1)
        XCTAssertEqual(timeline.durationSeconds, 0)
        XCTAssertEqual(timeline.legs[0].frame(at: 100).coordinate, ReplayTestFixtures.coordinate(2, 3))
    }

    func testSegmentBoundaryNoInventedDistance() throws {
        let first = [
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0)),
            ReplayTestFixtures.point(0, 0.001, timestamp: ReplayTestFixtures.date(20))
        ]
        let second = [
            ReplayTestFixtures.point(1, 1, timestamp: ReplayTestFixtures.date(70)),
            ReplayTestFixtures.point(1, 1.001, timestamp: ReplayTestFixtures.date(80))
        ]
        let track = ReplayTestFixtures.track(segments: [first, second])

        let timeline = try compiler.compile(track, gapPolicy: .pauseAtBoundary)

        XCTAssertEqual(timeline.legs.count, 2)
        XCTAssertEqual(timeline.legs[0].durationSeconds, 20, accuracy: 0.000_001)
        XCTAssertEqual(timeline.legs[1].durationSeconds, 10, accuracy: 0.000_001)
        XCTAssertEqual(try XCTUnwrap(timeline.legs[1].sourceGapBeforeSeconds), 50, accuracy: 0.000_001)
        XCTAssertEqual(timeline.durationSeconds, 30, accuracy: 0.000_001)
        let firstDistance = try XCTUnwrap(timeline.legs[0].knots.last).distanceMeters
        XCTAssertEqual(timeline.legs[1].knots[0].distanceMeters, firstDistance, accuracy: 0.000_001)
        let secondLength = timeline.legs[1].knots[1].distanceMeters - timeline.legs[1].knots[0].distanceMeters
        XCTAssertEqual(secondLength, ReplayTestFixtures.coordinate(1, 1).distance(to: ReplayTestFixtures.coordinate(1, 1.001)), accuracy: 0.000_001)
    }

    func testRejectPolicy() throws {
        let segment = [ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0))]
        let track = ReplayTestFixtures.track(segments: [segment, segment])
        assertCompileError(track, expected: .multipleSegments, gapPolicy: .reject)
        XCTAssertNoThrow(try compiler.compile(
            ReplayTestFixtures.track(segments: [segment]),
            gapPolicy: .reject
        ))
    }

    func testNegativeBoundaryGapRejected() {
        let first = [ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(70))]
        let second = [ReplayTestFixtures.point(1, 1, timestamp: ReplayTestFixtures.date(20))]
        let track = ReplayTestFixtures.track(segments: [first, second])
        assertCompileError(track, expected: .nonMonotonicTimestamp)
    }

    func testExtremeJumpRejected() {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0)),
            ReplayTestFixtures.point(0, 0.01, timestamp: ReplayTestFixtures.date(1))
        ]])
        assertCompileError(track, expected: .extremeJump)
    }

    func testAntimeridianInterpolation() throws {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 179.9, timestamp: ReplayTestFixtures.date(0)),
            ReplayTestFixtures.point(0, -179.9, timestamp: ReplayTestFixtures.date(1000))
        ]])
        let timeline = try compiler.compile(track, gapPolicy: .pauseAtBoundary)
        let frame = timeline.legs[0].frame(at: 500)
        XCTAssertEqual(frame.coordinate.latitude, 0, accuracy: 0.000_001)
        XCTAssertGreaterThan(abs(frame.coordinate.longitude), 179.9)
        XCTAssertEqual(timeline.legs[0].frame(at: 1000).coordinate, ReplayTestFixtures.coordinate(0, -179.9))
    }

    func testAntipodalIntervalRejected() {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0)),
            ReplayTestFixtures.point(0, 180, timestamp: ReplayTestFixtures.date(300000))
        ]])
        assertCompileError(track, expected: .invalidTrack)
    }

    func testEmptySegmentRejected() {
        let track = ReplayTestFixtures.track(segments: [[]])
        assertCompileError(track, expected: .invalidTrack)
    }

    func testSourceUnchanged() throws {
        let track = ReplayTestFixtures.track(name: "unchanged", segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0), elevationMeters: 3),
            ReplayTestFixtures.point(0, 0.001, timestamp: ReplayTestFixtures.date(10), elevationMeters: 4)
        ]])
        let original = track
        _ = try compiler.compile(track, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(track, original)
    }

    func testUntimedConstantSpeed() throws {
        let start = ReplayTestFixtures.coordinate(0, 0)
        let end = ReplayTestFixtures.coordinate(0, 0.001)
        let track = ReplayTestFixtures.track(segments: [[
            GPXPoint(coordinate: start),
            GPXPoint(coordinate: end)
        ]])

        let timeline = try compiler.compileConstantSpeed(track, metersPerSecond: 10, gapPolicy: .pauseAtBoundary)

        XCTAssertEqual(timeline.source, .generatedGPX)
        XCTAssertEqual(timeline.legs.count, 1)
        XCTAssertEqual(timeline.durationSeconds, start.distance(to: end) / 10, accuracy: 0.000_001)
        XCTAssertEqual(timeline.legs[0].knots.count, 2)
        XCTAssertEqual(timeline.legs[0].knots[0].elapsedSeconds, 0)
        XCTAssertEqual(timeline.legs[0].knots[1].coordinate, end)
        XCTAssertEqual(timeline.legs[0].frame(at: timeline.durationSeconds).coordinate, end)
        XCTAssertEqual(try XCTUnwrap(timeline.legs[0].knots[0].modeledSpeedMPS), 10)
        XCTAssertEqual(try XCTUnwrap(timeline.legs[0].knots[0].modeledCourseDegrees), 90, accuracy: 0.000_001)
    }

    func testGeneratedDoesNotUseRecordedIntervals() throws {
        let start = ReplayTestFixtures.coordinate(0, 0)
        let end = ReplayTestFixtures.coordinate(0, 0.001)
        let track = ReplayTestFixtures.track(segments: [[
            GPXPoint(coordinate: start, timestamp: ReplayTestFixtures.date(0)),
            GPXPoint(coordinate: end, timestamp: ReplayTestFixtures.date(10_000))
        ]])

        let timeline = try compiler.compileConstantSpeed(track, metersPerSecond: 20, gapPolicy: .pauseAtBoundary)

        XCTAssertEqual(timeline.durationSeconds, start.distance(to: end) / 20, accuracy: 0.000_001)
        XCTAssertNotEqual(timeline.durationSeconds, 10_000)
    }

    func testZeroNegativeNaNAndExcessSpeedRejected() {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0),
            ReplayTestFixtures.point(0, 0.001)
        ]])
        for speed in [0.0, -1, .nan, .infinity, 100.000_001] {
            assertGeneratedError(track, speed: speed, expected: .invalidSpeed)
        }
        XCTAssertNoThrow(try compiler.compileConstantSpeed(track, metersPerSecond: 100, gapPolicy: .pauseAtBoundary))
    }

    func testDuplicateSpatialPointsAndSingleton() throws {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0),
            ReplayTestFixtures.point(0, 0),
            ReplayTestFixtures.point(0, 0.001),
            ReplayTestFixtures.point(0, 0.001)
        ]])
        let timeline = try compiler.compileConstantSpeed(track, metersPerSecond: 10, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(timeline.legs[0].knots.count, 2)
        XCTAssertLessThan(timeline.legs[0].knots[0].elapsedSeconds, timeline.legs[0].knots[1].elapsedSeconds)

        let singleton = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(2, 2),
            ReplayTestFixtures.point(2, 2)
        ]])
        let singletonTimeline = try compiler.compileConstantSpeed(singleton, metersPerSecond: 10, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(singletonTimeline.legs[0].knots.count, 1)
        XCTAssertEqual(singletonTimeline.durationSeconds, 0)
        XCTAssertEqual(singletonTimeline.legs[0].knots[0].distanceMeters, 0)
        XCTAssertEqual(singletonTimeline.legs[0].knots[0].modeledSpeedMPS, 0)
    }

    func testGeneratedSegmentGapNoBridge() throws {
        let first = [
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0)),
            ReplayTestFixtures.point(0, 0.001, timestamp: ReplayTestFixtures.date(20))
        ]
        let second = [
            ReplayTestFixtures.point(1, 1, timestamp: ReplayTestFixtures.date(70)),
            ReplayTestFixtures.point(1, 1.001, timestamp: ReplayTestFixtures.date(80))
        ]
        let track = ReplayTestFixtures.track(segments: [first, second])

        let timeline = try compiler.compileConstantSpeed(track, metersPerSecond: 10, gapPolicy: .pauseAtBoundary)

        XCTAssertEqual(timeline.legs.count, 2)
        XCTAssertEqual(try XCTUnwrap(timeline.legs[1].sourceGapBeforeSeconds), 50, accuracy: 0.000_001)
        let firstDistance = try XCTUnwrap(timeline.legs[0].knots.last).distanceMeters
        XCTAssertEqual(timeline.legs[1].knots[0].distanceMeters, firstDistance, accuracy: 0.000_001)
        let secondGeneratedLength = timeline.legs[1].knots[1].distanceMeters - timeline.legs[1].knots[0].distanceMeters
        XCTAssertEqual(
            secondGeneratedLength,
            ReplayTestFixtures.coordinate(1, 1).distance(to: ReplayTestFixtures.coordinate(1, 1.001)),
            accuracy: 0.000_001
        )
        XCTAssertEqual(
            timeline.durationSeconds,
            (first[0].coordinate.distance(to: first[1].coordinate)
                + second[0].coordinate.distance(to: second[1].coordinate)) / 10,
            accuracy: 0.000_001
        )
    }

    func testGeneratedNegativeOrMissingGapIsMetadataOnly() throws {
        let first = [ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(70))]
        let second = [ReplayTestFixtures.point(1, 1, timestamp: ReplayTestFixtures.date(20))]
        let track = ReplayTestFixtures.track(segments: [first, second])
        let timeline = try compiler.compileConstantSpeed(track, metersPerSecond: 10, gapPolicy: .pauseAtBoundary)
        XCTAssertNil(timeline.legs[1].sourceGapBeforeSeconds)
    }

    func testGeneratedRejectPolicy() {
        let segment = [ReplayTestFixtures.point(0, 0)]
        let track = ReplayTestFixtures.track(segments: [segment, segment])
        assertGeneratedError(track, speed: 10, expected: .multipleSegments, gapPolicy: .reject)
    }

    func testGeneratedSourceIsDistinct() throws {
        let track = ReplayTestFixtures.track(name: "generated", segments: [[
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0)),
            ReplayTestFixtures.point(0, 0.001, timestamp: ReplayTestFixtures.date(10))
        ]])
        let original = track
        let timeline = try compiler.compileConstantSpeed(track, metersPerSecond: 5, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(timeline.source, .generatedGPX)
        XCTAssertNotEqual(timeline.source, .recordedGPX)
        XCTAssertEqual(track, original)
    }

    func testDynamicSpeedSlowsTurningEdgesAndStopsAtSelectedSharpTurns() throws {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0),
            ReplayTestFixtures.point(0, 0.01),
            ReplayTestFixtures.point(0, 0.02),
            ReplayTestFixtures.point(0.001, 0.02),
            ReplayTestFixtures.point(0.001, 0.0202)
        ]])

        let timeline = try compiler.compileDynamicSpeed(track, maximumMetersPerSecond: 20, gapPolicy: .pauseAtBoundary)
        let knots = timeline.legs[0].knots
        let speeds = try knots.map { try XCTUnwrap($0.modeledSpeedMPS) }

        XCTAssertEqual(speeds[0], 20, accuracy: 0.000_001)
        XCTAssertLessThan(speeds[2], 8)
        XCTAssertLessThan(speeds[3], 8)
        XCTAssertTrue(speeds.allSatisfy { $0 >= 0 && $0 <= 20 })

        let originalCoordinates = track.segments[0].points.map(\.coordinate)
        XCTAssertEqual(knots.count, originalCoordinates.count + 1)
        let stopPairs = zip(knots, knots.dropFirst()).filter { first, second in
            first.coordinate == second.coordinate && first.distanceMeters == second.distanceMeters
        }
        XCTAssertEqual(stopPairs.count, 1)
        let stopPair = try XCTUnwrap(stopPairs.first)
        XCTAssertEqual(stopPair.0.coordinate, try Coordinate(latitude: 0, longitude: 0.02))
        XCTAssertEqual(stopPair.1.elapsedSeconds - stopPair.0.elapsedSeconds, 6, accuracy: 0.000_001)
        XCTAssertEqual(stopPair.0.modeledSpeedMPS, 0)
        XCTAssertEqual(stopPair.1.modeledSpeedMPS, 0)
        var compressedCoordinates: [Coordinate] = []
        for coordinate in knots.map(\.coordinate) where compressedCoordinates.last != coordinate {
            compressedCoordinates.append(coordinate)
        }
        XCTAssertEqual(compressedCoordinates, originalCoordinates)
    }

    func testDynamicSpeedDetectsCurvatureInDenseGPXSamples() throws {
        let radiusMeters = 500.0
        let curvedPoints = (0...18).map { step in
            let theta = Double(step) * 5 * .pi / 180
            let latitude = radiusMeters * (1 - cos(theta)) / Coordinate.earthRadiusMeters * 180 / .pi
            let longitude = radiusMeters * sin(theta) / Coordinate.earthRadiusMeters * 180 / .pi
            return ReplayTestFixtures.point(latitude, longitude)
        }
        let curvedTrack = ReplayTestFixtures.track(segments: [curvedPoints])
        let straightTrack = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0),
            ReplayTestFixtures.point(0, 0.004),
            ReplayTestFixtures.point(0, 0.008)
        ]])

        let curved = try compiler.compileDynamicSpeed(curvedTrack, maximumMetersPerSecond: 20, gapPolicy: .pauseAtBoundary)
        let straight = try compiler.compileDynamicSpeed(straightTrack, maximumMetersPerSecond: 20, gapPolicy: .pauseAtBoundary)
        let curvedMiddleSpeed = try XCTUnwrap(curved.legs[0].knots[9].modeledSpeedMPS)
        let straightSpeed = try XCTUnwrap(straight.legs[0].knots[0].modeledSpeedMPS)

        XCTAssertEqual(straightSpeed, 20, accuracy: 0.000_001)
        XCTAssertLessThan(curvedMiddleSpeed, straightSpeed)
    }

    func testDynamicSpeedEdgeTimesMatchAssignedGeometrySpeeds() throws {
        let track = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0),
            ReplayTestFixtures.point(0, 0.01),
            ReplayTestFixtures.point(0, 0.02),
            ReplayTestFixtures.point(0.001, 0.02)
        ]])

        let timeline = try compiler.compileDynamicSpeed(track, maximumMetersPerSecond: 20, gapPolicy: .pauseAtBoundary)
        let knots = timeline.legs[0].knots
        for index in 0..<(knots.count - 1) {
            let elapsed = knots[index + 1].elapsedSeconds - knots[index].elapsedSeconds
            let distance = knots[index + 1].distanceMeters - knots[index].distanceMeters
            let speed = try XCTUnwrap(knots[index].modeledSpeedMPS)
            guard distance > 0, speed > 0 else { continue }
            XCTAssertEqual(elapsed, distance / speed, accuracy: 0.000_001)
        }
    }

    func testDynamicSpeedRejectsInvalidMaximumAndPreservesSegmentBoundaries() throws {
        let first = [
            ReplayTestFixtures.point(0, 0, timestamp: ReplayTestFixtures.date(0)),
            ReplayTestFixtures.point(0, 0.001, timestamp: ReplayTestFixtures.date(20))
        ]
        let second = [
            ReplayTestFixtures.point(1, 1, timestamp: ReplayTestFixtures.date(70)),
            ReplayTestFixtures.point(1, 1.001, timestamp: ReplayTestFixtures.date(80))
        ]
        let track = ReplayTestFixtures.track(segments: [first, second])
        for speed in [0.0, -1, .nan, .infinity, 100.000_001] {
            XCTAssertThrowsError(try compiler.compileDynamicSpeed(track, maximumMetersPerSecond: speed, gapPolicy: .pauseAtBoundary)) { error in
                XCTAssertEqual(error as? ReplayError, .invalidSpeed)
            }
        }

        let timeline = try compiler.compileDynamicSpeed(track, maximumMetersPerSecond: 20, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(timeline.source, .generatedGPX)
        XCTAssertEqual(timeline.legs.count, 2)
        XCTAssertEqual(try XCTUnwrap(timeline.legs[1].sourceGapBeforeSeconds), 50, accuracy: 0.000_001)
        XCTAssertEqual(timeline.legs[1].knots[0].coordinate, second[0].coordinate)
    }

    func testCancellationDuringLargeCompilation() {
        let points = (0..<20_000).map {
            ReplayTestFixtures.point(0, Double($0) * 0.000_001)
        }
        let track = ReplayTestFixtures.track(segments: [points])
        XCTAssertThrowsError(try compiler.compileConstantSpeed(
            track,
            metersPerSecond: 10,
            gapPolicy: .pauseAtBoundary,
            cancellationProbe: { true }
        )) { error in
            XCTAssertEqual(error as? ReplayError, .cancelled)
        }
    }

    func testGeneratedEmptyAndAntipodalRejected() {
        assertGeneratedError(ReplayTestFixtures.track(segments: [[]]), speed: 10, expected: .invalidTrack)
        let antipodal = ReplayTestFixtures.track(segments: [[
            ReplayTestFixtures.point(0, 0),
            ReplayTestFixtures.point(0, 180)
        ]])
        assertGeneratedError(antipodal, speed: 10, expected: .invalidTrack)
    }

    func assertCompileError(
        _ track: GPXTrack,
        expected: ReplayError,
        gapPolicy: GapPolicy = .pauseAtBoundary,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        XCTAssertThrowsError(try compiler.compile(track, gapPolicy: gapPolicy), file: file, line: line) { error in
            XCTAssertEqual(error as? ReplayError, expected, file: file, line: line)
        }
    }

    func assertGeneratedError(
        _ track: GPXTrack,
        speed: Double,
        expected: ReplayError,
        gapPolicy: GapPolicy = .pauseAtBoundary,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        XCTAssertThrowsError(
            try compiler.compileConstantSpeed(track, metersPerSecond: speed, gapPolicy: gapPolicy),
            file: file,
            line: line
        ) { error in
            XCTAssertEqual(error as? ReplayError, expected, file: file, line: line)
        }
    }
}
