import Foundation
import LocationContracts

/// Bounded, offline GPX importer. Parsing never reads disk or network resources.
public struct GPXImporter: GPXImporting {
    public static let maximumInputBytes = 25 * 1024 * 1024
    public static let maximumPointCount = 250_000

    public init() {}

    public func parse(_ data: Data) throws -> GPXDocument {
        if Task.isCancelled { throw ReplayError.cancelled }
        let text = try Self.validatedUTF8Text(from: data)
        if Task.isCancelled { throw ReplayError.cancelled }
        _ = text
        let digest = SHA256.hexDigest(of: data)
        _ = digest
        throw ContractError.notImplemented
    }

    static func validatedUTF8Text(from data: Data) throws -> String {
        guard !data.isEmpty else { throw ReplayError.emptyInput }
        guard data.count <= maximumInputBytes else { throw ReplayError.resourceLimit }
        guard let decoded = String(data: data, encoding: .utf8) else {
            throw ReplayError.unsupportedEncoding
        }

        var text = decoded
        if text.hasPrefix("\u{feff}") {
            text.removeFirst()
        }
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw ReplayError.emptyInput
        }
        guard !containsLiteralCaseInsensitive("<!DOCTYPE", in: text),
              !containsLiteralCaseInsensitive("<!ENTITY", in: text) else {
            throw ReplayError.unsafeXML
        }
        try validateEncodingDeclaration(in: text)
        return text
    }

    private static func containsLiteralCaseInsensitive(_ needle: String, in text: String) -> Bool {
        text.range(of: needle, options: [.caseInsensitive, .literal]) != nil
    }

    private static func validateEncodingDeclaration(in text: String) throws {
        guard text.hasPrefix("<?xml"), let close = text.range(of: "?>") else { return }
        let declaration = String(text[..<close.lowerBound])
        guard let encoding = encodingPseudoAttribute(in: declaration) else { return }
        guard encoding.lowercased() == "utf-8" else {
            throw ReplayError.unsupportedEncoding
        }
    }

    private static func encodingPseudoAttribute(in declaration: String) -> String? {
        let lowercased = declaration.lowercased()
        guard var index = lowercased.range(of: "encoding")?.upperBound else { return nil }
        while index < lowercased.endIndex, lowercased[index].isWhitespace {
            index = lowercased.index(after: index)
        }
        guard index < lowercased.endIndex, lowercased[index] == "=" else { return nil }
        index = lowercased.index(after: index)
        while index < lowercased.endIndex, lowercased[index].isWhitespace {
            index = lowercased.index(after: index)
        }
        guard index < lowercased.endIndex, lowercased[index] == "\"" || lowercased[index] == "'" else {
            return nil
        }
        let quote = lowercased[index]
        let valueStart = lowercased.index(after: index)
        guard let valueEnd = lowercased[valueStart...].firstIndex(of: quote) else { return nil }
        return String(lowercased[valueStart..<valueEnd])
    }
}

public struct RecordedTrackCompiler: RecordedTrackCompiling {
    public init() {}
    public func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline { throw ContractError.notImplemented }
    public func compileConstantSpeed(_ track: GPXTrack, metersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline { throw ContractError.notImplemented }
}
