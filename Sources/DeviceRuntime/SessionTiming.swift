import Foundation

/// Overflow-safe monotonic time conversion and playback-progress helpers.
public enum SessionTiming {
    public static let nanosecondsPerSecond: UInt64 = 1_000_000_000

    public static func nanoseconds(fromSeconds seconds: Double) -> UInt64? {
        guard seconds.isFinite, seconds >= 0 else { return nil }
        let value = seconds * 1_000_000_000
        guard value.isFinite, value < 18_446_744_073_709_551_616 else { return nil }
        return UInt64(value.rounded(.down))
    }

    public static func seconds(fromNanoseconds nanoseconds: UInt64) -> Double {
        Double(nanoseconds) / 1_000_000_000
    }

    public static func checkedAdd(_ lhs: UInt64, _ rhs: UInt64) -> UInt64? {
        let result = lhs.addingReportingOverflow(rhs)
        return result.overflow ? nil : result.partialValue
    }

    public static func clampedAdd(_ lhs: UInt64, _ rhs: UInt64) -> UInt64 {
        checkedAdd(lhs, rhs) ?? UInt64.max
    }

    public static func duration(forNanosecondsSinceOrigin nanoseconds: UInt64) -> Duration? {
        let seconds = nanoseconds / nanosecondsPerSecond
        let remainder = nanoseconds % nanosecondsPerSecond
        guard seconds <= UInt64(Int64.max) else { return nil }
        return Duration(
            secondsComponent: Int64(seconds),
            attosecondsComponent: Int64(remainder) * 1_000_000_000
        )
    }

    public static func nanoseconds(fromDuration duration: Duration) -> UInt64 {
        let components = duration.components
        guard components.seconds > 0 || components.attoseconds > 0 else { return 0 }
        let secondsPart: UInt64
        if components.seconds <= 0 {
            secondsPart = 0
        } else {
            let multiplied = UInt64(components.seconds).multipliedReportingOverflow(by: nanosecondsPerSecond)
            secondsPart = multiplied.overflow ? UInt64.max : multiplied.partialValue
        }
        let attosPart = components.attoseconds > 0 ? UInt64(components.attoseconds) / 1_000_000_000 : 0
        return clampedAdd(secondsPart, attosPart)
    }

    /// Derives playback time from a frozen anchor and monotonic origin. It never counts callbacks.
    public static func elapsedSeconds(anchorSeconds: Double,
                                      originNanoseconds: UInt64,
                                      nowNanoseconds: UInt64,
                                      playbackRate: Double,
                                      durationSeconds: Double) -> Double {
        let upperBound = durationSeconds.isFinite ? max(0, durationSeconds) : Double.greatestFiniteMagnitude
        let anchor = min(max(0, anchorSeconds), upperBound)
        guard nowNanoseconds >= originNanoseconds,
              playbackRate.isFinite, playbackRate > 0 else {
            return anchor
        }
        let monotonicSeconds = seconds(fromNanoseconds: nowNanoseconds - originNanoseconds)
        let advanced = monotonicSeconds * playbackRate
        guard advanced.isFinite else { return upperBound }
        return min(anchor + advanced, upperBound)
    }
}
