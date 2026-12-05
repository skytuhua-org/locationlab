import Foundation
import LocationContracts

struct MotionNode: Equatable, Sendable {
    var distance: Double
    var coordinate: Coordinate
    var isOriginalVertex: Bool
    var dwellDurations: [Double]
}

struct MotionGrid: Sendable {
    var nodes: [MotionNode]
}

struct SpeedPlan: Sendable {
    var nodes: [MotionNode]
    var speeds: [Double]
    var warnings: [String]
}

enum SpeedPlanner {
    private static let distanceTolerance = 1e-9

    static func plan(route: RoutePlan, profile: VehicleProfile, dynamicTraffic: DynamicTrafficOptions? = nil) throws -> SpeedPlan {
        let geometry = try RouteValidator.validate(route)
        var grid = try buildGrid(route: route, geometry: geometry, startDistance: 0, anchorCoordinate: nil)
        let references = referenceSpeeds(route: route, geometry: geometry, profile: profile)
        var junctionSpeedMultipliers: [Int: Double] = [:]
        if let dynamicTraffic {
            junctionSpeedMultipliers = applyDynamicTraffic(to: &grid, geometry: geometry, options: dynamicTraffic)
        }
        var softTargets = nodeTargets(grid: grid, route: route, geometry: geometry, edgeReferences: references.speeds, profile: profile)
        if let dynamicTraffic {
            applyDynamicTargets(
                &softTargets,
                grid: grid,
                profile: profile,
                junctionMultipliers: junctionSpeedMultipliers,
                options: dynamicTraffic
            )
        }
        var hardCaps = hardCaps(grid: grid, route: route, geometry: geometry, profile: profile, forceStartZero: true)
        propagateBackward(&hardCaps, grid: grid, braking: profile.brakingMPS2)
        propagateForward(&hardCaps, grid: grid, acceleration: profile.accelerationMPS2)

        var speeds = zip(softTargets, hardCaps).map { min($0, $1) }
        propagateBackward(&speeds, grid: grid, braking: profile.brakingMPS2)
        propagateForward(&speeds, grid: grid, acceleration: profile.accelerationMPS2)
        if !speeds.isEmpty {
            speeds[0] = 0
            speeds[speeds.count - 1] = 0
        }
        try verify(speeds: speeds, grid: grid, profile: profile)
        guard speeds.contains(where: { $0 > 0.000001 }) else { throw DrivingError.infeasibleProfile }
        return SpeedPlan(nodes: grid.nodes, speeds: speeds, warnings: references.warnings)
    }

