import Foundation

public enum TimelineSource: String, Equatable, Sendable { case recordedGPX, generatedGPX, generatedDriving }

public struct PlaybackFrame: Equatable, Sendable {
    public let elapsedSeconds: Double
    public let coordinate: Coordinate
    public let distanceMeters: Double
    public let modeledSpeedMPS: Double?
    public let modeledCourseDegrees: Double?
    public init(elapsedSeconds: Double, coordinate: Coordinate, distanceMeters: Double,
                modeledSpeedMPS: Double? = nil, modeledCourseDegrees: Double? = nil) {
        self.elapsedSeconds = elapsedSeconds; self.coordinate = coordinate; self.distanceMeters = distanceMeters
        self.modeledSpeedMPS = modeledSpeedMPS; self.modeledCourseDegrees = modeledCourseDegrees
    }
}

/// A continuous leg. Knots use strictly increasing leg-relative time; repeated spatial
/// coordinates with increasing time are valid dwell periods. A single knot at 0 is valid.
public struct TimelineLeg: Equatable, Sendable {
    public let knots: [PlaybackFrame]
    /// Original elapsed gap before this leg, if known. Not counted in active playback time.
    public let sourceGapBeforeSeconds: Double?
    public var durationSeconds: Double { knots[knots.count-1].elapsedSeconds }

    public init(knots: [PlaybackFrame], sourceGapBeforeSeconds: Double? = nil) throws {
        guard let first = knots.first, first.elapsedSeconds == 0,
              first.distanceMeters >= 0 else { throw ContractError.invalidTimeline }
        if let gap = sourceGapBeforeSeconds, !gap.isFinite || gap < 0 { throw ContractError.invalidTimeline }
        for k in knots {
            guard k.elapsedSeconds.isFinite, k.distanceMeters.isFinite,
                  k.elapsedSeconds >= 0, k.distanceMeters >= 0,
                  k.modeledSpeedMPS.map({ $0.isFinite && $0 >= 0 }) ?? true,
                  k.modeledCourseDegrees.map({ $0.isFinite && $0 >= 0 && $0 < 360 }) ?? true else {
                throw ContractError.invalidTimeline
            }
        }
        for (a, b) in zip(knots, knots.dropFirst()) {
            guard b.elapsedSeconds > a.elapsedSeconds, b.distanceMeters >= a.distanceMeters,
                  a.coordinate.distance(to: b.coordinate) < .pi * Coordinate.earthRadiusMeters - 1 else {
                throw ContractError.invalidTimeline
            }
        }
        self.knots = knots; self.sourceGapBeforeSeconds = sourceGapBeforeSeconds
    }

    /// Time interpolation between adjacent knots. A generated-driving compiler must
    /// emit sufficiently dense time samples and every geometry vertex; it may not
    /// skip bends. Derived motion values are not device-observed values.
    public func frame(at elapsedSeconds: Double) -> PlaybackFrame {
        guard elapsedSeconds.isFinite, elapsedSeconds > 0 else { return knots[0] }
        if elapsedSeconds >= durationSeconds { return knots[knots.count-1] }
        var lo = 1, hi = knots.count-1
        while lo < hi {
            let mid = lo + (hi-lo)/2
            if knots[mid].elapsedSeconds < elapsedSeconds { lo = mid+1 } else { hi = mid }
        }
        let a = knots[lo-1], b = knots[lo]
        if b.elapsedSeconds == elapsedSeconds { return b }
        let f = (elapsedSeconds-a.elapsedSeconds)/(b.elapsedSeconds-a.elapsedSeconds)
        let speed: Double? = if let u = a.modeledSpeedMPS, let v = b.modeledSpeedMPS { u+(v-u)*f } else { nil }
        let course = a.coordinate.bearing(to: b.coordinate)
        return PlaybackFrame(elapsedSeconds: elapsedSeconds,
                             coordinate: a.coordinate.interpolated(to: b.coordinate, fraction: f),
                             distanceMeters: a.distanceMeters+(b.distanceMeters-a.distanceMeters)*f,
                             modeledSpeedMPS: speed, modeledCourseDegrees: course)
    }
}

public struct Timeline: Equatable, Sendable {
    public let source: TimelineSource
    public let legs: [TimelineLeg]
    /// Sum of playable leg durations. Gaps requiring confirmation are not included.
    public let durationSeconds: Double
    public init(source: TimelineSource, legs: [TimelineLeg]) throws {
        let duration = legs.reduce(0.0) { $0 + $1.durationSeconds }
        guard !legs.isEmpty, duration.isFinite,
              source != .generatedDriving || legs.count == 1 else { throw ContractError.invalidTimeline }
        self.source = source; self.legs = legs; self.durationSeconds = duration
    }
}
