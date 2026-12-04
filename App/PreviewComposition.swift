import Foundation
import LocationContracts
import AppModel

/// Debug/test-only fake session for the offline preview composition. It performs no device, network,
/// or Core Location writes and every receipt remains unacknowledged.
actor PreviewSession: SessionControlling {
    private var snapshotValue = SessionSnapshot(isPreviewOnly: true)
    private var generation: UInt64 = 0
    private var revision: UInt64 = 0
    private var timeline: Timeline?
    private var playbackRate = 1.0
    private var legIndex = 0
    private var legBaseElapsed = 0.0
    private var legStartedAt: ContinuousClock.Instant?
    private var configuredStopOutcome: StopOutcome

    init(stopOutcome: StopOutcome = .previewStopped) {
        configuredStopOutcome = stopOutcome
    }

    private func elapsedNow() -> Double {
        var elapsed = legBaseElapsed
        if let legStartedAt {
            let duration = ContinuousClock.now - legStartedAt
            elapsed += (Double(duration.components.seconds) + Double(duration.components.attoseconds) / 1_000_000_000_000_000_000) * playbackRate
        }
        return elapsed
    }

    private func updateSnapshot() {
        guard let timeline, timeline.legs.indices.contains(legIndex) else { return }
        let leg = timeline.legs[legIndex]
        var elapsed = min(max(0, elapsedNow()), leg.durationSeconds)
        var phase = snapshotValue.phase
        if phase == .running || phase == .awaitingBoundaryConfirmation || phase == .holding {
            if elapsed >= leg.durationSeconds {
                phase = legIndex + 1 < timeline.legs.count ? .awaitingBoundaryConfirmation : .holding
                elapsed = leg.durationSeconds
            } else if phase != .awaitingBoundaryConfirmation {
                phase = .running
            }
        }
        let frame = leg.frame(at: elapsed)
        snapshotValue = SessionSnapshot(
            phase: phase,
            generation: generation,
            timelineRevision: revision,
            legIndex: legIndex,
            legElapsedSeconds: elapsed,
            planned: frame,
            isPreviewOnly: true,
            stopOutcome: snapshotValue.stopOutcome,
            message: snapshotValue.message
        )
    }

    func snapshot() async -> SessionSnapshot {
        updateSnapshot()
        return snapshotValue
    }

    func hold(_ coordinate: Coordinate) async throws {
        generation &+= 1
        timeline = nil
        legStartedAt = nil
        snapshotValue = SessionSnapshot(
            phase: .holding,
            generation: generation,
            timelineRevision: revision,
            planned: PlaybackFrame(elapsedSeconds: 0, coordinate: coordinate, distanceMeters: 0),
            isPreviewOnly: true
        )
    }

    func start(_ timeline: Timeline, playbackRate: Double) async throws {
        generation &+= 1
        revision &+= 1
        self.timeline = timeline
        self.playbackRate = playbackRate
        legIndex = 0
        legBaseElapsed = 0
        legStartedAt = ContinuousClock.now
        snapshotValue = SessionSnapshot(phase: .running, generation: generation, timelineRevision: revision, isPreviewOnly: true)
        updateSnapshot()
    }

    func pause() async {
        updateSnapshot()
        guard snapshotValue.phase == .running else { return }
        legBaseElapsed = snapshotValue.legElapsedSeconds
        legStartedAt = nil
        snapshotValue = SessionSnapshot(phase: .paused, generation: generation, timelineRevision: revision, legIndex: legIndex, legElapsedSeconds: legBaseElapsed, planned: snapshotValue.planned, isPreviewOnly: true)
    }

    func resume() async throws {
        guard snapshotValue.phase == .paused else { return }
        legStartedAt = ContinuousClock.now
        snapshotValue = SessionSnapshot(phase: .running, generation: generation, timelineRevision: revision, legIndex: legIndex, legElapsedSeconds: legBaseElapsed, planned: snapshotValue.planned, isPreviewOnly: true)
    }

    func confirmNextLeg() async throws {
        guard let timeline, snapshotValue.phase == .awaitingBoundaryConfirmation, legIndex + 1 < timeline.legs.count else {
            throw ContractError.invalidInput
        }
        legIndex += 1
        legBaseElapsed = 0
        legStartedAt = ContinuousClock.now
        snapshotValue = SessionSnapshot(phase: .running, generation: generation, timelineRevision: revision, legIndex: legIndex, isPreviewOnly: true)
    }

    func stopAndClear() async -> StopOutcome {
        generation &+= 1
        timeline = nil
        legStartedAt = nil
        if configuredStopOutcome == .unknown {
            snapshotValue = SessionSnapshot(phase: .unknown, generation: generation, timelineRevision: revision, isPreviewOnly: true, stopOutcome: .unknown, message: "Preview stop outcome configured unknown")
        } else {
            snapshotValue = SessionSnapshot(phase: .stopped, generation: generation, timelineRevision: revision, isPreviewOnly: true, stopOutcome: configuredStopOutcome)
        }
        return configuredStopOutcome
    }

    func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor {
        updateSnapshot()
        guard let planned = snapshotValue.planned else { throw ContractError.unavailable }
        let future = PlaybackFrame(
            elapsedSeconds: planned.elapsedSeconds + leadSeconds,
            coordinate: planned.coordinate,
            distanceMeters: planned.distanceMeters,
            modeledSpeedMPS: planned.modeledSpeedMPS,
            modeledCourseDegrees: planned.modeledCourseDegrees
        )
        return DrivingSpliceAnchor(generation: generation, revision: revision, frame: future)
    }

    func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {
        guard anchor.generation == generation, anchor.revision == revision else { throw ContractError.staleProposal }
        revision &+= 1
        updateSnapshot()
    }
}

