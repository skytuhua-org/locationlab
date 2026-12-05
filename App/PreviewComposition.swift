import Foundation
import LocationContracts
import ReplayCore
import DrivingCore
import DeviceRuntime
import AppModel
import HostRelay

/// Deliberately synthetic geometry; never presented as road routing or live traffic.
struct PreviewRoutingProvider: RoutingProvider {
    func route(_ request: RouteRequest) async throws -> RoutePlan {
        guard request.origin != request.destination else { throw ContractError.invalidInput }
        let midpoint = request.origin.interpolated(to: request.destination, fraction: 0.5)
        let vertices = [request.origin, midpoint, request.destination]
        let distances = zip(vertices, vertices.dropFirst()).map { $0.0.distance(to: $0.1) }
        let durations = distances.map { max($0 / 12, 0.5) }
        let annotations = distances.enumerated().map { index, distance in
            SegmentAnnotation(edgeIndex: index, providerDistanceMeters: distance, durationSeconds: durations[index], speedLimitMPS: 15, congestion: .low, provenance: .modeled)
        }
        return RoutePlan(
            geometryVersion: RouteGeometryVersion.digest(for: vertices),
            vertices: vertices,
            legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: 2)],
            annotations: annotations,
            retrievedAt: Date(),
            estimatedDurationSeconds: durations.reduce(0, +),
            policy: RouteContentPolicy(simulationAuthorized: true, attribution: "Synthetic preview data; not a road or traffic provider")
        )
    }
}

#if DEBUG
/// Exercises an uncertain clear through the actual runner, without any device writes.
private actor UnknownStopPreviewBackend: LocationBackend {
    private let preview = PreviewBackend()
    func prepare() async throws -> BackendCapabilities { try await preview.prepare() }
    func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        try await preview.setCoordinate(coordinate, sequence: sequence)
    }
    func clear() async throws -> StopOutcome { .unknown }
    func disconnect() async { await preview.disconnect() }
}
#endif


private actor HealthForwardingBackend: LocationBackend, BackendHealthReporting {
    private let backend: any LocationBackend
    private let healthSource: (any BackendHealthReporting)?

    init(backend: any LocationBackend, healthSource: (any BackendHealthReporting)?) {
        self.backend = backend
        self.healthSource = healthSource
    }

    func prepare() async throws -> BackendCapabilities { try await backend.prepare() }
    func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        try await backend.setCoordinate(coordinate, sequence: sequence)
    }
    func clear() async throws -> StopOutcome { try await backend.clear() }
    func disconnect() async { await backend.disconnect() }

    func healthEvents() async -> AsyncStream<BackendHealthEvent> {
        guard let healthSource else {
            return AsyncStream { continuation in continuation.finish() }
        }
        return await healthSource.healthEvents()
    }
}

private struct RealisticDrivingCompiler: DrivingCompiling, Sendable {
    private let base = DrivingCompiler()
    nonisolated func compile(route: RoutePlan, profile: VehicleProfile) throws -> DrivingResult {
        try base.compile(route: route, profile: profile, dynamicTraffic: .realistic())
    }
    nonisolated func compileRemaining(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame) throws -> TimelineLeg {
        try base.compileRemaining(route: route, profile: profile, anchor: anchor)
    }
}