    static func planRemaining(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame) throws -> SpeedPlan {
        let geometry = try RouteValidator.validate(route)
        guard anchor.elapsedSeconds.isFinite, anchor.elapsedSeconds >= 0,
              anchor.distanceMeters.isFinite, anchor.distanceMeters > 0 else { throw DrivingError.anchorOffPath }
        guard anchor.distanceMeters < geometry.totalMeters - 0.000001 else { throw DrivingError.anchorPastEnd }
        guard let anchorSpeed = anchor.modeledSpeedMPS else { throw DrivingError.missingAnchorSpeed }
        guard anchorSpeed.isFinite, anchorSpeed > 0 else { throw DrivingError.missingAnchorSpeed }
        let expected = geometry.coordinate(at: anchor.distanceMeters)
        guard expected.distance(to: anchor.coordinate) <= 0.01 else { throw DrivingError.anchorOffPath }
        guard !hasPositiveDwell(route: route, geometry: geometry, at: anchor.distanceMeters) else {
            throw DrivingError.infeasibleAnchor
        }

        let grid = try buildGrid(route: route, geometry: geometry, startDistance: anchor.distanceMeters, anchorCoordinate: anchor.coordinate)
        guard grid.nodes.count >= 2 else { throw DrivingError.infeasibleAnchor }
        let references = referenceSpeeds(route: route, geometry: geometry, profile: profile)
        let softTargets = nodeTargets(grid: grid, route: route, geometry: geometry, edgeReferences: references.speeds, profile: profile)
        var hardFeasible = hardCaps(grid: grid, route: route, geometry: geometry, profile: profile, forceStartZero: false)
        propagateBackward(&hardFeasible, grid: grid, braking: profile.brakingMPS2)
        guard anchorSpeed <= hardFeasible[0] || anchorSpeed * anchorSpeed - hardFeasible[0] * hardFeasible[0] <= 1e-8 else { throw DrivingError.infeasibleAnchor }

        var softEnvelope = zip(softTargets, hardFeasible).map { min($0, $1) }
        propagateBackward(&softEnvelope, grid: grid, braking: profile.brakingMPS2)

        var speeds = Array(repeating: 0.0, count: grid.nodes.count)
        speeds[0] = anchorSpeed
        for index in 1..<grid.nodes.count {
            let ds = grid.nodes[index].distance - grid.nodes[index - 1].distance
            guard ds > distanceTolerance else { throw DrivingError.infeasibleAnchor }
            if Task.isCancelled { throw DrivingError.cancelled }
            let desired = min(softEnvelope[index], hardFeasible[index])
            let accelerationLimit = sqrt(max(0, speeds[index - 1] * speeds[index - 1] + 2 * profile.accelerationMPS2 * ds))
            let brakingFloor = sqrt(max(0, speeds[index - 1] * speeds[index - 1] - 2 * profile.brakingMPS2 * ds))
            var speed = min(desired, accelerationLimit)
            if speed < brakingFloor { speed = brakingFloor }
            if speed > hardFeasible[index] {
                if speed * speed - hardFeasible[index] * hardFeasible[index] <= 1e-8 {
                    speed = hardFeasible[index]
                } else {
                    throw DrivingError.infeasibleAnchor
                }
            }
            speeds[index] = speed
        }
        if let last = speeds.last {
            guard last <= 1e-8 else { throw DrivingError.infeasibleAnchor }
            speeds[speeds.count - 1] = 0
        }
        try verify(speeds: speeds, grid: grid, profile: profile)
        return SpeedPlan(nodes: grid.nodes, speeds: speeds, warnings: references.warnings)
    }