struct PreviewGPXImporter: GPXImporting {
    func parse(_ data: Data) throws -> GPXDocument {
        guard let text = String(data: data, encoding: .utf8), text.contains("LocationLab synthetic fixture") else {
            throw ContractError.notImplemented
        }
        let fast = ProcessInfo.processInfo.arguments.contains("-uitest-fast-gpx")
        let firstDuration = fast ? 0.5 : 30.0
        let secondStart = firstDuration + 4
        let secondEnd = secondStart + (fast ? 4.0 : 5.0)
        let first = GPXSegment(points: [
            GPXPoint(coordinate: try! Coordinate(latitude: 37, longitude: -122), timestamp: Date(timeIntervalSince1970: 0)),
            GPXPoint(coordinate: try! Coordinate(latitude: 37.0002, longitude: -122), timestamp: Date(timeIntervalSince1970: firstDuration))
        ])
        let second = GPXSegment(points: [
            GPXPoint(coordinate: try! Coordinate(latitude: 37.001, longitude: -122), timestamp: Date(timeIntervalSince1970: secondStart)),
            GPXPoint(coordinate: try! Coordinate(latitude: 37.0012, longitude: -122), timestamp: Date(timeIntervalSince1970: secondEnd))
        ])
        return GPXDocument(
            tracks: [GPXTrack(name: "Synthetic boundary fixture", kind: .track, segments: [first, second])],
            waypoints: [GPXPoint(coordinate: try! Coordinate(latitude: 37.002, longitude: -122.001))],
            diagnostics: [ImportDiagnostic(code: .segmentGap, trackIndex: 0, segmentIndex: 1, pointIndex: 0)],
            originalSHA256: String(repeating: "0", count: 64)
        )
    }
}

struct PreviewReplayCompiler: RecordedTrackCompiling {
    func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline {
        var legs: [TimelineLeg] = []
        var priorEnd: Date?
        for segment in track.segments {
            guard let first = segment.points.first, let firstTime = first.timestamp else { throw ContractError.invalidInput }
            var knots: [PlaybackFrame] = []
            var distance = 0.0
            var prior = first.coordinate
            for point in segment.points {
                guard let timestamp = point.timestamp else { throw ContractError.invalidInput }
                distance += prior.distance(to: point.coordinate)
                knots.append(PlaybackFrame(
                    elapsedSeconds: timestamp.timeIntervalSince(firstTime),
                    coordinate: point.coordinate,
                    distanceMeters: distance,
                    modeledSpeedMPS: 0,
                    modeledCourseDegrees: nil
                ))
                prior = point.coordinate
            }
            let gap = priorEnd.map { firstTime.timeIntervalSince($0) }
            legs.append(try TimelineLeg(knots: knots, sourceGapBeforeSeconds: gap))
            priorEnd = segment.points.last?.timestamp
        }
        return try Timeline(source: .recordedGPX, legs: legs)
    }