private struct RandomizedRecordedTrackCompiler: RecordedTrackCompiling, Sendable {
    private let base = RecordedTrackCompiler()
    nonisolated func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline {
        try base.compile(track, gapPolicy: gapPolicy)
    }
    nonisolated func compileConstantSpeed(_ track: GPXTrack, metersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline {
        try base.compileConstantSpeed(track, metersPerSecond: metersPerSecond, gapPolicy: gapPolicy)
    }
    nonisolated func compileDynamicSpeed(_ track: GPXTrack, maximumMetersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline {
        try base.compileDynamicSpeed(
            track,
            maximumMetersPerSecond: maximumMetersPerSecond,
            gapPolicy: gapPolicy,
            randomSeed: UInt64.random(in: 1...UInt64.max)
        )
    }
}

enum PreviewComposition {
    static var recoveryMarkerStore: RecoveryMarkerStore {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return RecoveryMarkerStore(fileURL: base
            .appendingPathComponent("LocationLab", isDirectory: true)
            .appendingPathComponent("device-recovery.marker"))
    }

    static func makeSessionController(
        backend: any LocationBackend,
        clock: any MonotonicClock,
        executionMode: ExecutionMode,
        markerStore: RecoveryMarkerStore? = nil
    ) -> any SessionControlling {
        let usesRecovery: Bool
        switch executionMode {
        case .deviceEnabled:
            usesRecovery = true
        case .deviceValidation(let consented):
            usesRecovery = consented
        case .preview, .deviceUnavailable:
            usesRecovery = false
        }
        guard usesRecovery else {
            return SessionRunner(clock: clock, backend: backend)
        }
        let store = markerStore ?? recoveryMarkerStore
        let markingBackend = RecoveryMarkingBackend(backend: backend, markerStore: store)
        let sessionBackend = HealthForwardingBackend(
            backend: markingBackend,
            healthSource: backend as? any BackendHealthReporting
        )
        let runner = SessionRunner(
            clock: clock,
            backend: sessionBackend,
            recoveryRequired: store.markerExists()
        )
        return RecoveryClearingSession(session: runner, markerStore: store)
    }

    static var syntheticGPXData: Data {
        let fast: Bool
        #if DEBUG
        fast = ProcessInfo.processInfo.arguments.contains("-uitest-fast-gpx")
        #else
        fast = false
        #endif
        let firstEnd = fast ? "00.500" : "30"
        let secondStart = fast ? "04.500" : "34"
        let secondEnd = fast ? "08.500" : "39"
        return Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="LocationLab synthetic fixture" xmlns="http://www.topografix.com/GPX/1/1">
          <wpt lat="37.002" lon="-122.001"/>
          <trk><name>Synthetic boundary fixture</name>
            <trkseg>
              <trkpt lat="37" lon="-122"><time>2000-01-01T00:00:00Z</time></trkpt>
              <trkpt lat="37.0002" lon="-122"><time>2000-01-01T00:00:\(firstEnd)Z</time></trkpt>
            </trkseg>
            <trkseg>
              <trkpt lat="37.001" lon="-122"><time>2000-01-01T00:00:\(secondStart)Z</time></trkpt>
              <trkpt lat="37.0012" lon="-122"><time>2000-01-01T00:00:\(secondEnd)Z</time></trkpt>
            </trkseg>
          </trk>
        </gpx>
        """.utf8)
    }

    @MainActor private static func makeComposedModel(
        backend: any LocationBackend,
        executionMode: ExecutionMode,
        initialTrafficPresentation: TrafficPresentation,
        useSyntheticRouting: Bool
    ) -> LocationLabModel {
        let clock = ContinuousMonotonicClock()
        let markerStore = recoveryMarkerStore
        let routing: any RoutingProvider = useSyntheticRouting ? PreviewRoutingProvider() : AppleMapKitRoutingProvider()
        let previewSession = makeSessionController(backend: backend, clock: clock, executionMode: executionMode, markerStore: markerStore)
        let relayClient = HostRelayClient(host: "127.0.0.1", port: 1, token: "pending-operator-configuration")
        let switchableSession = SwitchableSessionController(previewController: previewSession, relayClient: relayClient)
        let dependencies = AppDependencies(
            importer: GPXImporter(),
            replay: RandomizedRecordedTrackCompiler(),
            driving: RealisticDrivingCompiler(),
            routing: routing,
            session: switchableSession
        )
        return LocationLabModel(
            dependencies: dependencies,
            executionMode: executionMode,
            routingEnabled: true,
            routingIsSynthetic: useSyntheticRouting,
            initialTrafficPresentation: initialTrafficPresentation,
            refreshClock: clock,
            recoveryStore: markerStore
        )
    }

    @MainActor static func makeModel(arguments: [String] = ProcessInfo.processInfo.arguments) -> LocationLabModel {
        #if DEBUG
        let testArguments = arguments.filter { $0.hasPrefix("-uitest-") }
        let backend: any LocationBackend = testArguments.contains("-uitest-unknown-stop") ? UnknownStopPreviewBackend() : PreviewBackend()
        let executionMode: ExecutionMode = testArguments.contains("-uitest-device-unavailable")
            ? .deviceUnavailable(reason: "Device simulation is not verified on this build")
            : .preview
        let model = makeComposedModel(
            backend: backend,
            executionMode: executionMode,
            initialTrafficPresentation: testArguments.contains("-uitest-traffic-stale") ? .stale : .unavailable,
            useSyntheticRouting: testArguments.contains("-uitest-preview")
        )
        if testArguments.contains("-uitest-prefill-hold") {
            try? model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        }
        if testArguments.contains("-uitest-prefill-route") {
            try? model.setRouteEndpoints(
                originLatitudeText: "36.97410",
                originLongitudeText: "-122.03080",
                destinationLatitudeText: "36.96380",
                destinationLongitudeText: "-122.02100"
            )
        }
        return model
        #else
        return makeComposedModel(
            backend: PreviewBackend(),
            executionMode: .preview,
            initialTrafficPresentation: .unavailable,
            useSyntheticRouting: false
        )
        #endif
    }
}
