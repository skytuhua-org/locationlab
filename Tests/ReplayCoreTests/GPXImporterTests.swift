import Foundation
import XCTest
import LocationContracts
@testable import ReplayCore

final class GPXImporterTests: XCTestCase {
    func testEmptyInputRejected() {
        assertParseError(Data(), expected: .emptyInput)
    }

    func testOversizeRejectedBeforeParsing() {
        XCTAssertEqual(GPXImporter.maximumInputBytes, 25 * 1024 * 1024)
        XCTAssertEqual(GPXImporter.maximumPointCount, 250_000)
        assertParseError(
            Data(repeating: 0, count: GPXImporter.maximumInputBytes + 1),
            expected: .resourceLimit
        )
    }

    func testRejectsNonUTF8() {
        let utf16le = Data([0xff, 0xfe, 0x3c, 0x00, 0x3f, 0x00])
        assertParseError(utf16le, expected: .unsupportedEncoding)
    }

    func testRejectsNonUTF8EncodingDeclaration() {
        let xml = """
        <?xml version="1.0" encoding="UTF-16"?>
        <gpx version="1.1" creator="test"></gpx>
        """
        assertParseError(Data(xml.utf8), expected: .unsupportedEncoding)
    }

    func testRejectsDTDAndEntities() {
        let cases = [
            """
            <?xml version="1.0"?><!DOCTYPE gpx [<!ENTITY x "y">]><gpx version="1.1"></gpx>
            """,
            """
            <?xml version="1.0"?><gpx version="1.1"><!-- <!DOCTYPE ignored> --></gpx>
            """,
            """
            <?xml version="1.0"?><gpx version="1.1"><!-- <!ENTITY x "y"> --></gpx>
            """
        ]
        for xml in cases {
            assertParseError(Data(xml.utf8), expected: .unsafeXML)
        }
    }

