import Foundation

public enum ContractError: Error, Equatable, Sendable {
    case invalidCoordinate, invalidGeometry, invalidTimeline, invalidProfile
    case invalidInput, invalidResponse, unsupported, unavailable, cancelled
    case notImplemented, notAuthorized, disconnected, timedOut, staleProposal
}

public struct Coordinate: Equatable, Hashable, Sendable {
    public let latitude: Double
    public let longitude: Double

    public init(latitude: Double, longitude: Double) throws {
        guard latitude.isFinite, longitude.isFinite,
              (-90...90).contains(latitude), (-180...180).contains(longitude) else {
            throw ContractError.invalidCoordinate
        }
        self.latitude = latitude
        self.longitude = longitude
    }

    /// Mean Earth radius; spherical geodesic, not survey-grade ellipsoidal distance.
    public static let earthRadiusMeters = 6_371_008.8

    public func distance(to other: Coordinate) -> Double {
        let p = latitude * .pi / 180, q = other.latitude * .pi / 180
        let dp = q - p, dl = (other.longitude - longitude) * .pi / 180
        let a = pow(sin(dp / 2), 2) + cos(p) * cos(q) * pow(sin(dl / 2), 2)
        let x = min(1, max(0, a))
        return Self.earthRadiusMeters * 2 * atan2(sqrt(x), sqrt(1-x))
    }

    public func bearing(to other: Coordinate) -> Double? {
        guard distance(to: other) > 0.001 else { return nil }
        let p = latitude * .pi / 180, q = other.latitude * .pi / 180
        let dl = (other.longitude - longitude) * .pi / 180
        let y = sin(dl) * cos(q)
        let x = cos(p) * sin(q) - sin(p) * cos(q) * cos(dl)
        return (atan2(y, x) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
    }

    /// Interpolate along the shorter great-circle arc; exact endpoints retained.
    /// Antipodal travel has no unique shortest arc and must be rejected by compilers.
    public func interpolated(to other: Coordinate, fraction: Double) -> Coordinate {
        guard fraction.isFinite, fraction > 0 else { return self }
        guard fraction < 1 else { return other }
        let d = distance(to: other) / Self.earthRadiusMeters
        guard d > 1e-12, let bearing = bearing(to: other) else { return self }
        let b = bearing * .pi / 180, p = latitude * .pi / 180
        let l = longitude * .pi / 180, a = fraction * d
        let q = asin(min(1, max(-1, sin(p)*cos(a) + cos(p)*sin(a)*cos(b))))
        let r = l + atan2(sin(b)*sin(a)*cos(p), cos(a)-sin(p)*sin(q))
        let degrees = r * 180 / .pi
        let wrapped = (degrees + 540).truncatingRemainder(dividingBy: 360) - 180
        return (try? Coordinate(latitude: q * 180 / .pi, longitude: wrapped)) ?? self
    }
}

public struct PathGeometry: Sendable, Equatable {
    public let vertices: [Coordinate]
    /// Index aligned to original vertices, including repeated vertices.
    public let cumulativeMeters: [Double]
    public var totalMeters: Double { cumulativeMeters.last ?? 0 }

    public init(vertices: [Coordinate]) throws {
        guard !vertices.isEmpty else { throw ContractError.invalidGeometry }
        var cumulative = [0.0]
        for (a, b) in zip(vertices, vertices.dropFirst()) {
            let d = a.distance(to: b)
            guard d.isFinite, d < .pi * Coordinate.earthRadiusMeters - 1 else {
                throw ContractError.invalidGeometry
            }
            cumulative.append(cumulative[cumulative.count-1] + d)
        }
        self.vertices = vertices
        self.cumulativeMeters = cumulative
    }

    public func coordinate(at distanceMeters: Double) -> Coordinate {
        guard distanceMeters.isFinite, distanceMeters > 0, totalMeters > 0 else { return vertices[0] }
        if distanceMeters >= totalMeters { return vertices[vertices.count-1] }
        // Upper bound finds the next distinct spatial edge even after duplicate vertices.
        var lo = 1, hi = cumulativeMeters.count - 1
        while lo < hi {
            let mid = lo + (hi-lo)/2
            if cumulativeMeters[mid] <= distanceMeters { lo = mid+1 } else { hi = mid }
        }
        let i = lo-1, length = cumulativeMeters[lo]-cumulativeMeters[i]
        guard length > 0 else { return vertices[i] }
        return vertices[i].interpolated(to: vertices[lo], fraction: (distanceMeters-cumulativeMeters[i])/length)
    }
}
