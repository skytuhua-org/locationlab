import Foundation
import LocationContracts

/// Pure generated-driving splice candidate construction. It performs no clock,
/// session, network, or device operation; callers must recheck freshness before commit.
public enum SessionTimelineSplicer {
    public static let maximumKnotCount = 500_000
    public static let maximumDurationSeconds = 86_400.0
    private static let tolerance = 0.01

    public static func splice(oldLeg: TimelineLeg,
                              anchorFrame: PlaybackFrame,
                              suffix: TimelineLeg) throws -> TimelineLeg {
        try validate(oldLeg: oldLeg, anchorFrame: anchorFrame, suffix: suffix)

        let anchorTime = anchorFrame.elapsedSeconds
        var knots = oldLeg.knots.filter { $0.elapsedSeconds < anchorTime }
        knots.append(anchorFrame)
        for knot in suffix.knots.dropFirst() {
            knots.append(PlaybackFrame(
                elapsedSeconds: anchorTime + knot.elapsedSeconds,
                coordinate: knot.coordinate,
                distanceMeters: knot.distanceMeters,
                modeledSpeedMPS: knot.modeledSpeedMPS,
                modeledCourseDegrees: knot.modeledCourseDegrees
            ))
        }
        guard knots.count <= maximumKnotCount,
              let last = knots.last,
              last.elapsedSeconds <= maximumDurationSeconds else {
            throw ContractError.invalidTimeline
        }
        return try TimelineLeg(knots: knots)
    }

    private static func validate(oldLeg: TimelineLeg,
                                 anchorFrame: PlaybackFrame,
                                 suffix: TimelineLeg) throws {
        guard suffix.sourceGapBeforeSeconds == nil,
              suffix.knots.count >= 2,
              let suffixFirst = suffix.knots.first,
              let suffixLast = suffix.knots.last,
              let oldLast = oldLeg.knots.last,
              anchorFrame.elapsedSeconds.isFinite,
              anchorFrame.elapsedSeconds >= 0,
              anchorFrame.elapsedSeconds < oldLeg.durationSeconds,
              let anchorSpeed = anchorFrame.modeledSpeedMPS,
              let suffixSpeed = suffixFirst.modeledSpeedMPS,
              let finalSpeed = suffixLast.modeledSpeedMPS,
              finalSpeed == 0 else {
            throw ContractError.invalidTimeline
        }

        let expected = oldLeg.frame(at: anchorFrame.elapsedSeconds)
        guard close(expected.coordinate.distance(to: anchorFrame.coordinate)),
              close(abs(expected.distanceMeters - anchorFrame.distanceMeters)),
              close(abs((expected.modeledSpeedMPS ?? .infinity) - anchorSpeed)),
              close(suffixFirst.coordinate.distance(to: anchorFrame.coordinate)),
              close(abs(suffixFirst.distanceMeters - anchorFrame.distanceMeters)),
              close(abs(suffixSpeed - anchorSpeed)),
              close(suffixLast.coordinate.distance(to: oldLast.coordinate)),
              close(abs(suffixLast.distanceMeters - oldLast.distanceMeters)) else {
            throw ContractError.invalidTimeline
        }
    }

    private static func close(_ value: Double) -> Bool {
        value.isFinite && value <= tolerance
    }
}
