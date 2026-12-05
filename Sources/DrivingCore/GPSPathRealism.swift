import Foundation
import LocationContracts

enum GPSPathRealism {
    private struct SeededRNG {
        var state: UInt64
        init(seed: UInt64) { self.state = seed == 0 ? 0x9E3779B97F4A7C15 : seed }
        mutating func nextDouble() -> Double {
            state &+= 0x9E3779B97F4A7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
            z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
            z = z ^ (z >> 31)
            return Double(z >> 11) / Double(1 << 53)
        }
        mutating func nextSigned() -> Double {
            nextDouble() * 2.0 - 1.0
        }
    }

    /// Smooths sharp corners into curved arcs and applies correlated lateral GPS wander + subtle jitter
    /// while keeping the exact start/end coordinates and strict time/distance monotonicity.
    static func apply(
        to leg: TimelineLeg,
        cornerRoundingMeters: Double,
        gpsDriftMeters: Double,
        seed: UInt64
    ) throws -> TimelineLeg {
        let knots = leg.knots
        guard knots.count >= 3, (cornerRoundingMeters > 0 || gpsDriftMeters > 0) else {
            return leg
        }

        // Step 1: Smooth sharp corners using a localized Chaikin / quadratic Bezier pass on coordinates.
        var coordinates = knots.map(\.coordinate)
        if cornerRoundingMeters > 0 {
            coordinates = smoothCorners(coordinates: coordinates, radiusMeters: cornerRoundingMeters)
        }

        // Step 2: Apply correlated lateral GPS wander (Ornstein-Uhlenbeck-like smooth drift) + subtle jitter.
        if gpsDriftMeters > 0 {
            var rng = SeededRNG(seed: seed ^ 0x517CC1B727220A95)
            var lateralOffset = 0.0
            let totalDistance = max(1.0, (knots.last?.distanceMeters ?? 0) - (knots.first?.distanceMeters ?? 0))

            for index in 1..<(coordinates.count - 1) {
                let speed = knots[index].modeledSpeedMPS ?? 0
                let prev = coordinates[index - 1]
                let curr = coordinates[index]
                let next = coordinates[index + 1]

                // Taper drift smoothly to 0 near start and end (first/last 25m or 10% of route)
                let distFromStart = max(0, knots[index].distanceMeters - knots[0].distanceMeters)
                let distFromEnd = max(0, (knots.last?.distanceMeters ?? 0) - knots[index].distanceMeters)
                let taperDistance = min(25.0, totalDistance * 0.1)
                let edgeTaper = min(1.0, min(distFromStart, distFromEnd) / max(1.0, taperDistance))

                // Smooth correlated wander when moving; tiny GPS jitter when stopped at a red light
                let stepScale = speed > 0.4 ? 1.0 : 0.18
                lateralOffset = lateralOffset * 0.78 + rng.nextSigned() * gpsDriftMeters * 0.48 * stepScale
                lateralOffset = min(max(lateralOffset, -gpsDriftMeters), gpsDriftMeters)
                let microJitter = rng.nextSigned() * gpsDriftMeters * 0.14 * stepScale
                let totalLateral = (lateralOffset + microJitter) * edgeTaper

                let headingDeg = bearingDegrees(from: prev, to: next)
                let perpendicularDeg = (headingDeg + 90.0).truncatingRemainder(dividingBy: 360.0)
                if let shifted = offsetCoordinate(curr, meters: totalLateral, bearingDegrees: perpendicularDeg) {
                    coordinates[index] = shifted
                }
            }
        }

        // Step 3: Rebuild PlaybackFrames with updated coordinates, monotonic distanceMeters, and realistic course.
        var rebuilt: [PlaybackFrame] = []
        rebuilt.reserveCapacity(knots.count)
        let baseDistance = knots[0].distanceMeters
        var cumulativeDistance = baseDistance

        for index in knots.indices {
            let original = knots[index]
            let coord = coordinates[index]
            if index > 0 {
                let segDist = coordinates[index - 1].distance(to: coord)
                cumulativeDistance = max(cumulativeDistance, cumulativeDistance + segDist)
                // Keep distance strictly >= original monotonic progression if needed
                cumulativeDistance = max(cumulativeDistance, original.distanceMeters)
            }

            let course: Double?
            if index + 1 < coordinates.count && coordinates[index].distance(to: coordinates[index + 1]) > 0.25 {
                course = bearingDegrees(from: coord, to: coordinates[index + 1])
            } else if index > 0 && coordinates[index - 1].distance(to: coord) > 0.25 {
                course = bearingDegrees(from: coordinates[index - 1], to: coord)
            } else {
                course = original.modeledCourseDegrees
            }

            rebuilt.append(
                PlaybackFrame(
                    elapsedSeconds: original.elapsedSeconds,
                    coordinate: coord,
                    distanceMeters: cumulativeDistance,
                    modeledSpeedMPS: original.modeledSpeedMPS,
                    modeledCourseDegrees: course
                )
            )
        }

        return try TimelineLeg(knots: rebuilt, sourceGapBeforeSeconds: leg.sourceGapBeforeSeconds)
    }

