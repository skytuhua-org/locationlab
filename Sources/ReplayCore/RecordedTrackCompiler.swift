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
            randomSeed: nil,
            cancellationProbe: { Task.isCancelled }
        )
    }

    public func compileDynamicSpeed(
        _ track: GPXTrack,
        maximumMetersPerSecond: Double,
        gapPolicy: GapPolicy,
        randomSeed: UInt64?
    ) throws -> Timeline {
        try compileDynamicSpeed(
            track,
            maximumMetersPerSecond: maximumMetersPerSecond,
            gapPolicy: gapPolicy,
            randomSeed: randomSeed,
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
        randomSeed: UInt64? = nil,
        cancellationProbe: () -> Bool = { Task.isCancelled }
    ) throws -> Timeline {
        if let seed = randomSeed {
            return try compileRandomizedDynamicSpeed(
                track,
                maximumMetersPerSecond: maximumMetersPerSecond,
                gapPolicy: gapPolicy,
                seed: seed,
                cancellationProbe: cancellationProbe
            )
        }
        var sharpTurnOrdinal = 0
        return try compileGeneratedSpeed(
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
            },
            dwellSecondsAtVertex: { vertexIndex, vertices, _ in
                guard turnDegrees(atVertex: vertexIndex, in: vertices) >= 55 else { return 0 }
                sharpTurnOrdinal += 1
                return dynamicRedLightDwellSeconds(sharpTurnOrdinal: sharpTurnOrdinal)
            }
        )
    }

    private struct SeededPRNG {
        private var state: UInt64
        init(seed: UInt64) { self.state = seed == 0 ? 0x9E3779B97F4A7C15 : seed }
        mutating func nextUInt64() -> UInt64 {
            state &+= 0x9E3779B97F4A7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
            z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
            return z ^ (z >> 31)
        }
        mutating func nextUnitDouble() -> Double {
            Double(nextUInt64() >> 11) / Double(1 << 53)
        }
    }

    private func compileRandomizedDynamicSpeed(
        _ track: GPXTrack,
        maximumMetersPerSecond: Double,
        gapPolicy: GapPolicy,
        seed: UInt64,
        cancellationProbe: () -> Bool
    ) throws -> Timeline {
        var rng = SeededPRNG(seed: seed)
        var lastStopDistance = -Double.infinity
        let phase = Double(seed % 360) * .pi / 180.0
        return try compileGeneratedSpeed(
            track,
            referenceMetersPerSecond: maximumMetersPerSecond,
            gapPolicy: gapPolicy,
            cancellationProbe: cancellationProbe,
            speedForEdge: { edgeIndex, vertices, geometry in
                let base = dynamicGeneratedSpeed(
                    edgeIndex: edgeIndex,
                    vertices: vertices,
                    geometry: geometry,
                    maximumMetersPerSecond: maximumMetersPerSecond
                )
                let dist = (geometry.cumulativeMeters[edgeIndex] + geometry.cumulativeMeters[edgeIndex + 1]) * 0.5
                let variation = 0.94 + 0.06 * sin(dist / 80.0 + phase)
                return min(maximumMetersPerSecond, max(1.0, base * variation))
            },
            dwellSecondsAtVertex: { vertexIndex, vertices, geometry in
                guard vertexIndex > 0, vertexIndex + 1 < vertices.count else { return 0 }
                let dist = geometry.cumulativeMeters[vertexIndex]
                guard dist >= 30, geometry.totalMeters - dist >= 30 else { return 0 }
                let turn = windowTurnDegrees(atVertex: vertexIndex, in: vertices, geometry: geometry)
                if turn >= 42, dist - lastStopDistance >= 100 {
                    if rng.nextUnitDouble() < 0.55 {
                        lastStopDistance = dist
                        return (5.0 + rng.nextUnitDouble() * 35.0).rounded()
                    }
                } else if dist - lastStopDistance >= 260 {
                    if rng.nextUnitDouble() < 0.30 {
                        lastStopDistance = dist
                        return (5.0 + rng.nextUnitDouble() * 35.0).rounded()
                    } else {
                        lastStopDistance = dist - 130
                    }
                }
                return 0
            }
        )
    }

    private func windowTurnDegrees(
        atVertex index: Int,
        in vertices: [GPXPoint],
        geometry: PathGeometry,
        windowMeters: Double = 25
    ) -> Double {
        guard index > 0, index + 1 < vertices.count else { return 0 }
        let currentDist = geometry.cumulativeMeters[index]
        var back = index - 1
        while back > 0 && currentDist - geometry.cumulativeMeters[back] < windowMeters {
            back -= 1
        }
        var forward = index + 1
        while forward + 1 < vertices.count && geometry.cumulativeMeters[forward] - currentDist < windowMeters {
            forward += 1
        }
        guard let incoming = vertices[back].coordinate.bearing(to: vertices[index].coordinate),
              let outgoing = vertices[index].coordinate.bearing(to: vertices[forward].coordinate) else {
            return turnDegrees(atVertex: index, in: vertices)
        }
        let diff = abs(outgoing - incoming)
        return max(turnDegrees(atVertex: index, in: vertices), min(diff, 360 - diff))
    }

    private func compileGeneratedSpeed(
        _ track: GPXTrack,
        referenceMetersPerSecond: Double,
        gapPolicy: GapPolicy,
        cancellationProbe: () -> Bool,
        speedForEdge: (_ edgeIndex: Int, _ vertices: [GPXPoint], _ geometry: PathGeometry) -> Double,
        dwellSecondsAtVertex: (_ vertexIndex: Int, _ vertices: [GPXPoint], _ geometry: PathGeometry) -> Double = { _, _, _ in 0 }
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

            let sourceGap = generatedSourceGap(
                previousFinalTimestamp: previousFinalTimestamp,
                currentFirstTimestamp: segment.points.first?.timestamp
            )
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
                }
            }

            var dwellByVertex = [Double](repeating: 0, count: vertices.count)
            for vertexIndex in vertices.indices {
                if cancellationProbe() { throw ReplayError.cancelled }
                let dwell = dwellSecondsAtVertex(vertexIndex, vertices, geometry)
                guard dwell.isFinite, dwell >= 0, dwell <= 120 else { throw ReplayError.invalidTrack }
                dwellByVertex[vertexIndex] = dwell
            }

            var knots: [PlaybackFrame] = []
            knots.reserveCapacity(vertices.count * 2)
            var elapsed = 0.0

            func appendKnot(vertexIndex: Int, elapsedSeconds: Double, speed: Double?, course: Double?) {
                let point = vertices[vertexIndex]
                let absoluteDistance = absoluteDistanceAtLegStart + geometry.cumulativeMeters[vertexIndex]
                knots.append(PlaybackFrame(
                    elapsedSeconds: elapsedSeconds,
                    coordinate: point.coordinate,
                    distanceMeters: absoluteDistance,
                    modeledSpeedMPS: speed,
                    modeledCourseDegrees: course
                ))
            }

            appendKnot(
                vertexIndex: 0,
                elapsedSeconds: 0,
                speed: vertices.count == 1 ? 0 : edgeSpeeds.first,
                course: vertices.count > 1 ? vertices[0].coordinate.bearing(to: vertices[1].coordinate) : nil
            )

            if vertices.count > 1 {
                for index in 0..<(vertices.count - 1) {
                    if cancellationProbe() { throw ReplayError.cancelled }
                    let edgeDistance = geometry.cumulativeMeters[index + 1] - geometry.cumulativeMeters[index]
                    let edgeSpeed = edgeSpeeds[index]
                    elapsed += edgeDistance / edgeSpeed
                    guard elapsed.isFinite, elapsed > 0 else { throw ReplayError.invalidTrack }

                    let vertexIndex = index + 1
                    let incomingCourse = vertices[index].coordinate.bearing(to: vertices[vertexIndex].coordinate)
                    let outgoingCourse = vertexIndex + 1 < vertices.count
                        ? vertices[vertexIndex].coordinate.bearing(to: vertices[vertexIndex + 1].coordinate)
                        : nil
                    let dwell = dwellByVertex[vertexIndex]

                    if dwell > 0 {
                        appendKnot(vertexIndex: vertexIndex, elapsedSeconds: elapsed, speed: 0, course: incomingCourse)
                        elapsed += dwell
                        guard elapsed.isFinite else { throw ReplayError.invalidTrack }
                        appendKnot(vertexIndex: vertexIndex, elapsedSeconds: elapsed, speed: 0, course: outgoingCourse ?? incomingCourse)
                    } else {
                        let speed = vertexIndex + 1 < vertices.count ? edgeSpeeds[vertexIndex] : edgeSpeed
                        appendKnot(vertexIndex: vertexIndex, elapsedSeconds: elapsed, speed: speed, course: outgoingCourse ?? incomingCourse)
                    }
                }
            }

            for knot in knots {
                guard knot.elapsedSeconds.isFinite, knot.distanceMeters.isFinite,
                      knot.elapsedSeconds >= 0, knot.distanceMeters >= 0 else {
                    throw ReplayError.invalidTrack
                }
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

    private func dynamicRedLightDwellSeconds(sharpTurnOrdinal: Int) -> Double {
        sharpTurnOrdinal.isMultiple(of: 2) ? 0 : 6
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
