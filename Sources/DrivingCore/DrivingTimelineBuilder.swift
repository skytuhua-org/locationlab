import Foundation
import LocationContracts

/// Integrates the precomputed speed envelope into one continuous, dense timeline.
/// Moving cells use constant acceleration; time samples are emitted at most every
/// 0.25 seconds inside moving cells and exactly at every grid and original-vertex
/// boundary represented by the grid.
enum DrivingTimelineBuilder {
    private static let maximumTimeStep = 0.25
    private static let epsilon = 1e-10

    static func build(plan: SpeedPlan, geometry: PathGeometry) throws -> TimelineLeg {
        let nodes = plan.nodes
        let speeds = plan.speeds
        guard nodes.count == speeds.count, nodes.count >= 2 else { throw DrivingError.infeasibleProfile }

        var totalDuration = nodes.reduce(0.0) { $0 + $1.dwellDurations.reduce(0, +) }
        var estimatedKnots = 1 + nodes.reduce(0) { $0 + $1.dwellDurations.count }
        var cellDurations: [Double] = []
        cellDurations.reserveCapacity(nodes.count - 1)

        for index in 0..<(nodes.count - 1) {
            if Task.isCancelled { throw DrivingError.cancelled }
            let ds = nodes[index + 1].distance - nodes[index].distance
            guard ds > epsilon, ds.isFinite else { throw DrivingError.infeasibleProfile }
            let v0 = speeds[index]
            let v1 = speeds[index + 1]
            guard v0 + v1 > 0 else { throw DrivingError.infeasibleProfile }
            let dt = 2 * ds / (v0 + v1)
            guard dt.isFinite, dt > 0 else { throw DrivingError.infeasibleProfile }
            totalDuration += dt
            guard totalDuration <= RouteValidator.maximumDurationSeconds else {
                throw DrivingError.responseLimitExceeded
            }
            cellDurations.append(dt)
            let estimate = ceil(dt / maximumTimeStep)
            guard estimate.isFinite, estimate <= Double(RouteValidator.maximumGeneratedKnots - estimatedKnots) else {
                throw DrivingError.responseLimitExceeded
            }
            estimatedKnots += max(1, Int(estimate))
            guard estimatedKnots <= RouteValidator.maximumGeneratedKnots else {
                throw DrivingError.responseLimitExceeded
            }
        }

        var knots: [PlaybackFrame] = []
        knots.reserveCapacity(estimatedKnots)
        var elapsed = 0.0

        func courseForCell(_ index: Int) -> Double? {
            nodes[index].coordinate.bearing(to: nodes[index + 1].coordinate)
        }

        func appendFrame(
            time: Double,
            nodeDistance: Double,
            coordinate: Coordinate,
            speed: Double,
            course: Double?
        ) {
            knots.append(PlaybackFrame(
                elapsedSeconds: time,
                coordinate: coordinate,
                distanceMeters: nodeDistance,
                modeledSpeedMPS: speed,
                modeledCourseDegrees: course
            ))
        }

        func appendDwells(at nodeIndex: Int) {
            for duration in nodes[nodeIndex].dwellDurations {
                elapsed += duration
                appendFrame(
                    time: elapsed,
                    nodeDistance: nodes[nodeIndex].distance,
                    coordinate: nodes[nodeIndex].coordinate,
                    speed: 0,
                    course: nil
                )
            }
        }

        appendFrame(
            time: 0,
            nodeDistance: nodes[0].distance,
            coordinate: nodes[0].coordinate,
            speed: speeds[0],
            course: nodes.count > 1 ? courseForCell(0) : nil
        )
        appendDwells(at: 0)

        for index in 0..<(nodes.count - 1) {
            let ds = nodes[index + 1].distance - nodes[index].distance
            let dt = cellDurations[index]
            let v0 = speeds[index]
            let v1 = speeds[index + 1]
            let acceleration = (v1 - v0) / dt
            let course = courseForCell(index)

            var localTime = maximumTimeStep
            while localTime < dt - epsilon {
                if Task.isCancelled { throw DrivingError.cancelled }
                let traveled = max(0, min(ds, v0 * localTime + 0.5 * acceleration * localTime * localTime))
                let distance = nodes[index].distance + traveled
                appendFrame(
                    time: elapsed + localTime,
                    nodeDistance: distance,
                    coordinate: geometry.coordinate(at: distance),
                    speed: max(0, v0 + acceleration * localTime),
                    course: course
                )
                localTime += maximumTimeStep
            }

            elapsed += dt
            appendFrame(
                time: elapsed,
                nodeDistance: nodes[index + 1].distance,
                coordinate: nodes[index + 1].coordinate,
                speed: v1,
                course: course
            )
            appendDwells(at: index + 1)
        }

        guard let last = knots.last, last.distanceMeters == nodes.last?.distance else {
            throw DrivingError.infeasibleProfile
        }
        return try TimelineLeg(knots: knots)
    }
}