    private static func buildGrid(
        route: RoutePlan,
        geometry: PathGeometry,
        startDistance: Double,
        anchorCoordinate: Coordinate?
    ) throws -> MotionGrid {
        var estimatedNodes = 0
        for index in 0..<route.annotations.count {
            if Task.isCancelled { throw DrivingError.cancelled }
            let start = geometry.cumulativeMeters[index]
            let end = geometry.cumulativeMeters[index + 1]
            let length = end - max(start, startDistance)
            guard length > distanceTolerance else { continue }
            let divisionEstimate = ceil(length / 5)
            guard divisionEstimate.isFinite, divisionEstimate < Double(RouteValidator.maximumGeneratedKnots) else {
                throw DrivingError.responseLimitExceeded
            }
            estimatedNodes += max(2, Int(divisionEstimate)) + 1
            if estimatedNodes > RouteValidator.maximumGeneratedKnots { throw DrivingError.responseLimitExceeded }
        }
        guard estimatedNodes > 0 else { throw DrivingError.unsupportedZeroDistanceRoute }

        var nodes: [MotionNode] = []
        nodes.reserveCapacity(min(estimatedNodes, RouteValidator.maximumGeneratedKnots))

        func appendNode(distance: Double, coordinate: Coordinate, isOriginalVertex: Bool) {
            if let lastIndex = nodes.indices.last, abs(nodes[lastIndex].distance - distance) <= distanceTolerance,
               nodes[lastIndex].coordinate == coordinate {
                nodes[lastIndex].isOriginalVertex = nodes[lastIndex].isOriginalVertex || isOriginalVertex
                return
            }
            nodes.append(MotionNode(distance: distance, coordinate: coordinate, isOriginalVertex: isOriginalVertex, dwellDurations: []))
        }

        for edgeIndex in 0..<route.annotations.count {
            if Task.isCancelled { throw DrivingError.cancelled }
            let edgeStart = geometry.cumulativeMeters[edgeIndex]
            let edgeEnd = geometry.cumulativeMeters[edgeIndex + 1]
            let edgeLength = edgeEnd - edgeStart
            if edgeLength <= distanceTolerance {
                if let dwell = route.annotations[edgeIndex].durationSeconds, dwell > 0, edgeEnd >= startDistance {
                    let coordinate = route.vertices[edgeIndex]
                    appendNode(distance: edgeEnd, coordinate: coordinate, isOriginalVertex: true)
                    if !nodes.isEmpty { nodes[nodes.count - 1].dwellDurations.append(dwell) }
                }
                continue
            }

            let segmentStart = max(edgeStart, startDistance)
            let segmentEnd = edgeEnd
            guard segmentEnd > segmentStart + distanceTolerance else { continue }
            let segmentLength = segmentEnd - segmentStart
            let divisions = max(2, Int(ceil(segmentLength / 5)))
            let startsAtOriginalVertex = abs(segmentStart - edgeStart) <= distanceTolerance
            let startCoordinate: Coordinate
            if let anchorCoordinate, abs(segmentStart - startDistance) <= distanceTolerance {
                startCoordinate = anchorCoordinate
            } else {
                startCoordinate = startsAtOriginalVertex ? route.vertices[edgeIndex] : geometry.coordinate(at: segmentStart)
            }
            appendNode(distance: segmentStart, coordinate: startCoordinate, isOriginalVertex: startsAtOriginalVertex)

            for step in 1...divisions {
                if Task.isCancelled { throw DrivingError.cancelled }
                let distance = segmentStart + segmentLength * Double(step) / Double(divisions)
                let isEnd = step == divisions
                let coordinate = isEnd ? route.vertices[edgeIndex + 1] : geometry.coordinate(at: distance)
                appendNode(distance: distance, coordinate: coordinate, isOriginalVertex: isEnd)
            }
        }

        // Grid construction is already in path order. Sorting equal-distance nodes can
        // move dwell boundaries. Reject inconsistent geometry instead of reordering it.
        guard nodes.count <= RouteValidator.maximumGeneratedKnots else { throw DrivingError.responseLimitExceeded }
        guard nodes.count >= 2 else { throw DrivingError.unsupportedZeroDistanceRoute }
        var positiveDistance = false
        for (a, b) in zip(nodes, nodes.dropFirst()) where b.distance > a.distance + distanceTolerance {
            positiveDistance = true
            break
        }
        guard positiveDistance else { throw DrivingError.unsupportedZeroDistanceRoute }
        return MotionGrid(nodes: nodes)
    }

    private static func referenceSpeeds(
        route: RoutePlan,
        geometry: PathGeometry,
        profile: VehicleProfile
    ) -> (speeds: [Double], warnings: [String]) {
        var speeds: [Double] = []
        var warnings: [String] = []
        var usesFallback = false
        var hasMismatch = false
        for index in 0..<route.annotations.count {
            let annotation = route.annotations[index]
            let actual = geometry.cumulativeMeters[index + 1] - geometry.cumulativeMeters[index]
            var reference: Double
            if let duration = annotation.durationSeconds, duration > 0, actual > 0 {
                if let providerDistance = annotation.providerDistanceMeters, providerDistance > 0 {
                    let mismatch = abs(providerDistance - actual) / actual
                    if mismatch > 0.10 { hasMismatch = true }
                    reference = (mismatch <= 0.10 ? providerDistance : actual) / duration
                } else {
                    if annotation.providerDistanceMeters == 0 { hasMismatch = true }
                    reference = actual / duration
                }
            } else if actual > 0 {
                usesFallback = usesFallback || annotation.durationSeconds == nil
                reference = profile.fallbackSpeedMPS
            } else {
                reference = 0
            }
            reference = min(reference, profile.maximumSpeedMPS)
            if let limit = annotation.speedLimitMPS { reference = min(reference, limit) }
            speeds.append(reference)
        }
        if usesFallback { warnings.append(DrivingWarning.missingTimingFallback) }
        if hasMismatch { warnings.append(DrivingWarning.providerDistanceMismatch) }
        return (speeds, warnings)
    }