    /// Rounds sharp turns by blending each turning vertex toward the quadratic Bezier curve
    /// anchored at `radiusMeters` before and after the corner.
    private static func smoothCorners(coordinates: [Coordinate], radiusMeters: Double) -> [Coordinate] {
        guard coordinates.count >= 3 else { return coordinates }
        var result = coordinates
        // Two gentle smoothing passes turn sharp 90° corners into smooth realistic arcs
        for _ in 0..<2 {
            var nextPass = result
            for i in 1..<(result.count - 1) {
                let prev = result[i - 1]
                let curr = result[i]
                let next = result[i + 1]
                let d1 = prev.distance(to: curr)
                let d2 = curr.distance(to: next)
                guard d1 > 0.5, d2 > 0.5 else { continue }

                let b1 = bearingDegrees(from: prev, to: curr)
                let b2 = bearingDegrees(from: curr, to: next)
                let turn = angularDifferenceDegrees(b1, b2)
                guard turn >= 12.0 else { continue }

                // Quadratic Bezier midpoint at t=0.5 between entry point pA and exit point pB:
                // B(0.5) = 0.25*pA + 0.5*curr + 0.25*pB
                let f1 = min(0.45, radiusMeters / d1)
                let f2 = min(0.45, radiusMeters / d2)
                let pA = curr.interpolated(to: prev, fraction: f1)
                let pB = curr.interpolated(to: next, fraction: f2)
                let midAB = pA.interpolated(to: pB, fraction: 0.5)
                // Stronger blend for sharper turns so 90° corners curve naturally
                let blend = min(0.65, max(0.25, turn / 140.0))
                nextPass[i] = curr.interpolated(to: midAB, fraction: blend)
            }
            result = nextPass
        }
        return result
    }

    private static func bearingDegrees(from a: Coordinate, to b: Coordinate) -> Double {
        let lat1 = a.latitude * .pi / 180
        let lat2 = b.latitude * .pi / 180
        let dLon = (b.longitude - a.longitude) * .pi / 180
        let y = sin(dLon) * cos(lat2)
        let x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        let deg = atan2(y, x) * 180 / .pi
        let normalized = deg.truncatingRemainder(dividingBy: 360)
        let positive = normalized >= 0 ? normalized : normalized + 360
        return positive >= 360 ? 0 : positive
    }

    private static func angularDifferenceDegrees(_ a: Double, _ b: Double) -> Double {
        var diff = abs(a - b).truncatingRemainder(dividingBy: 360)
        if diff > 180 { diff = 360 - diff }
        return diff
    }

    private static func offsetCoordinate(_ origin: Coordinate, meters: Double, bearingDegrees: Double) -> Coordinate? {
        guard meters.isFinite, abs(meters) > 1e-6 else { return origin }
        let earthRadius = 6_371_000.0
        let rad = bearingDegrees * .pi / 180.0
        let dNorth = meters * cos(rad)
        let dEast = meters * sin(rad)
        let latRad = origin.latitude * .pi / 180.0
        let cosLat = max(0.01, cos(latRad))
        let newLat = origin.latitude + (dNorth / earthRadius) * (180.0 / .pi)
        let newLon = origin.longitude + (dEast / (earthRadius * cosLat)) * (180.0 / .pi)
        return try? Coordinate(latitude: newLat, longitude: newLon)
    }
}
