import XCTest
import LocationContracts
@testable import DrivingCore

final class DynamicTrafficTests: XCTestCase {
    func testRealisticDynamicTrafficProducesRedLightStopsAndJunctionSlowdowns() throws {
        // Multi-turn urban route with 4 turns and 5 straight blocks (~300m each)
        let vertices = try [
            Coordinate(latitude: 37.7700, longitude: -122.4200),
            Coordinate(latitude: 37.7730, longitude: -122.4200), // north ~333m
            Coordinate(latitude: 37.7730, longitude: -122.4165), // turn right (east ~308m)
            Coordinate(latitude: 37.7760, longitude: -122.4165), // turn left (north ~333m)
            Coordinate(latitude: 37.7760, longitude: -122.4130), // turn right (east ~308m)
            Coordinate(latitude: 37.7790, longitude: -122.4130)  // turn left (north ~333m)
        ]
        var annotations: [SegmentAnnotation] = []
        for i in 0..<(vertices.count - 1) {
            let d = vertices[i].distance(to: vertices[i + 1])
            annotations.append(SegmentAnnotation(
                edgeIndex: i,
                providerDistanceMeters: d,
                durationSeconds: d / 13.0,
                speedLimitMPS: 15.0,
                congestion: .low,
                provenance: .modeled
            ))
        }
        let plan = RoutePlan(
            geometryVersion: RouteGeometryVersion.digest(for: vertices),
            vertices: vertices,
            legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: vertices.count - 1)],
            annotations: annotations,
            retrievedAt: Date(),
            estimatedDurationSeconds: annotations.reduce(0) { $0 + ($1.durationSeconds ?? 0) },
            policy: RouteContentPolicy(simulationAuthorized: true, attribution: "test")
        )
        let compiler = DrivingCompiler()
        let profile = try VehicleProfile()

        let baseline = try compiler.compile(route: plan, profile: profile)
        let options = DynamicTrafficOptions(
            junctionSlowdownEnabled: true,
            redLightStopProbability: 1.0,
            redLightMinSeconds: 8,
            redLightMaxSeconds: 12,
            straightBoostFactor: 1.15,
            randomSeed: 42
        )
        let dynamic = try compiler.compile(route: plan, profile: profile, dynamicTraffic: options)

        XCTAssertGreaterThan(dynamic.timeline.durationSeconds, baseline.timeline.durationSeconds)
        let interiorKnots = dynamic.timeline.legs[0].knots.dropFirst().dropLast()
        let hasStoppedDwell = interiorKnots.contains { ($0.modeledSpeedMPS ?? 1) < 0.05 }
        XCTAssertTrue(hasStoppedDwell, "Expected at least one red-light dwell stop at interior junctions")
    }

    func testStraightBoostIncreasesCruiseSpeedOnLongStraight() throws {
        let vertices = try [
            Coordinate(latitude: 37.7700, longitude: -122.4200),
            Coordinate(latitude: 37.7760, longitude: -122.4200) // ~667m straight
        ]
        let d = vertices[0].distance(to: vertices[1])
        let plan = RoutePlan(
            geometryVersion: RouteGeometryVersion.digest(for: vertices),
            vertices: vertices,
            legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: 1)],
            annotations: [
                SegmentAnnotation(
                    edgeIndex: 0,
                    providerDistanceMeters: d,
                    durationSeconds: d / 12.0,
                    speedLimitMPS: 20.0,
                    congestion: .low,
                    provenance: .modeled
                )
            ],
            retrievedAt: Date(),
            estimatedDurationSeconds: d / 12.0,
            policy: RouteContentPolicy(simulationAuthorized: true, attribution: "test")
        )
        let compiler = DrivingCompiler()
        let profile = try VehicleProfile()

        let baseline = try compiler.compile(route: plan, profile: profile)
        let boosted = try compiler.compile(
            route: plan,
            profile: profile,
            dynamicTraffic: DynamicTrafficOptions(
                junctionSlowdownEnabled: false,
                redLightStopProbability: 0,
                straightBoostFactor: 1.2,
                randomSeed: 7
            )
        )

        let baselinePeak = baseline.timeline.legs[0].knots.compactMap(\.modeledSpeedMPS).max() ?? 0
        let boostedPeak = boosted.timeline.legs[0].knots.compactMap(\.modeledSpeedMPS).max() ?? 0
        XCTAssertGreaterThan(boostedPeak, baselinePeak)
    }

    func testGPSPathRealismAddsNaturalDriftAndRoundsSharpCorners() throws {
        let vertices = try [
            Coordinate(latitude: 37.7700, longitude: -122.4200),
            Coordinate(latitude: 37.7740, longitude: -122.4200),
            Coordinate(latitude: 37.7740, longitude: -122.4160) // sharp 90° right turn
        ]
        let d1 = vertices[0].distance(to: vertices[1])
        let d2 = vertices[1].distance(to: vertices[2])
        let plan = RoutePlan(
            geometryVersion: RouteGeometryVersion.digest(for: vertices),
            vertices: vertices,
            legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: 2)],
            annotations: [
                SegmentAnnotation(edgeIndex: 0, providerDistanceMeters: d1, durationSeconds: d1 / 12, speedLimitMPS: 15, congestion: .low, provenance: .modeled),
                SegmentAnnotation(edgeIndex: 1, providerDistanceMeters: d2, durationSeconds: d2 / 12, speedLimitMPS: 15, congestion: .low, provenance: .modeled)
            ],
            retrievedAt: Date(),
            estimatedDurationSeconds: (d1 + d2) / 12,
            policy: RouteContentPolicy(simulationAuthorized: true, attribution: "test")
        )
        let compiler = DrivingCompiler()
        let profile = try VehicleProfile()

        let baseline = try compiler.compile(route: plan, profile: profile)
        let realistic = try compiler.compile(route: plan, profile: profile, dynamicTraffic: .realistic(seed: 123))

        let baseKnots = baseline.timeline.legs[0].knots
        let realKnots = realistic.timeline.legs[0].knots
        XCTAssertEqual(realKnots.first?.coordinate, vertices.first)
        XCTAssertEqual(realKnots.last?.coordinate, vertices.last)

        // Interior knots should show natural lateral wander instead of staying laser-exact on the line
        let anyLateralDeviation = realKnots.dropFirst().dropLast().contains { knot in
            let latDiff = abs(knot.coordinate.latitude - 37.7740)
            let lonDiff = abs(knot.coordinate.longitude - (-122.4200))
            return latDiff > 1e-6 && lonDiff > 1e-6
        }
        XCTAssertTrue(anyLateralDeviation, "Expected natural GPS wander/corner rounding on interior knots")
        XCTAssertGreaterThan(baseKnots.count, 3)
    }

    func testRealisticDynamicTrafficAcrossManySeedsOnSyntheticRoute() throws {
        let origin = try Coordinate(latitude: 36.97410, longitude: -122.03080)
        let destination = try Coordinate(latitude: 36.96380, longitude: -122.02100)
        let midpoint = origin.interpolated(to: destination, fraction: 0.5)
        let vertices = [origin, midpoint, destination]
        let distances = zip(vertices, vertices.dropFirst()).map { $0.0.distance(to: $0.1) }
        let durations = distances.map { max($0 / 12, 0.5) }
        let annotations = distances.enumerated().map { index, distance in
            SegmentAnnotation(edgeIndex: index, providerDistanceMeters: distance, durationSeconds: durations[index], speedLimitMPS: 15, congestion: .low, provenance: .modeled)
        }
        let plan = RoutePlan(
            geometryVersion: RouteGeometryVersion.digest(for: vertices),
            vertices: vertices,
            legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: 2)],
            annotations: annotations,
            retrievedAt: Date(),
            estimatedDurationSeconds: durations.reduce(0, +),
            policy: RouteContentPolicy(simulationAuthorized: true, attribution: "test")
        )
        let compiler = DrivingCompiler()
        let profile = try VehicleProfile()
        for seed in UInt64(1)...200 {
            let result = try compiler.compile(route: plan, profile: profile, dynamicTraffic: .realistic(seed: seed))
            XCTAssertFalse(result.timeline.legs.isEmpty)
        }
    }
}
