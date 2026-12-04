import Foundation
import LocationContracts

/// Deterministic compiler for recorded GPX timelines. It never sorts, smooths,
/// queries providers, or invents movement across segment boundaries.
public struct RecordedTrackCompiler: RecordedTrackCompiling {
    public init() {}

    public func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline {
        if Task.isCancelled { throw ReplayError.cancelled }
        guard !track.segments.isEmpty else { throw ReplayError.invalidTrack }
        if gapPolicy == .reject, track.segments.count > 1 {
            throw ReplayError.multipleSegments
        }

        var legs: [TimelineLeg] = []
        legs.reserveCapacity(track.segments.count)
        var absoluteDistanceAtLegStart = 0.0
        var previousFinalTimestamp: Date?

        for segment in track.segments {
            if Task.isCancelled { throw ReplayError.cancelled }
            guard !segment.points.isEmpty else { throw ReplayError.invalidTrack }
            let points = try deduplicatedRecordedPoints(segment.points)
            try validateRecordedOrder(points)

            let coordinates = points.map(\.coordinate)
            let geometry: PathGeometry
            do {
                geometry = try PathGeometry(vertices: coordinates)
            } catch {
                throw ReplayError.invalidTrack
            }

            let gap = try validatedSourceGap(
                previousFinalTimestamp: previousFinalTimestamp,
                currentFirstTimestamp: points[0].timestamp
            )
            let startTimestamp = try requireValidTimestamp(points[0])
            var elapsedValues: [Double] = []
            elapsedValues.reserveCapacity(points.count)
            for point in points {
                let timestamp = try requireValidTimestamp(point)
                let elapsed = timestamp.timeIntervalSince(startTimestamp)
                guard elapsed.isFinite, elapsed >= 0 else {
                    throw ReplayError.invalidTimestamp
                }
                elapsedValues.append(elapsed)
            }

            var knots: [PlaybackFrame] = []
            knots.reserveCapacity(points.count)
            var intervalSpeeds: [Double] = []
            var intervalCourses: [Double?] = []
            if points.count > 1 {
                intervalSpeeds.reserveCapacity(points.count - 1)
                intervalCourses.reserveCapacity(points.count - 1)
                for index in 0..<(points.count - 1) {
                    let intervalElapsed = elapsedValues[index + 1] - elapsedValues[index]
                    let intervalDistance = geometry.cumulativeMeters[index + 1] - geometry.cumulativeMeters[index]
                    guard intervalElapsed > 0, intervalElapsed.isFinite,
                          intervalDistance.isFinite, intervalDistance >= 0 else {
                        throw ReplayError.invalidTrack
                    }
                    intervalSpeeds.append(intervalDistance / intervalElapsed)
                    intervalCourses.append(points[index].coordinate.bearing(to: points[index + 1].coordinate))
                }
            }

            for (index, point) in points.enumerated() {
                let distance = absoluteDistanceAtLegStart + geometry.cumulativeMeters[index]
                guard distance.isFinite, distance >= 0 else {
                    throw ReplayError.invalidTrack
                }
                let speed: Double?
                let course: Double?
                if index < intervalSpeeds.count {
                    speed = intervalSpeeds[index]
                    course = intervalCourses[index]
                } else if !intervalSpeeds.isEmpty {
                    speed = intervalSpeeds[intervalSpeeds.count - 1]
                    course = intervalCourses[intervalCourses.count - 1]
                } else {
                    speed = nil
                    course = nil
                }
                knots.append(PlaybackFrame(
                    elapsedSeconds: elapsedValues[index],
                    coordinate: point.coordinate,
                    distanceMeters: distance,
                    modeledSpeedMPS: speed,
                    modeledCourseDegrees: course
                ))
            }

            let leg: TimelineLeg
            do {
                leg = try TimelineLeg(knots: knots, sourceGapBeforeSeconds: gap)
            } catch {
                throw ReplayError.invalidTrack
            }
            legs.append(leg)
            absoluteDistanceAtLegStart = try finalDistance(of: leg)
            previousFinalTimestamp = try requireValidTimestamp(points[points.count - 1])
        }

        do {
            return try Timeline(source: .recordedGPX, legs: legs)
        } catch {
            throw ReplayError.invalidTrack
        }
    }