    func testParsesGPX11WithTrackRouteAndWaypoint() throws {
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk><name>Track One</name><trkseg>
          <trkpt lat="0" lon="179.9"><time>2000-01-01T00:00:00Z</time><ele>12.5</ele></trkpt>
          <trkpt lat="0" lon="-179.9"><time>2000-01-01T00:00:10.250+00:00</time></trkpt>
        </trkseg></trk>
        <rte><name>Route One</name>
          <rtept lat="1.5" lon="2.5"><time>2000-01-01T00:01:00Z</time></rtept>
          <rtept lat="1.6" lon="2.6" />
        </rte>
        <wpt lat="3" lon="4"><ele>20</ele></wpt>
        """)

        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))

        XCTAssertEqual(document.tracks.count, 2)
        XCTAssertEqual(document.tracks[0].kind, .track)
        XCTAssertEqual(document.tracks[0].name, "Track One")
        XCTAssertEqual(document.tracks[0].segments.count, 1)
        XCTAssertEqual(document.tracks[0].segments[0].points.count, 2)
        XCTAssertEqual(document.tracks[0].segments[0].points[0].coordinate, ReplayTestFixtures.coordinate(0, 179.9))
        XCTAssertEqual(document.tracks[0].segments[0].points[0].timestamp, Date(timeIntervalSince1970: 946684800))
        XCTAssertEqual(document.tracks[0].segments[0].points[0].elevationMeters, 12.5)
        XCTAssertEqual(document.tracks[0].segments[0].points[1].coordinate, ReplayTestFixtures.coordinate(0, -179.9))
        XCTAssertEqual(document.tracks[0].segments[0].points[1].timestamp, Date(timeIntervalSince1970: 946684810.25))
        XCTAssertEqual(document.tracks[1].kind, .route)
        XCTAssertEqual(document.tracks[1].name, "Route One")
        XCTAssertEqual(document.tracks[1].segments.count, 1)
        XCTAssertEqual(document.tracks[1].segments[0].points.map(\.coordinate), [
            ReplayTestFixtures.coordinate(1.5, 2.5),
            ReplayTestFixtures.coordinate(1.6, 2.6)
        ])
        XCTAssertEqual(document.waypoints.count, 1)
        XCTAssertEqual(document.waypoints[0].coordinate, ReplayTestFixtures.coordinate(3, 4))
        XCTAssertEqual(document.waypoints[0].elevationMeters, 20)
    }

    func testGPX10AndPrefixedNamespace() throws {
        let xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <g:gpx version="1.0" creator="test" xmlns:g="http://www.topografix.com/GPX/1/0">
          <g:trk><g:trkseg><g:trkpt lat="10" lon="20"><g:time>2000-01-01T00:00:00Z</g:time></g:trkpt></g:trkseg></g:trk>
        </g:gpx>
        """
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.tracks.count, 1)
        XCTAssertEqual(document.tracks[0].segments[0].points[0].coordinate, ReplayTestFixtures.coordinate(10, 20))
        XCTAssertEqual(document.tracks[0].segments[0].points[0].timestamp, Date(timeIntervalSince1970: 946684800))
    }

    func testNamespaceFreeInput() throws {
        let xml = ReplayTestFixtures.xmlDocument(
            body: "<trk><trkseg><trkpt lat=\"1\" lon=\"2\" /></trkseg></trk>",
            namespace: nil
        )
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.tracks.count, 1)
        XCTAssertEqual(document.tracks[0].segments[0].points.count, 1)
    }

    func testPreservesOrderAndMultipleSegments() throws {
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk><name>first track</name>
          <trkseg><trkpt lat="0" lon="0" /></trkseg>
          <trkseg><trkpt lat="1" lon="1" /><trkpt lat="2" lon="2" /></trkseg>
        </trk>
        <rte><rtept lat="3" lon="3" /></rte>
        <trk><name>second track</name><trkseg><trkpt lat="4" lon="4" /></trkseg></trk>
        """)
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.tracks.map(\.kind), [.track, .route, .track])
        XCTAssertEqual(document.tracks.map(\.name), ["first track", nil, "second track"])
        XCTAssertEqual(document.tracks[0].segments.count, 2)
        XCTAssertEqual(document.tracks[0].segments[0].points.count, 1)
        XCTAssertEqual(document.tracks[0].segments[1].points.count, 2)
    }

    func testRejectsInvalidRootAndCoordinate() {
        let invalidRoots = [
            ("<notgpx />", ReplayError.invalidStructure),
            ("<gpx version=\"1.2\"></gpx>", .invalidStructure),
            ("<gpx version=\"1.1\" xmlns=\"urn:wrong\"></gpx>", .invalidStructure),
            ("<gpx version=\"1.0\" xmlns=\"http://www.topografix.com/GPX/1/1\"></gpx>", .invalidStructure)
        ]
        for (xml, expected) in invalidRoots {
            assertParseError(ReplayTestFixtures.data(xml), expected: expected)
        }

        let points = [
            "<trkpt lon=\"0\" />",
            "<trkpt lat=\"0\" />",
            "<trkpt lat=\"nan\" lon=\"0\" />",
            "<trkpt lat=\"inf\" lon=\"0\" />",
            "<trkpt lat=\"91\" lon=\"0\" />",
            "<trkpt lat=\"0\" lon=\"181\" />"
        ]
        for point in points {
            let xml = ReplayTestFixtures.xmlDocument(body: "<trk><trkseg>\(point)</trkseg></trk>")
            assertParseError(ReplayTestFixtures.data(xml), expected: .invalidPoint)
        }
    }

    func testMalformedXMLDoesNotReturnPartialResult() {
        let xml = ReplayTestFixtures.xmlDocument(body: "<trk><trkseg><trkpt lat=\"0\" lon=\"0\">")
            .replacingOccurrences(of: "</gpx>\n", with: "")
        assertParseError(ReplayTestFixtures.data(xml), expected: .malformedXML)
    }

    func testIgnoresExtensionTrackpoint() throws {
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk><name>real</name><extensions><name>extension name</name><trkseg><trkpt lat="9" lon="9" /></trkseg></extensions>
          <trkseg><trkpt lat="1" lon="1"><extensions><time>2001-01-01T00:00:00Z</time><ele>99</ele></extensions></trkpt></trkseg>
        </trk>
        """)
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.tracks.count, 1)
        XCTAssertEqual(document.tracks[0].name, "real")
        XCTAssertEqual(document.tracks[0].segments.count, 1)
        XCTAssertEqual(document.tracks[0].segments[0].points.count, 1)
        XCTAssertEqual(document.tracks[0].segments[0].points[0].coordinate, ReplayTestFixtures.coordinate(1, 1))
        XCTAssertNil(document.tracks[0].segments[0].points[0].timestamp)
        XCTAssertNil(document.tracks[0].segments[0].points[0].elevationMeters)
    }

    func testDepthAndPointCaps() {
        XCTAssertEqual(GPXImporter.maximumXMLDepth, 64)
        XCTAssertEqual(GPXImporter.maximumCapturedTextBytes, 4_096)
        XCTAssertEqual(GPXImporter.maximumDiagnosticCount, 10_000)

        var smallLimits = GPXParserLimits.default
        smallLimits.maximumPointCount = 3
        let tooManyPoints = ReplayTestFixtures.xmlDocument(body: """
        <wpt lat="0" lon="0" /><wpt lat="0" lon="1" /><wpt lat="0" lon="2" /><wpt lat="0" lon="3" />
        """)
        assertParseError(
            ReplayTestFixtures.data(tooManyPoints),
            expected: .resourceLimit,
            importer: GPXImporter(limits: smallLimits)
        )

        smallLimits = GPXParserLimits.default
        smallLimits.maximumCapturedTextBytes = 5
        let longName = ReplayTestFixtures.xmlDocument(body: "<trk><name>123456</name><trkseg /></trk>")
        assertParseError(
            ReplayTestFixtures.data(longName),
            expected: .resourceLimit,
            importer: GPXImporter(limits: smallLimits)
        )

        let open = String(repeating: "<x>", count: GPXImporter.maximumXMLDepth)
        let close = String(repeating: "</x>", count: GPXImporter.maximumXMLDepth)
        let deep = ReplayTestFixtures.xmlDocument(body: "<extensions>\(open)\(close)</extensions>")
        assertParseError(ReplayTestFixtures.data(deep), expected: .resourceLimit)
    }

    func testSplitCharacterCallbacks() throws {
        let name = String(repeating: "é", count: 1_500)
        let xml = ReplayTestFixtures.xmlDocument(body: "<trk><name>\(name)</name><trkseg /></trk>")
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.tracks[0].name, name)
    }

    func testDuplicateTimeRejected() {
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg><trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time><time>2000-01-01T00:00:01Z</time></trkpt></trkseg></trk>
        """)
        assertParseError(ReplayTestFixtures.data(xml), expected: .invalidStructure)
    }

    func testDiagnosticsUseZeroBasedIndices() throws {
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk>
          <trkseg>
            <trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time></trkpt>
            <trkpt lat="0" lon="0.001" />
          </trkseg>
          <trkseg><trkpt lat="1" lon="1"><time>2000-01-01T00:00:20Z</time></trkpt></trkseg>
        </trk>
        <trk><trkseg /></trk>
        """)
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.diagnostics, [
            ImportDiagnostic(code: .missingTimestamp, trackIndex: 0, segmentIndex: 0, pointIndex: 1),
            ImportDiagnostic(code: .segmentGap, trackIndex: 0, segmentIndex: 1),
            ImportDiagnostic(code: .emptySegment, trackIndex: 1, segmentIndex: 0)
        ])
    }

    func testMissingAndInvalidTimestampDiffer() throws {
        let missing = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg><trkpt lat="0" lon="0" /></trkseg></trk>
        """)
        let document = try GPXImporter().parse(ReplayTestFixtures.data(missing))
        XCTAssertEqual(document.diagnostics, [
            ImportDiagnostic(code: .missingTimestamp, trackIndex: 0, segmentIndex: 0, pointIndex: 0)
        ])

        let malformed = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg><trkpt lat="0" lon="0"><time>not-a-time</time></trkpt></trkseg></trk>
        """)
        assertParseError(ReplayTestFixtures.data(malformed), expected: .invalidTimestamp)
    }

    func testBackwardAndConflictingEqualTime() throws {
        let backward = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg>
          <trkpt lat="0" lon="0"><time>2000-01-01T00:00:10Z</time></trkpt>
          <trkpt lat="0" lon="0.001"><time>2000-01-01T00:00:00Z</time></trkpt>
        </trkseg></trk>
        """)
        let backwardDocument = try GPXImporter().parse(ReplayTestFixtures.data(backward))
        XCTAssertEqual(backwardDocument.diagnostics, [
            ImportDiagnostic(code: .nonMonotonicTimestamp, trackIndex: 0, segmentIndex: 0, pointIndex: 1)
        ])

        let conflict = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg>
          <trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time></trkpt>
          <trkpt lat="0" lon="0.001"><time>2000-01-01T00:00:00Z</time></trkpt>
        </trkseg></trk>
        """)
        let conflictDocument = try GPXImporter().parse(ReplayTestFixtures.data(conflict))
        XCTAssertEqual(conflictDocument.diagnostics, [
            ImportDiagnostic(code: .equalTimeConflict, trackIndex: 0, segmentIndex: 0, pointIndex: 1)
        ])

        let subnormalConflict = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg>
          <trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time></trkpt>
          <trkpt lat="5e-324" lon="0"><time>2000-01-01T00:00:00Z</time></trkpt>
        </trkseg></trk>
        """)
        let subnormalDocument = try GPXImporter().parse(ReplayTestFixtures.data(subnormalConflict))
        XCTAssertEqual(subnormalDocument.diagnostics, [
            ImportDiagnostic(code: .equalTimeConflict, trackIndex: 0, segmentIndex: 0, pointIndex: 1)
        ])
    }

    func testSparseAndExtremeIntervals() throws {
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg>
          <trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time></trkpt>
          <trkpt lat="0" lon="0.001"><time>2000-01-01T00:00:31Z</time></trkpt>
          <trkpt lat="0" lon="0.011"><time>2000-01-01T00:00:32Z</time></trkpt>
        </trkseg></trk>
        """)
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.diagnostics.map(\.code), [.sparseSamples, .extremeJump])
        XCTAssertEqual(document.diagnostics.map(\.pointIndex), [1, 2])
    }

    func testEmptySegmentAndBoundary() throws {
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk>
          <trkseg><trkpt lat="0" lon="0"><time>2000-01-01T00:01:10Z</time></trkpt></trkseg>
          <trkseg />
          <trkseg><trkpt lat="1" lon="1"><time>2000-01-01T00:00:20Z</time></trkpt></trkseg>
        </trk>
        """)
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.diagnostics, [
            ImportDiagnostic(code: .segmentGap, trackIndex: 0, segmentIndex: 1),
            ImportDiagnostic(code: .emptySegment, trackIndex: 0, segmentIndex: 1),
            ImportDiagnostic(code: .segmentGap, trackIndex: 0, segmentIndex: 2),
            ImportDiagnostic(code: .nonMonotonicTimestamp, trackIndex: 0, segmentIndex: 2, pointIndex: 0)
        ])
    }

    func testDwellNotFlaggedAsJump() throws {
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg>
          <trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time></trkpt>
          <trkpt lat="0" lon="0"><time>2000-01-01T00:01:40Z</time></trkpt>
        </trkseg></trk>
        """)
        let document = try GPXImporter().parse(ReplayTestFixtures.data(xml))
        XCTAssertEqual(document.diagnostics, [])
    }

    func testInvalidElevationWarning() throws {
        let badText = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg><trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time><ele>junk</ele></trkpt></trkseg></trk>
        """)
        let badTextDocument = try GPXImporter().parse(ReplayTestFixtures.data(badText))
        XCTAssertNil(badTextDocument.tracks[0].segments[0].points[0].elevationMeters)
        XCTAssertEqual(badTextDocument.diagnostics, [
            ImportDiagnostic(code: .invalidElevation, trackIndex: 0, segmentIndex: 0, pointIndex: 0)
        ])

        let infinite = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg><trkpt lat="0" lon="0"><time>2000-01-01T00:00:00Z</time><ele>inf</ele></trkpt></trkseg></trk>
        """)
        let infiniteDocument = try GPXImporter().parse(ReplayTestFixtures.data(infinite))
        XCTAssertNil(infiniteDocument.tracks[0].segments[0].points[0].elevationMeters)
        XCTAssertEqual(infiniteDocument.diagnostics.map(\.code), [.invalidElevation])

        let waypoint = ReplayTestFixtures.xmlDocument(body: "<wpt lat=\"0\" lon=\"0\"><ele>junk</ele></wpt>")
        assertParseError(ReplayTestFixtures.data(waypoint), expected: .invalidPoint)
    }

    func testDiagnosticCapIsAResourceLimit() {
        var limits = GPXParserLimits.default
        limits.maximumDiagnosticCount = 1
        let xml = ReplayTestFixtures.xmlDocument(body: """
        <trk><trkseg><trkpt lat="0" lon="0" /><trkpt lat="0" lon="1"><ele>bad</ele></trkpt></trkseg></trk>
        """)
        assertParseError(
            ReplayTestFixtures.data(xml),
            expected: .resourceLimit,
            importer: GPXImporter(limits: limits)
        )
    }

    func testLongUntimedTrackHasBoundedDiagnostics() throws {
        let points = (0..<10_001).map { "<trkpt lat=\"0\" lon=\"\(Double($0) * 0.000001)\"/>" }.joined()
        let xml = ReplayTestFixtures.xmlDocument(body: "<trk><trkseg>\(points)</trkseg></trk>")
        let document = try GPXImporter().parse(Data(xml.utf8))
        XCTAssertEqual(document.tracks[0].segments[0].points.count, 10_001)
        XCTAssertEqual(document.diagnostics, [
            ImportDiagnostic(code: .missingTimestamp, trackIndex: 0, segmentIndex: 0, pointIndex: 0)
        ])
        XCTAssertNoThrow(try RecordedTrackCompiler().compileConstantSpeed(
            document.tracks[0], metersPerSecond: 10, gapPolicy: .pauseAtBoundary
        ))
    }

    func testContainerCapsIncludeEmptySegments() throws {
        var limits = GPXParserLimits.default
        limits.maximumTrackCount = 2
        limits.maximumSegmentCount = 2
        let importer = GPXImporter(limits: limits)
        let valid = ReplayTestFixtures.xmlDocument(body: "<trk><trkseg/></trk><rte/>")
        XCTAssertEqual(try importer.parse(Data(valid.utf8)).tracks.count, 2)
        let extraTrack = ReplayTestFixtures.xmlDocument(body: "<trk/><trk/><trk/>")
        assertParseError(Data(extraTrack.utf8), expected: .resourceLimit, importer: importer)
        let extraSegment = ReplayTestFixtures.xmlDocument(body: "<trk><trkseg/><trkseg/><trkseg/></trk>")
        assertParseError(Data(extraSegment.utf8), expected: .resourceLimit, importer: importer)
    }

    func testCDATAUsesSameScalarLimit() throws {
        let xml = ReplayTestFixtures.xmlDocument(body: "<trk><name>a<![CDATA[bc]]>d</name><trkseg/></trk>")
        XCTAssertEqual(try GPXImporter().parse(Data(xml.utf8)).tracks[0].name, "abcd")
        var limits = GPXParserLimits.default
        limits.maximumCapturedTextBytes = 3
        assertParseError(Data(xml.utf8), expected: .resourceLimit, importer: GPXImporter(limits: limits))
    }

    func testOriginalDigestUsesRawFixtureBytes() throws {
        let data = ReplayTestFixtures.fixtureData(named: "timed-dwell.gpx")
        let document = try GPXImporter().parse(data)
        XCTAssertEqual(document.originalSHA256, "20703f57da704251045338ee115871e65b87cd04db65bd78f32501439c509408")
    }

    func assertParseError(
        _ data: Data,
        expected: ReplayError,
        importer: GPXImporter = GPXImporter(),
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        XCTAssertThrowsError(try importer.parse(data), file: file, line: line) { error in
            XCTAssertEqual(error as? ReplayError, expected, file: file, line: line)
        }
    }
}
