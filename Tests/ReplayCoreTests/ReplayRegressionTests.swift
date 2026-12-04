import Foundation
import XCTest
import LocationContracts
@testable import ReplayCore

final class ReplayRegressionTests: XCTestCase {
    func testMalformedInputCorpus() throws {
        let nestedExtension = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg><trkpt lat="1" lon="2"><extensions><trkpt lat="9" lon="9" /></extensions></trkpt></trkseg></trk>
        """)
        let extensionDocument = try GPXImporter().parse(ReplayTestFixtures.data(nestedExtension))
        XCTAssertEqual(extensionDocument.tracks[0].segments[0].points.count, 1)
        XCTAssertEqual(extensionDocument.tracks[0].segments[0].points[0].coordinate, ReplayTestFixtures.coordinate(1, 2))

        let wrongNamespace = "<gpx version=\"1.1\" xmlns=\"urn:wrong\"></gpx>"
        assertError(wrongNamespace, expected: .invalidStructure)

        let extraTime = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg><trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time><time>2000-01-01T00:00:01Z</time></trkpt></trkseg></trk>
        """)
        assertError(extraTime, expected: .invalidStructure)

        let entity = "<?xml version=\"1.0\"?><!DOCTYPE gpx [<!ENTITY x \"y\">]><gpx version=\"1.1\"></gpx>"
        assertError(entity, expected: .unsafeXML)

        let truncated = "<?xml version=\"1.0\"?><gpx version=\"1.1\"><trk>"
        assertError(truncated, expected: .malformedXML)