    public func compileConstantSpeed(_ track: GPXTrack, metersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline {
        try compileConstantSpeed(
            track,
            metersPerSecond: metersPerSecond,
            gapPolicy: gapPolicy,
            cancellationProbe: { Task.isCancelled }
        )
    }

    func compileConstantSpeed(
        _ track: GPXTrack,
        metersPerSecond: Double,
        gapPolicy: GapPolicy,
        cancellationProbe: () -> Bool
    ) throws -> Timeline {
        if cancellationProbe() { throw ReplayError.cancelled }
        guard metersPerSecond.isFinite, metersPerSecond > 0, metersPerSecond <= 100 else {
            throw ReplayError.invalidSpeed
        }
        guard !track.segments.isEmpty else { throw ReplayError.invalidTrack }
        if gapPolicy == .reject, track.segments.count > 1 {
            throw ReplayError.multipleSegments
        }

        var legs: [TimelineLeg] = []
        legs.reserveCapacity(track.segments.count)
        var absoluteDistanceAtLegStart = 0.0
        var previousFinalTimestamp: Date?

        for segment in track.segments {
            if cancellationProbe() { throw ReplayError.cancelled }
            guard !segment.points.isEmpty else { throw ReplayError.invalidTrack }

            var vertices: [GPXPoint] = []
            vertices.reserveCapacity(segment.points.count)
            for point in segment.points {
                if cancellationProbe() { throw ReplayError.cancelled }
                if vertices.last?.coordinate == point.coordinate { continue }
                vertices.append(point)
            }

            let geometry: PathGeometry
            do {
                geometry = try PathGeometry(vertices: vertices.map(\.coordinate))
            } catch {
                throw ReplayError.invalidTrack
            }

            var elapsedValues = [0.0]
            elapsedValues.reserveCapacity(vertices.count)
            if vertices.count > 1 {
                for index in 0..<(vertices.count - 1) {
                    if cancellationProbe() { throw ReplayError.cancelled }
                    let edgeDistance = geometry.cumulativeMeters[index + 1] - geometry.cumulativeMeters[index]
                    let edgeElapsed = edgeDistance / metersPerSecond
                    guard edgeDistance.isFinite, edgeDistance > 0,
                          edgeElapsed.isFinite, edgeElapsed > 0 else {
                        throw ReplayError.invalidTrack
                    }
                    let nextElapsed = elapsedValues[elapsedValues.count - 1] + edgeElapsed
                    guard nextElapsed.isFinite, nextElapsed > elapsedValues[elapsedValues.count - 1] else {
                        throw ReplayError.invalidTrack
                    }
                    elapsedValues.append(nextElapsed)
                }
            }

            let sourceGap = generatedSourceGap(
                previousFinalTimestamp: previousFinalTimestamp,
                currentFirstTimestamp: segment.points.first?.timestamp
            )
            var knots: [PlaybackFrame] = []
            knots.reserveCapacity(vertices.count)
            for (index, point) in vertices.enumerated() {
                if cancellationProbe() { throw ReplayError.cancelled }
                let absoluteDistance = absoluteDistanceAtLegStart + geometry.cumulativeMeters[index]
                guard absoluteDistance.isFinite, absoluteDistance >= 0 else {
                    throw ReplayError.invalidTrack
                }

                let course: Double?
                if vertices.count == 1 {
                    course = nil
                } else if index + 1 < vertices.count {
                    course = point.coordinate.bearing(to: vertices[index + 1].coordinate)
                } else {
                    course = vertices[index - 1].coordinate.bearing(to: point.coordinate)
                }

                knots.append(PlaybackFrame(
                    elapsedSeconds: elapsedValues[index],
                    coordinate: point.coordinate,
                    distanceMeters: absoluteDistance,
                    modeledSpeedMPS: vertices.count == 1 ? nil : metersPerSecond,
                    modeledCourseDegrees: course
                ))
            }

            let leg: TimelineLeg
            do {
                leg = try TimelineLeg(knots: knots, sourceGapBeforeSeconds: sourceGap)
            } catch {
                throw ReplayError.invalidTrack
            }
            legs.append(leg)
            absoluteDistanceAtLegStart = try finalDistance(of: leg)
            previousFinalTimestamp = segment.points[segment.points.count - 1].timestamp
        }

        do {
            return try Timeline(source: .generatedGPX, legs: legs)
        } catch {
            throw ReplayError.invalidTrack
        }
    }

    private func generatedSourceGap(previousFinalTimestamp: Date?, currentFirstTimestamp: Date?) -> Double? {
        guard let previousFinalTimestamp, let currentFirstTimestamp else { return nil }
        let gap = currentFirstTimestamp.timeIntervalSince(previousFinalTimestamp)
        guard gap.isFinite, gap >= 0 else { return nil }
        return gap
    }

    private func deduplicatedRecordedPoints(_ points: [GPXPoint]) throws -> [GPXPoint] {
        var retained: [GPXPoint] = []
        retained.reserveCapacity(points.count)
        for point in points {
            if Task.isCancelled { throw ReplayError.cancelled }
            _ = try requireValidTimestamp(point)
            if let last = retained.last,
               last.coordinate == point.coordinate,
               last.timestamp == point.timestamp {
                continue
            }
            retained.append(point)
        }
        return retained
    }

    private func validateRecordedOrder(_ points: [GPXPoint]) throws {
        guard points.count > 1 else { return }
        for index in 1..<points.count {
            if Task.isCancelled { throw ReplayError.cancelled }
            let previous = points[index - 1]
            let current = points[index]
            let previousTimestamp = try requireValidTimestamp(previous)
            let currentTimestamp = try requireValidTimestamp(current)
            let elapsed = currentTimestamp.timeIntervalSince(previousTimestamp)
            guard elapsed.isFinite else { throw ReplayError.invalidTimestamp }
            let distance = previous.coordinate.distance(to: current.coordinate)
            guard distance.isFinite else { throw ReplayError.invalidTrack }

            if elapsed < 0 {
                throw ReplayError.nonMonotonicTimestamp
            }
            let moved = previous.coordinate != current.coordinate
            if elapsed == 0 {
                if moved { throw ReplayError.equalTimeConflict }
                continue
            }
            if moved, distance / elapsed > 100 {
                throw ReplayError.extremeJump
            }
        }
    }

    private func validatedSourceGap(
        previousFinalTimestamp: Date?,
        currentFirstTimestamp: Date?
    ) throws -> Double? {
        guard let previousFinalTimestamp, let currentFirstTimestamp else { return nil }
        let gap = currentFirstTimestamp.timeIntervalSince(previousFinalTimestamp)
        guard gap.isFinite else { throw ReplayError.invalidTimestamp }
        guard gap >= 0 else { throw ReplayError.nonMonotonicTimestamp }
        return gap
    }

    private func requireValidTimestamp(_ point: GPXPoint) throws -> Date {
        guard let timestamp = point.timestamp else { throw ReplayError.missingTimestamp }
        guard timestamp.timeIntervalSince1970.isFinite else { throw ReplayError.invalidTimestamp }
        return timestamp
    }

    private func finalDistance(of leg: TimelineLeg) throws -> Double {
        guard let distance = leg.knots.last?.distanceMeters, distance.isFinite else {
            throw ReplayError.invalidTrack
        }
        return distance
    }
}
