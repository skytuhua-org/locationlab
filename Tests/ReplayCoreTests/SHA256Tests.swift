import Foundation
import XCTest
@testable import ReplayCore

final class SHA256Tests: XCTestCase {
    func testSHA256KnownVectors() throws {
        XCTAssertEqual(
            try SHA256.hexDigest(of: Data()),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        )
        XCTAssertEqual(
            try SHA256.hexDigest(of: Data("abc".utf8)),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        )
    }

    func testSHA256PaddingBoundaries() throws {
        XCTAssertEqual(
            try SHA256.hexDigest(of: Data(repeating: UInt8(ascii: "a"), count: 55)),
            "9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318"
        )
        XCTAssertEqual(
            try SHA256.hexDigest(of: Data(repeating: UInt8(ascii: "a"), count: 56)),
            "b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a"
        )
        XCTAssertEqual(
            try SHA256.hexDigest(of: Data(repeating: UInt8(ascii: "a"), count: 64)),
            "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb"
        )
    }

    func testSHA256Cancellation() {
        XCTAssertThrowsError(try SHA256.hexDigest(
            of: Data(repeating: 1, count: 1024),
            cancellationProbe: { true }
        )) { error in
            XCTAssertEqual(error as? ReplayError, .cancelled)
        }
    }

    func testSHA256NonASCIIBytes() throws {
        XCTAssertEqual(
            try SHA256.hexDigest(of: Data([0, 1, 2, 0xfe, 0xff, 0x80])),
            "6d352550bf83134929f0d2cd158b67af818feeb7784ee2f340507398e39d180b"
        )
    }
}
