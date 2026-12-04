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
        XCTAssertEqual(
            try XCTUnwrap(timeline.legs[0].knots.first?.modeledSpeedMPS),
            start.distance(to: middle) / 10,
            accuracy: 0.000_001
        )
        XCTAssertEqual(
            try XCTUnwrap(timeline.legs[0].knots.last?.modeledSpeedMPS),
            middle.distance(to: end) / 15,
            accuracy: 0.000_001
        )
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
}
