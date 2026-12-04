import Foundation
import LocationContracts

/// Deterministic geometry identity hint. This is not a security hash; callers that
/// splice a route must also compare the exact ordered vertex array.
public enum RouteGeometryVersion {
    private static let offsetBasis: UInt64 = 0xcbf29ce484222325
    private static let prime: UInt64 = 0x100000001b3

    public static func digest(for vertices: [Coordinate]) -> String {
        var hash = offsetBasis
        append(UInt64(vertices.count), into: &hash)
        for vertex in vertices {
            appendBits(normalized(vertex.latitude), into: &hash)
            appendBits(normalized(vertex.longitude), into: &hash)
        }
        return String(format: "fnv64-v1-%016llx", hash)
    }

    private static func normalized(_ value: Double) -> Double {
        value == 0 ? 0 : value
    }

    private static func appendBits(_ value: Double, into hash: inout UInt64) {
        append(value.bitPattern, into: &hash)
    }

    private static func append(_ value: UInt64, into hash: inout UInt64) {
        for shift in stride(from: 56, through: 0, by: -8) {
            hash ^= UInt64(UInt8(truncatingIfNeeded: value >> UInt64(shift)))
            hash = hash &* prime
        }
    }
}
