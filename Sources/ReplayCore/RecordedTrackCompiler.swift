import Foundation
import LocationContracts

/// Deterministic compiler for recorded GPX timelines. It never sorts, smooths,
/// queries providers, or invents movement across segment boundaries.
public struct RecordedTrackCompiler: RecordedTrackCompiling {
    public init() {}

    public func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline {
        if Task.isCancelled { throw ReplayError.cancelled }
        try validateResourceLimits(track)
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
                if Task.isCancelled { throw ReplayError.cancelled }
                let timestamp = try requireValidTimestamp(point)
                let elapsed = timestamp.timeIntervalSince(startTimestamp)
                guard elapsed.isFinite, elapsed >= 0 else {
                    throw ReplayError.invalidTimestamp
                }
                elapsedValues.append(elapsed)
            }

            var knots: [PlaybackFrame] = []
            knots.reserveCapacity(points.count)
            for (index, point) in points.enumerated() {
                if Task.isCancelled { throw ReplayError.cancelled }
                let distance = absoluteDistanceAtLegStart + geometry.cumulativeMeters[index]
                guard distance.isFinite, distance >= 0 else {
                    throw ReplayError.invalidTrack
                }
                knots.append(PlaybackFrame(
                    elapsedSeconds: elapsedValues[index],
                    coordinate: point.coordinate,
                    distanceMeters: distance,
                    modeledSpeedMPS: nil,
                    modeledCourseDegrees: nil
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

    public func compileDynamicSpeed(_ track: GPXTrack, maximumMetersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline {
        try compileDynamicSpeed(
            track,
            maximumMetersPerSecond: maximumMetersPerSecond,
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
        try compileGeneratedSpeed(
            track,
            referenceMetersPerSecond: metersPerSecond,
            gapPolicy: gapPolicy,
            cancellationProbe: cancellationProbe,
            speedForEdge: { _, _, _ in metersPerSecond }
        )
    }

    func compileDynamicSpeed(
        _ track: GPXTrack,
        maximumMetersPerSecond: Double,
        gapPolicy: GapPolicy,
        cancellationProbe: () -> Bool = { Task.isCancelled }
    ) throws -> Timeline {
        try compileGeneratedSpeed(
            track,
            referenceMetersPerSecond: maximumMetersPerSecond,
            gapPolicy: gapPolicy,
            cancellationProbe: cancellationProbe,
            speedForEdge: { edgeIndex, vertices, geometry in
                dynamicGeneratedSpeed(
                    edgeIndex: edgeIndex,
                    vertices: vertices,
                    geometry: geometry,
                    maximumMetersPerSecond: maximumMetersPerSecond
                )
            }
        )
    }

    private func compileGeneratedSpeed(
        _ track: GPXTrack,
        referenceMetersPerSecond: Double,
        gapPolicy: GapPolicy,
        cancellationProbe: () -> Bool,
        speedForEdge: (_ edgeIndex: Int, _ vertices: [GPXPoint], _ geometry: PathGeometry) -> Double
    ) throws -> Timeline {
        if cancellationProbe() { throw ReplayError.cancelled }
        guard referenceMetersPerSecond.isFinite, referenceMetersPerSecond > 0, referenceMetersPerSecond <= 100 else {
            throw ReplayError.invalidSpeed
        }
        try validateResourceLimits(track)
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
            var edgeSpeeds: [Double] = []
            edgeSpeeds.reserveCapacity(max(0, vertices.count - 1))
            if vertices.count > 1 {
                for index in 0..<(vertices.count - 1) {
                    if cancellationProbe() { throw ReplayError.cancelled }
                    let edgeDistance = geometry.cumulativeMeters[index + 1] - geometry.cumulativeMeters[index]
                    let edgeSpeed = speedForEdge(index, vertices, geometry)
                    let edgeElapsed = edgeDistance / edgeSpeed
                    guard edgeDistance.isFinite, edgeDistance > 0,
                          edgeSpeed.isFinite, edgeSpeed > 0, edgeSpeed <= 100,
                          edgeElapsed.isFinite, edgeElapsed > 0 else {
                        throw ReplayError.invalidTrack
                    }
                    edgeSpeeds.append(edgeSpeed)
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

                let modeledSpeed: Double?
                if vertices.count == 1 {
                    modeledSpeed = 0
                } else if index + 1 < vertices.count {
                    modeledSpeed = edgeSpeeds[index]
                } else {
                    modeledSpeed = edgeSpeeds[index - 1]
                }

                knots.append(PlaybackFrame(
                    elapsedSeconds: elapsedValues[index],
                    coordinate: point.coordinate,
                    distanceMeters: absoluteDistance,
                    modeledSpeedMPS: modeledSpeed,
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

    private func dynamicGeneratedSpeed(
        edgeIndex: Int,
        vertices: [GPXPoint],
        geometry: PathGeometry,
        maximumMetersPerSecond: Double
    ) -> Double {
        let edgeStart = geometry.cumulativeMeters[edgeIndex]
        let edgeEnd = geometry.cumulativeMeters[edgeIndex + 1]
        let centerDistance = (edgeStart + edgeEnd) / 2
        let curvatureDegrees = max(
            windowedCurvatureDegrees(at: centerDistance, geometry: geometry),
            max(
                turnDegrees(atVertex: edgeIndex, in: vertices),
                turnDegrees(atVertex: edgeIndex + 1, in: vertices)
            )
        )

        let factor: Double
        if curvatureDegrees >= 45 {
            factor = 0.35
        } else if curvatureDegrees >= 20 {
            factor = 0.55
        } else if curvatureDegrees >= 8 {
            factor = 0.75
        } else {
            factor = 1.0
        }
        return maximumMetersPerSecond * factor
    }

    private func windowedCurvatureDegrees(at distanceMeters: Double, geometry: PathGeometry) -> Double {
        guard geometry.totalMeters > 0 else { return 0 }
        let windowMeters = min(100, max(10, geometry.totalMeters / 4))
        let beforeDistance = max(0, distanceMeters - windowMeters)
        let afterDistance = min(geometry.totalMeters, distanceMeters + windowMeters)
        guard afterDistance > beforeDistance else { return 0 }

        let before = geometry.coordinate(at: beforeDistance)
        let middle = geometry.coordinate(at: distanceMeters)
        let after = geometry.coordinate(at: afterDistance)
        return bearingDeltaDegrees(
            before.bearing(to: middle),
            middle.bearing(to: after)
        )
    }

    private func bearingDeltaDegrees(_ first: Double?, _ second: Double?) -> Double {
        guard let first, let second else { return 0 }
        let difference = abs(second - first)
        return min(difference, 360 - difference)
    }

    private func turnDegrees(atVertex index: Int, in vertices: [GPXPoint]) -> Double {
        guard index > 0, index + 1 < vertices.count,
              let incoming = vertices[index - 1].coordinate.bearing(to: vertices[index].coordinate),
              let outgoing = vertices[index].coordinate.bearing(to: vertices[index + 1].coordinate) else {
            return 0
        }
        return bearingDeltaDegrees(incoming, outgoing)
    }

    private func validateResourceLimits(_ track: GPXTrack) throws {
        guard track.segments.count <= 4_096 else { throw ReplayError.resourceLimit }
        var count = 0
        for segment in track.segments {
            if Task.isCancelled { throw ReplayError.cancelled }
            guard segment.points.count <= GPXImporter.maximumPointCount - count else {
                throw ReplayError.resourceLimit
            }
            count += segment.points.count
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