    func compileConstantSpeed(_ track: GPXTrack, metersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline {
        guard metersPerSecond.isFinite, metersPerSecond > 0 else { throw ContractError.invalidInput }
        var legs: [TimelineLeg] = []
        for segment in track.segments {
            guard let first = segment.points.first else { throw ContractError.invalidInput }
            var knots = [PlaybackFrame(elapsedSeconds: 0, coordinate: first.coordinate, distanceMeters: 0, modeledSpeedMPS: metersPerSecond)]
            var distance = 0.0
            var prior = first.coordinate
            for point in segment.points.dropFirst() {
                distance += prior.distance(to: point.coordinate)
                knots.append(PlaybackFrame(
                    elapsedSeconds: max(0.5, distance / metersPerSecond),
                    coordinate: point.coordinate,
                    distanceMeters: distance,
                    modeledSpeedMPS: metersPerSecond
                ))
                prior = point.coordinate
            }
            legs.append(try TimelineLeg(knots: knots, sourceGapBeforeSeconds: legs.isEmpty ? nil : 0))
        }
        return try Timeline(source: .generatedGPX, legs: legs)
    }
}

struct PreviewRoutingProvider: RoutingProvider {
    func route(_ request: RouteRequest) async throws -> RoutePlan {
        let midpoint = request.origin.interpolated(to: request.destination, fraction: 0.5)
        let vertices = [request.origin, midpoint, request.destination]
        let annotations = [
            SegmentAnnotation(edgeIndex: 0, providerDistanceMeters: request.origin.distance(to: midpoint), durationSeconds: 4, speedLimitMPS: 15, congestion: .low, provenance: .modeled),
            SegmentAnnotation(edgeIndex: 1, providerDistanceMeters: midpoint.distance(to: request.destination), durationSeconds: 4, speedLimitMPS: 15, congestion: .low, provenance: .modeled)
        ]
        return RoutePlan(
            geometryVersion: "preview-v1",
            vertices: vertices,
            legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: 2)],
            annotations: annotations,
            retrievedAt: Date(timeIntervalSince1970: 0),
            estimatedDurationSeconds: 8,
            policy: RouteContentPolicy(simulationAuthorized: true, attribution: "Synthetic preview data; not a road or traffic provider")
        )
    }
}

struct PreviewDrivingCompiler: DrivingCompiling {
    func compile(route: RoutePlan, profile: VehicleProfile) throws -> DrivingResult {
        guard route.policy.simulationAuthorized else { throw ContractError.notAuthorized }
        var knots: [PlaybackFrame] = []
        var distance = 0.0
        var prior = route.vertices[0]
        for (index, coordinate) in route.vertices.enumerated() {
            if index > 0 { distance += prior.distance(to: coordinate) }
            let elapsed = index == 0 ? 0 : max(Double(index) * 2, distance / profile.fallbackSpeedMPS)
            knots.append(PlaybackFrame(elapsedSeconds: elapsed, coordinate: coordinate, distanceMeters: distance, modeledSpeedMPS: profile.fallbackSpeedMPS, modeledCourseDegrees: nil))
            prior = coordinate
        }
        let leg = try TimelineLeg(knots: knots)
        return DrivingResult(timeline: try Timeline(source: .generatedDriving, legs: [leg]), warnings: ["Synthetic preview timing; not live traffic"])
    }

    func compileRemaining(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame) throws -> TimelineLeg {
        guard let destination = route.vertices.last else { throw ContractError.invalidInput }
        return try TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: anchor.coordinate, distanceMeters: anchor.distanceMeters, modeledSpeedMPS: anchor.modeledSpeedMPS),
            PlaybackFrame(elapsedSeconds: 4, coordinate: destination, distanceMeters: max(anchor.distanceMeters, route.vertices.first?.distance(to: destination) ?? anchor.distanceMeters), modeledSpeedMPS: anchor.modeledSpeedMPS)
        ])
    }
}

enum PreviewComposition {
    static let syntheticGPXData = Data("""
    <?xml version="1.0" encoding="UTF-8"?>
    <gpx version="1.1" creator="LocationLab synthetic fixture" xmlns="http://www.topografix.com/GPX/1/1"><trk><trkseg /></trk></gpx>
    """.utf8)

    @MainActor static func makeModel(arguments: [String] = ProcessInfo.processInfo.arguments) -> LocationLabModel {
        let stopOutcome: StopOutcome = arguments.contains("-uitest-unknown-stop") ? .unknown : .previewStopped
        let session = PreviewSession(stopOutcome: stopOutcome)
        let dependencies = AppDependencies(
            importer: PreviewGPXImporter(),
            replay: PreviewReplayCompiler(),
            driving: PreviewDrivingCompiler(),
            routing: PreviewRoutingProvider(),
            session: session
        )
        let executionMode: ExecutionMode = arguments.contains("-uitest-device-unavailable")
            ? .deviceUnavailable(reason: "Device simulation is not verified on this build")
            : .preview
        let model = LocationLabModel(
            dependencies: dependencies,
            executionMode: executionMode,
            routingEnabled: true,
            routingIsSynthetic: true,
            initialTrafficPresentation: arguments.contains("-uitest-traffic-stale") ? .stale : .unavailable
        )
        if arguments.contains("-uitest-prefill-hold") {
            try? model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        }
        return model
    }
}
