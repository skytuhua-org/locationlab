import LocationContracts

/// Inject dependencies at the composition root; UI and app model never access transport internals.
public struct AppDependencies: Sendable {
    public let importer: any GPXImporting
    public let replay: any RecordedTrackCompiling
    public let driving: any DrivingCompiling
    public let routing: any RoutingProvider
    public let session: any SessionControlling
    public init(importer: any GPXImporting, replay: any RecordedTrackCompiling, driving: any DrivingCompiling,
                routing: any RoutingProvider, session: any SessionControlling) {
        self.importer = importer; self.replay = replay; self.driving = driving; self.routing = routing; self.session = session
    }
}