    private static func nodeTargets(
        grid: MotionGrid,
        route: RoutePlan,
        geometry: PathGeometry,
        edgeReferences: [Double],
        profile: VehicleProfile
    ) -> [Double] {
        let nodes = grid.nodes
        return nodes.indices.map { index in
            if index == 0 || index == nodes.count - 1 || !nodes[index].dwellDurations.isEmpty { return 0.0 }
            var candidates: [Double] = []
            if index > 0, nodes[index].distance > nodes[index - 1].distance + distanceTolerance {
                candidates.append(edgeReferences[edgeIndex(at: midpoint(between: nodes[index - 1].distance, and: nodes[index].distance), geometry: geometry)])
            }
            if index + 1 < nodes.count, nodes[index + 1].distance > nodes[index].distance + distanceTolerance {
                candidates.append(edgeReferences[edgeIndex(at: midpoint(between: nodes[index].distance, and: nodes[index + 1].distance), geometry: geometry)])
            }
            return candidates.min() ?? profile.fallbackSpeedMPS
        }
    }

    private static func hardCaps(
        grid: MotionGrid,
        route: RoutePlan,
        geometry: PathGeometry,
        profile: VehicleProfile,
        forceStartZero: Bool
    ) -> [Double] {
        let nodes = grid.nodes
        return nodes.indices.map { index in
            if (index == 0 && forceStartZero) || index == nodes.count - 1 || !nodes[index].dwellDurations.isEmpty { return 0.0 }
            var cap = profile.maximumSpeedMPS
            if index > 0, nodes[index].distance > nodes[index - 1].distance + distanceTolerance {
                let edge = edgeIndex(at: midpoint(between: nodes[index - 1].distance, and: nodes[index].distance), geometry: geometry)
                if let limit = route.annotations[edge].speedLimitMPS { cap = min(cap, limit) }
            }
            if index + 1 < nodes.count, nodes[index + 1].distance > nodes[index].distance + distanceTolerance {
                let edge = edgeIndex(at: midpoint(between: nodes[index].distance, and: nodes[index + 1].distance), geometry: geometry)
                if let limit = route.annotations[edge].speedLimitMPS { cap = min(cap, limit) }
            }
            if let radius = curvatureRadius(nodes: nodes, index: index) {
                if radius <= 0 { return 0.0 }
                cap = min(cap, sqrt(profile.lateralAccelerationMPS2 * radius))
            }
            return cap
        }
    }

    private static func propagateBackward(_ speeds: inout [Double], grid: MotionGrid, braking: Double) {
        let nodes = grid.nodes
        guard speeds.count > 1 else { return }
        for index in stride(from: speeds.count - 2, through: 0, by: -1) {
            let ds = nodes[index + 1].distance - nodes[index].distance
            guard ds > distanceTolerance else { continue }
            speeds[index] = min(speeds[index], sqrt(max(0, speeds[index + 1] * speeds[index + 1] + 2 * braking * ds)))
        }
    }

    private static func propagateForward(_ speeds: inout [Double], grid: MotionGrid, acceleration: Double) {
        let nodes = grid.nodes
        guard speeds.count > 1 else { return }
        for index in 1..<speeds.count {
            let ds = nodes[index].distance - nodes[index - 1].distance
            guard ds > distanceTolerance else { continue }
            speeds[index] = min(speeds[index], sqrt(max(0, speeds[index - 1] * speeds[index - 1] + 2 * acceleration * ds)))
        }
    }

    private static func verify(speeds: [Double], grid: MotionGrid, profile: VehicleProfile) throws {
        let nodes = grid.nodes
        guard speeds.allSatisfy({ $0.isFinite && $0 >= 0 }) else { throw DrivingError.infeasibleProfile }
        for index in 1..<speeds.count {
            let ds = nodes[index].distance - nodes[index - 1].distance
            guard ds > distanceTolerance else { continue }
            let v0 = speeds[index - 1]
            let v1 = speeds[index]
            guard v1 * v1 - v0 * v0 <= 2 * profile.accelerationMPS2 * ds + 1e-8,
                  v0 * v0 - v1 * v1 <= 2 * profile.brakingMPS2 * ds + 1e-8 else {
                throw DrivingError.infeasibleProfile
            }
        }
    }

