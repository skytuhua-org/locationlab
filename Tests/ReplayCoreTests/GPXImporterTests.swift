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

    func assertParseError(_ data: Data, expected: ReplayError, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertThrowsError(try GPXImporter().parse(data), file: file, line: line) { error in
            XCTAssertEqual(error as? ReplayError, expected, file: file, line: line)
        }
    }
}