        let open = String(repeating: "<x>", count: GPXImporter.maximumXMLDepth)
        let close = String(repeating: "</x>", count: GPXImporter.maximumXMLDepth)
        assertError(ReplayTestFixtures.xmlDocument(body: "<extensions>\(open)\(close)</extensions>"), expected: .resourceLimit)
    }

    func testEmptyTrackAndEmptySegmentImportAndCompileBehavior() throws {
        let emptyTrackXML = ReplayTestFixtures.xmlDocument(body: "<trk><name>empty</name></trk>")
        let emptyTrackDocument = try GPXImporter().parse(ReplayTestFixtures.data(emptyTrackXML))
        XCTAssertEqual(emptyTrackDocument.tracks.count, 1)
        XCTAssertEqual(emptyTrackDocument.tracks[0].segments, [])
        XCTAssertThrowsError(try RecordedTrackCompiler().compile(emptyTrackDocument.tracks[0], gapPolicy: .pauseAtBoundary)) {
            XCTAssertEqual($0 as? ReplayError, .invalidTrack)
        }

        let emptySegmentXML = ReplayTestFixtures.xmlDocument(body: "<trk><trkseg /></trk>")
        let emptySegmentDocument = try GPXImporter().parse(ReplayTestFixtures.data(emptySegmentXML))
        XCTAssertEqual(emptySegmentDocument.diagnostics.map(\.code), [.emptySegment])
        XCTAssertThrowsError(try RecordedTrackCompiler().compile(emptySegmentDocument.tracks[0], gapPolicy: .pauseAtBoundary)) {
            XCTAssertEqual($0 as? ReplayError, .invalidTrack)
        }
    }

    func testUnicodeNamesAndUTF8BOM() throws {
        let name = "Zürich —  — café"
        let xml = "\u{feff}" + ReplayTestFixtures.xmlDocument(
            body: "<trk><name>\(name)</name><trkseg><trkpt lat=\"0\" lon=\"0\" /></trkseg></trk>"
        )
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.tracks[0].name, name)
        XCTAssertEqual(document.originalSHA256.count, 64)
        XCTAssertEqual(document.originalSHA256, document.originalSHA256.lowercased())
    }

    func testParsesGeneratedFiftyThousandPointFile() throws {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        var body = "<trk><trkseg>"
        for index in 0..<50_000 {
            let timestamp = formatter.string(from: Date(timeIntervalSince1970: Double(index)))
            body += "<trkpt lat=\"0\" lon=\"\(Double(index) * 0.000001)\"><time>\(timestamp)</time></trkpt>"
        }
        body += "</trkseg></trk>"
        let xml = ReplayTestFixtures.xmlDocument(body: body)
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.tracks.count, 1)
        XCTAssertEqual(document.tracks[0].segments[0].points.count, 50_000)
        XCTAssertEqual(document.tracks[0].segments[0].points.first?.coordinate, ReplayTestFixtures.coordinate(0, 0))
        let finalCoordinate = try XCTUnwrap(document.tracks[0].segments[0].points.last?.coordinate)
        XCTAssertEqual(finalCoordinate.latitude, 0, accuracy: 0.000_000_001)
        XCTAssertEqual(finalCoordinate.longitude, 0.049999, accuracy: 0.000_000_001)
    }

    func testBundledFixturesParseAndCompile() throws {
        let mixed = try GPXImporter().parse(ReplayTestFixtures.fixtureData(named: "valid-mixed.gpx"))
        XCTAssertEqual(mixed.tracks.map(\.kind), [.track, .route])
        XCTAssertEqual(mixed.waypoints.count, 1)

        let gapDocument = try GPXImporter().parse(ReplayTestFixtures.fixtureData(named: "multisegment-gap.gpx"))
        let gapTrack = try XCTUnwrap(gapDocument.tracks.first)
        let timeline = try RecordedTrackCompiler().compile(gapTrack, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(timeline.legs.count, 2)
        XCTAssertEqual(try XCTUnwrap(timeline.legs[1].sourceGapBeforeSeconds), 50, accuracy: 0.000_001)
        XCTAssertEqual(timeline.durationSeconds, 30, accuracy: 0.000_001)
    }

    func testDeterministicGeneratedGeometryIsFiniteMonotonicAndExact() throws {
        var state: UInt64 = 0x853c49e6748fea9b
        func nextNoise() -> Double {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return Double((state >> 11) & 0xff) / 255.0
        }

        var latitude = -0.5
        var longitude = -1.0
        var points: [GPXPoint] = []
        for index in 0..<512 {
            if index > 0 {
                latitude += 0.00001 + nextNoise() * 0.00001
                longitude += 0.00002 + nextNoise() * 0.00001
            }
            points.append(GPXPoint(
                coordinate: ReplayTestFixtures.coordinate(latitude, longitude),
                timestamp: ReplayTestFixtures.date(Double(index) * 2)
            ))
        }
        let track = ReplayTestFixtures.track(segments: [points])

        let generated = try RecordedTrackCompiler().compileConstantSpeed(track, metersPerSecond: 12, gapPolicy: .pauseAtBoundary)
        let leg = generated.legs[0]
        XCTAssertEqual(leg.knots.count, points.count)
        XCTAssertEqual(leg.knots.first?.coordinate, points.first?.coordinate)
        XCTAssertEqual(leg.knots.last?.coordinate, points.last?.coordinate)
        XCTAssertTrue(generated.durationSeconds.isFinite)
        for (previous, next) in zip(leg.knots, leg.knots.dropFirst()) {
            XCTAssertTrue(next.elapsedSeconds.isFinite)
            XCTAssertTrue(next.distanceMeters.isFinite)
            XCTAssertGreaterThan(next.elapsedSeconds, previous.elapsedSeconds)
            XCTAssertGreaterThanOrEqual(next.distanceMeters, previous.distanceMeters)
        }

        let recorded = try RecordedTrackCompiler().compile(track, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(recorded.durationSeconds, Double(points.count - 1) * 2, accuracy: 0.000_001)
        XCTAssertEqual(recorded.legs[0].knots.last?.coordinate, points.last?.coordinate)
    }

    private func assertError(_ xml: String, expected: ReplayError, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertThrowsError(try GPXImporter().parse(ReplayTestFixtures.data(xml)), file: file, line: line) { error in
            XCTAssertEqual(error as? ReplayError, expected, file: file, line: line)
        }
    }
}