    private static func edgeIndex(at distance: Double, geometry: PathGeometry) -> Int {
        var lo = 1
        var hi = geometry.cumulativeMeters.count - 1
        while lo < hi {
            let mid = lo + (hi - lo) / 2
            if geometry.cumulativeMeters[mid] <= distance { lo = mid + 1 } else { hi = mid }
        }
        return max(0, lo - 1)
    }

    private static func midpoint(between a: Double, and b: Double) -> Double {
        a + (b - a) / 2
    }

    private static func hasPositiveDwell(route: RoutePlan, geometry: PathGeometry, at distance: Double) -> Bool {
        for index in 0..<route.annotations.count {
            let start = geometry.cumulativeMeters[index]
            let end = geometry.cumulativeMeters[index + 1]
            if end - start <= distanceTolerance,
               abs(end - distance) <= 0.001,
               (route.annotations[index].durationSeconds ?? 0) > 0 {
                return true
            }
        }
        return false
    }

    private static func curvatureRadius(nodes: [MotionNode], index: Int) -> Double? {
        guard index > 0, index + 1 < nodes.count else { return nil }
        let previous = planar(nodes[index - 1].coordinate, origin: nodes[index].coordinate)
        let current = planar(nodes[index].coordinate, origin: nodes[index].coordinate)
        let next = planar(nodes[index + 1].coordinate, origin: nodes[index].coordinate)
        _ = current

        let incoming = (x: -previous.x, y: -previous.y)
        let outgoing = (x: next.x, y: next.y)
        let incomingLength = hypot(incoming.x, incoming.y)
        let outgoingLength = hypot(outgoing.x, outgoing.y)
        guard incomingLength > 0.000001, outgoingLength > 0.000001 else { return nil }

        let ax = hypot(previous.x, previous.y)
        let bc = hypot(next.x, next.y)
        let ca = hypot(next.x - previous.x, next.y - previous.y)
        let doubledArea = abs(previous.x * next.y - previous.y * next.x)
        let dot = (incoming.x * outgoing.x + incoming.y * outgoing.y) / (incomingLength * outgoingLength)
        if doubledArea <= 1e-8 * max(ax * bc, 1e-12) {
            if dot < -0.99 { return 0 }
            if dot < -0.5 { return min(incomingLength, outgoingLength) / 4 }
            return nil
        }
        let radius = ax * bc * ca / (2 * doubledArea)
        guard radius.isFinite else { return nil }
        if dot < -0.5 { return min(radius, min(incomingLength, outgoingLength) / 4) }
        return radius
    }

    private static func planar(_ coordinate: Coordinate, origin: Coordinate) -> (x: Double, y: Double) {
        let meanLatitude = (coordinate.latitude + origin.latitude) * 0.5 * .pi / 180
        let longitudeDelta = (coordinate.longitude - origin.longitude + 540).truncatingRemainder(dividingBy: 360) - 180
        let x = longitudeDelta * .pi / 180 * Coordinate.earthRadiusMeters * cos(meanLatitude)
        let y = (coordinate.latitude - origin.latitude) * .pi / 180 * Coordinate.earthRadiusMeters
        return (x, y)
    }

    private struct SeededGenerator {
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

    private static func turnAngleDegrees(nodes: [MotionNode], index: Int) -> Double {
        guard index > 0, index + 1 < nodes.count,
              let incoming = nodes[index - 1].coordinate.bearing(to: nodes[index].coordinate),
              let outgoing = nodes[index].coordinate.bearing(to: nodes[index + 1].coordinate) else {
            return 0
        }
        let diff = abs(outgoing - incoming)
        return min(diff, 360 - diff)
    }

