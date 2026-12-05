import LocationContracts

public extension Timeline {
    func presentationSpeedMPS(for frame: PlaybackFrame?, legIndex: Int) -> Double? {
        guard let frame else { return nil }
        if let modeledSpeed = frame.modeledSpeedMPS {
            return modeledSpeed
        }
        guard legs.indices.contains(legIndex),
              frame.elapsedSeconds.isFinite,
              frame.elapsedSeconds >= 0 else {
            return nil
        }

        let leg = legs[legIndex]
        guard frame.elapsedSeconds <= leg.durationSeconds else { return nil }
        let windowStart = max(0, frame.elapsedSeconds - 5)
        let windowDuration = frame.elapsedSeconds - windowStart
        guard windowDuration >= 0.5 else { return nil }

        let currentDistance = leg.frame(at: frame.elapsedSeconds).distanceMeters
        let previousDistance = leg.frame(at: windowStart).distanceMeters
        let distance = currentDistance - previousDistance
        guard distance.isFinite, distance >= 0 else { return nil }
        return distance / windowDuration
    }
}
