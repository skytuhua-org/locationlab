import Foundation
import XCTest
import LocationContracts
import ReplayCore

final class ReplayStarterTests: XCTestCase {
    func testPublicTypesConformToFrozenProtocols() {
        let importer: any GPXImporting = GPXImporter()
        let compiler: any RecordedTrackCompiling = RecordedTrackCompiler()
        XCTAssertNotNil(importer)
        XCTAssertNotNil(compiler)
    }
}