    private static func windowTurnAngleDegrees(nodes: [MotionNode], index: Int, windowMeters: Double = 25) -> Double {
        guard index > 0, index + 1 < nodes.count else { return 0 }
        let currentDistance = nodes[index].distance
        var back = index - 1
        while back > 0 && currentDistance - nodes[back].distance < windowMeters {
            back -= 1
        }
        var forward = index + 1
        while forward + 1 < nodes.count && nodes[forward].distance - currentDistance < windowMeters {
            forward += 1
        }
        guard let incoming = nodes[back].coordinate.bearing(to: nodes[index].coordinate),
              let outgoing = nodes[index].coordinate.bearing(to: nodes[forward].coordinate) else {
            return turnAngleDegrees(nodes: nodes, index: index)
        }
        let diff = abs(outgoing - incoming)
        return max(turnAngleDegrees(nodes: nodes, index: index), min(diff, 360 - diff))
    }

    private static func applyDynamicTraffic(
        to grid: inout MotionGrid,
        geometry: PathGeometry,
        options: DynamicTrafficOptions
    ) -> [Int: Double] {
        guard grid.nodes.count >= 3 else { return [:] }
        var rng = SeededGenerator(seed: options.randomSeed)
        var junctionMultipliers: [Int: Double] = [:]
        var lastEventDistance = -Double.infinity
        let totalMeters = geometry.totalMeters

        for index in 1..<(grid.nodes.count - 1) {
            let distance = grid.nodes[index].distance
            // Leave clear buffer near route start and destination.
            guard distance >= 40, totalMeters - distance >= 40 else { continue }
            guard grid.nodes[index].dwellDurations.isEmpty else { continue }

            let turn = windowTurnAngleDegrees(nodes: grid.nodes, index: index)
            if turn >= 42, distance - lastEventDistance >= 100 {
                if options.redLightStopProbability > 0, rng.nextUnitDouble() < options.redLightStopProbability {
                    let dwell = options.redLightMinSeconds + rng.nextUnitDouble() * (options.redLightMaxSeconds - options.redLightMinSeconds)
                    grid.nodes[index].dwellDurations.append(dwell.rounded())
                    lastEventDistance = distance
                } else if options.junctionSlowdownEnabled {
                    junctionMultipliers[index] = turn >= 70 ? 0.45 : 0.60
                    lastEventDistance = distance
                }
            } else if options.junctionSlowdownEnabled, turn >= 25, distance - lastEventDistance >= 60 {
                junctionMultipliers[index] = 0.72
            } else if options.redLightStopProbability > 0, distance - lastEventDistance >= 260 {
                // Occasional mid-corridor traffic light on long city straightaways.
                if rng.nextUnitDouble() < options.redLightStopProbability * 0.55 {
                    let dwell = options.redLightMinSeconds + rng.nextUnitDouble() * (options.redLightMaxSeconds - options.redLightMinSeconds)
                    grid.nodes[index].dwellDurations.append(dwell.rounded())
                    lastEventDistance = distance
                } else {
                    lastEventDistance = distance - 130
                }
            }
        }
        return junctionMultipliers
    }

    private static func applyDynamicTargets(
        _ targets: inout [Double],
        grid: MotionGrid,
        profile: VehicleProfile,
        junctionMultipliers: [Int: Double],
        options: DynamicTrafficOptions
    ) {
        let phaseOffset = Double(options.randomSeed % 360) * .pi / 180.0
        for index in 1..<(grid.nodes.count - 1) {
            guard targets[index] > 0, grid.nodes[index].dwellDurations.isEmpty else { continue }
            if let multiplier = junctionMultipliers[index] {
                targets[index] = max(1.5, targets[index] * multiplier)
                continue
            }
            let turn = turnAngleDegrees(nodes: grid.nodes, index: index)
            if turn < 8 {
                // Smoothly accelerate on straightaways with subtle organic driver speed variation.
                let wave = 1.0 + 0.06 * sin(grid.nodes[index].distance / 75.0 + phaseOffset)
                let boosted = targets[index] * options.straightBoostFactor * wave
                targets[index] = min(profile.maximumSpeedMPS, max(1.0, boosted))
            }
        }
    }
}
